package com.yenot.atm01.core.domain.datasource

import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** Each response is a partial batch. The session's AircraftTracker owns the union. */
class MultiSourceLive(
    providers: List<AircraftDataSource>,
    id: String = "live",
    private val now: () -> Instant = Instant::now
) : AircraftDataSource {
    private val sources = providers.toList()
    private val scheduled = sources.filterIsInstance<PollingSource>().takeIf { it.size == sources.size }
    private fun pollingState() = scheduled?.map { it.stats.value }?.liveState()

    override val info = DataSourceInfo(id, "LIVE", DataSourceType.LIVE, sources.any { it.info.requiresInternet })
    private val subscription = Mutex()
    private val health = MutableStateFlow(DataSourceStatus(id))
    override val status = health.asStateFlow()

    init {
        require(sources.isNotEmpty())
        require(sources.all { it.info.type == DataSourceType.LIVE && it.info.id != id })
        require(sources.distinctBy { it.info.id }.size == sources.size)
    }

    override fun observeAircraft(query: AircraftQuery): Flow<DataSourceEvent> = flow {
        check(subscription.tryLock()) { "LIVE is already being collected" }
        try {
            health.value = DataSourceStatus(info.id, pollingState() ?: DataSourceState.CONNECTING)
            val attempts = mutableMapOf<String, Instant>()
            val failures = mutableMapOf<String, DataSourceError>()
            responses(query).collect { (provider, event) ->
                val time = when (event) {
                    is DataSourceEvent.Snapshot -> event.data.receivedAt
                    is DataSourceEvent.Failure -> event.error.occurredAt
                }
                if (attempts[provider]?.isAfter(time) != true) {
                    attempts[provider] = time
                    if (event is DataSourceEvent.Failure) failures[provider] = event.error
                    else failures.remove(provider)
                    val previous = health.value
                    val success = event is DataSourceEvent.Snapshot
                    health.value = DataSourceStatus(
                        sourceId = info.id,
                        state = pollingState() ?: if (failures.isEmpty()) DataSourceState.ACTIVE else DataSourceState.DEGRADED,
                        lastAttemptAt = attempts.values.maxOrNull(),
                        lastSuccessAt = if (success) maxOf(previous.lastSuccessAt ?: time, time) else previous.lastSuccessAt,
                        lastError = failures.values.maxByOrNull { it.occurredAt },
                        consecutiveFailures = if (success) 0 else previous.consecutiveFailures.coerceAtMost(Int.MAX_VALUE - 1) + 1
                    )
                }
                emit(event)
            }
        } finally {
            health.value = DataSourceStatus(info.id)
            subscription.unlock()
        }
    }

    private fun responses(query: AircraftQuery) = channelFlow {
        for (source in sources) launch {
            val provider = source.info.id
            val expected = (source as? PollingSource)?.area(query) ?: query
            try {
                source.observeAircraft(query).collect { event ->
                    val batch = when (event) {
                        is DataSourceEvent.Failure -> {
                            require(event.sourceId == provider)
                            event.copy(sourceId = info.id)
                        }
                        is DataSourceEvent.Snapshot -> {
                            val data = event.data
                            require(data.sourceId == provider && data.query == expected)
                            val aircraft = data.aircraft.map {
                                val identity = it.identity
                                // Length prefix keeps arbitrary provider and local IDs unambiguous.
                                it.copy(sourceId = info.id, providerId = provider, identity = identity.copy(
                                    id = "${provider.length}:$provider${identity.id}",
                                    icao24 = identity.icao24?.lowercase()
                                ))
                            }
                            DataSourceEvent.Snapshot(data.copy(sourceId = info.id, aircraft = aircraft, provider = provider))
                        }
                    }
                    send(provider to batch)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val error = DataSourceError(DataSourceErrorType.UNKNOWN, provider, occurredAt = now())
                send(provider to DataSourceEvent.Failure(info.id, error))
            }
        }
    }.buffer(0)
}
