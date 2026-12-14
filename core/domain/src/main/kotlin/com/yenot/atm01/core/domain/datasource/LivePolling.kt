package com.yenot.atm01.core.domain.datasource

import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.TrackingClock
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex

data class PollPolicy(
    val enabled: Boolean,
    val intervalMs: Long,
    val minimumMs: Long,
    val maxRadiusMeters: Double,
    val radiusUnitMeters: Double = 1.0,
    val maxBackoffMs: Long = 120_000,
    val configurationRetryMs: Long = 300_000,
    val singleAttempt: Boolean = false
) {
    init {
        require(minimumMs > 0 && intervalMs >= minimumMs && maxBackoffMs >= intervalMs)
        require(configurationRetryMs >= intervalMs)
        require(radiusUnitMeters >= 1 && maxRadiusMeters.isFinite() && maxRadiusMeters >= radiusUnitMeters)
    }

    fun area(query: AircraftQuery): AircraftQuery {
        val units = minOf(ceil(query.radiusMeters / radiusUnitMeters).coerceAtLeast(1.0),
            floor(maxRadiusMeters / radiusUnitMeters))
        return query.copy(radiusMeters = units * radiusUnitMeters)
    }
}

data class ProviderStats(
    val name: String,
    val enabled: Boolean,
    val intervalMs: Long,
    val busy: Boolean = false,
    val attempted: Instant? = null,
    val succeeded: Instant? = null,
    val durationMs: Long? = null,
    val count: Int? = null,
    val successes: Long = 0,
    val failures: Long = 0,
    val streak: Int = 0,
    val error: DataSourceErrorType? = null,
    val httpCode: Int? = null,
    val next: Instant? = null,
    val requested: AircraftQuery? = null,
    val partial: Boolean = false
) {
    val working get() = enabled && succeeded != null && streak == 0
}

data class LiveDiagnostics(val providers: List<ProviderStats>, val targets: Int,
    val responses: Map<String,com.yenot.atm01.core.domain.tracking.Receipt> = emptyMap()) {
    val enabled = providers.count { it.enabled }
    val working = providers.count { it.working }
    val state = providers.liveState()
}

internal fun List<ProviderStats>.liveState(): DataSourceState = when {
    none { it.enabled } -> DataSourceState.IDLE
    all { !it.enabled || it.working } -> DataSourceState.ACTIVE
    all { !it.enabled || it.streak > 0 } -> DataSourceState.UNAVAILABLE
    any { it.enabled && it.streak > 0 } -> DataSourceState.DEGRADED
    else -> DataSourceState.CONNECTING
}

/** Shared only by sessions of the same provider. No credentials or observations. */
class PollGate(internal val clock: TrackingClock = TrackingClock.system()) {
    internal val subscription = Mutex()
    internal var earliest = 0L
    internal var retry = 0L
}

/** Optional durable admission for metered transports. Positive values defer the attempt. */
interface PollAdmission {
    suspend fun reserve(): Long
    suspend fun defer(until: Instant)
}

/** One instance per provider per session. Deadlines survive query cancellation. */
class PollingSource(
    private val source: AircraftDataSource,
    internal val policy: PollPolicy,
    clock: TrackingClock = TrackingClock.system(),
    private val gate: PollGate = PollGate(clock),
    private val admission: PollAdmission? = null
) : AircraftDataSource {
    override val info = source.info
    private val health = MutableStateFlow(DataSourceStatus(info.id))
    override val status = health.asStateFlow()
    private val clock = gate.clock
    private val subscription = gate.subscription
    private val statistics = MutableStateFlow(ProviderStats(info.displayName, policy.enabled, policy.intervalMs))
    val stats = statistics.asStateFlow()
    private var attempted = false

    internal fun area(query: AircraftQuery) = policy.area(query)

    override fun observeAircraft(query: AircraftQuery): Flow<DataSourceEvent> = flow {
        check(subscription.tryLock())
        try {
            if (!policy.enabled) awaitCancellation()
            val area = area(query)
            var due = maxOf(gate.earliest, gate.retry)
            while (true) {
                if (policy.singleAttempt && attempted) awaitCancellation()
                val time = clock.now()
                val wait = due - time.elapsed.toMillis()
                if (wait > 0) {
                    statistics.value = stats.value.copy(next = time.utc.plusMillis(wait))
                    delay(wait)
                    continue
                }
                currentCoroutineContext().ensureActive()
                val hold = admission?.reserve() ?: 0L
                if (hold > 0) {
                    statistics.value = stats.value.copy(next = time.utc.plusMillis(hold))
                    delay(minOf(hold, 60_000L))
                    continue
                }
                currentCoroutineContext().ensureActive()
                val start = time.elapsed.toMillis()
                attempted = true
                gate.earliest = start + policy.minimumMs
                statistics.value = stats.value.copy(busy = true, attempted = time.utc, next = null,
                    requested = area, partial = area.radiusMeters < query.radiusMeters)
                health.value = health.value.copy(state = DataSourceState.CONNECTING, lastAttemptAt = time.utc)
                val event = request(area)
                currentCoroutineContext().ensureActive()
                val end = clock.now()
                val elapsed = end.elapsed.toMillis()
                val previous = stats.value
                val error = (event as? DataSourceEvent.Failure)?.error
                val snapshot = (event as? DataSourceEvent.Snapshot)?.data
                val streak = if (error == null) 0 else previous.streak.coerceAtMost(Int.MAX_VALUE - 1) + 1
                val interval = when (error?.type) {
                    null -> policy.intervalMs
                    DataSourceErrorType.AUTHENTICATION, DataSourceErrorType.UNSUPPORTED_QUERY -> policy.configurationRetryMs
                    else -> if (streak == 1) policy.intervalMs else
                        minOf(policy.maxBackoffMs, previous.intervalMs.coerceAtMost(Long.MAX_VALUE / 2) * 2)
                }
                val serverWait = error?.retryAfter?.let { Duration.between(end.utc, it).toMillis() } ?: 0L
                val pause = maxOf(interval, serverWait)
                gate.retry = if (error == null) 0 else elapsed + pause
                if (error != null) admission?.defer(end.utc.plusMillis(pause))
                due = maxOf(gate.earliest, gate.retry, start + policy.intervalMs)
                val updated = previous.copy(
                    busy = false, succeeded = snapshot?.receivedAt ?: previous.succeeded,
                    durationMs = elapsed - start, count = snapshot?.aircraftCount ?: previous.count,
                    successes = previous.successes + if (error == null) 1 else 0,
                    failures = previous.failures + if (error == null) 0 else 1,
                    streak = streak, error = error?.type ?: previous.error,
                    httpCode = if (error == null) previous.httpCode else error.httpStatusCode,
                    intervalMs = pause, next = if (policy.singleAttempt) null else end.utc.plusMillis(due - elapsed)
                )
                statistics.value = updated
                health.value = DataSourceStatus(info.id,
                    if (error == null) DataSourceState.ACTIVE else DataSourceState.DEGRADED,
                    time.utc, updated.succeeded, error, streak, updated.durationMs)
                emit(event)
            }
        } finally {
            statistics.value = stats.value.copy(busy = false, next = null)
            health.value = DataSourceStatus(info.id)
            subscription.unlock()
        }
    }

    private suspend fun request(area: AircraftQuery): DataSourceEvent {
        return try {
            val result = source.observeAircraft(area).first()
            when (result) {
                is DataSourceEvent.Snapshot -> {
                    require(result.data.sourceId == info.id && result.data.query == area)
                    result
                }
                is DataSourceEvent.Failure -> {
                    require(result.sourceId == info.id)
                    result.copy(error = result.error.copy(message = null))
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            DataSourceEvent.Failure(info.id, DataSourceError(DataSourceErrorType.UNKNOWN, occurredAt = clock.now().utc))
        }
    }
}

/** The owner cancels this collection on STOP and creates a new session on restart. */
class LivePolling(sources: List<PollingSource>) {
    private val providers = sources.toList()
    val live = MultiSourceLive(providers)
    val intervals = providers.associate { it.info.id to it.policy.intervalMs.coerceIn(10000L,60000L) }

    fun diagnostics(tracker: AircraftTracker) =
        LiveDiagnostics(providers.map { it.stats.value }, tracker.snapshots.value.targets.size,tracker.responses)

    suspend fun collect(tracker: AircraftTracker, queries: Flow<AircraftQuery>, ticks: Flow<Unit>) {
        queries.collectLatest { tracker.collect(live, it, ticks) }
    }
}
