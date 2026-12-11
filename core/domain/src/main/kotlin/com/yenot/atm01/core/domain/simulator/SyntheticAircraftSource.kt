package com.yenot.atm01.core.domain.simulator

import com.yenot.atm01.core.domain.datasource.AircraftDataSource
import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.datasource.DataSourceInfo
import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.tracking.TrackingClock
import com.yenot.atm01.core.domain.tracking.TrackingTime
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

enum class SimulatorScenario { NORMAL, EMERGENCY, SIGNAL_LOSS, DENSE_TRAFFIC, DEMO }

data class SimulatorConfig(
    val scenario: SimulatorScenario = SimulatorScenario.NORMAL,
    val seed: Int = 0,
    val denseTargetCount: Int = 100,
    val publicationIntervalMillis: Long = 1_000,
    val epoch: Instant = Instant.parse("2026-01-01T00:00:00Z"),
    val initialSpeed: Double = 1.0
) {
    init {
        require(denseTargetCount > 0)
        require(publicationIntervalMillis in 100..5_000)
        require(initialSpeed in 0.1..100.0)
    }
}

/**
 * Collection starts the simulator; stop or cancellation freezes its clock and ends acquisition.
 * To reset, stop and join the previous collection (including tracker ticks), reset this source,
 * then create a fresh tracker before collecting again.
 */
class SyntheticAircraftSource(
    private val config: SimulatorConfig = SimulatorConfig(),
    private val nanoTime: () -> Long = System::nanoTime
) : AircraftDataSource {
    override val info = DataSourceInfo("atm-simulator", "SIMULATOR", DataSourceType.SIMULATOR, false)
    private val sourceStatus = MutableStateFlow(DataSourceStatus(info.id))
    override val status = sourceStatus.asStateFlow()
    private val lock = Any()
    private val timeline = MutableStateFlow(Timeline(speed = config.initialSpeed))
    private var collecting = false

    val clock = TrackingClock {
        val elapsed = synchronized(lock) { Duration.ofNanos(timeline.value.elapsed(nanoTime())) }
        TrackingTime(config.epoch.plus(elapsed), elapsed)
    }

    fun pause() = changeMode(Mode.RUNNING, Mode.PAUSED)

    fun resume() = changeMode(Mode.PAUSED, Mode.RUNNING)

    fun setSpeed(speed: Double) {
        require(speed in 0.1..100.0)
        synchronized(lock) { updateTimeline(speed = speed) }
    }

    fun stop() {
        synchronized(lock) {
            updateTimeline(mode = Mode.STOPPED)
            sourceStatus.value = DataSourceStatus(info.id)
        }
    }

    fun reset() {
        synchronized(lock) {
            check(!collecting) { "Join the simulator collection before resetting" }
            timeline.value = Timeline(speed = timeline.value.speed)
        }
    }

    override fun observeAircraft(query: AircraftQuery) = flow {
        val startMillis = synchronized(lock) {
            check(!collecting) { "A simulator collection is already active" }
            collecting = true
            updateTimeline(mode = Mode.RUNNING)
            sourceStatus.value = DataSourceStatus(info.id, DataSourceState.CONNECTING)
            timeline.value.elapsedNanos / NANOS_PER_MILLI
        }
        try {
            val traffic = SyntheticTraffic(config, query, info.id)
            val interval = config.publicationIntervalMillis
            var nextMillis = startMillis
            while (true) {
                currentCoroutineContext().ensureActive()
                val (current, nowNanos) = synchronized(lock) { timeline.value to nanoTime() }
                if (current.mode == Mode.STOPPED) break
                if (current.mode == Mode.PAUSED) {
                    timeline.first { it != current }
                    continue
                }
                val remainingNanos = nextMillis * NANOS_PER_MILLI - current.elapsed(nowNanos)
                if (remainingNanos > 0) {
                    val waitMillis = ceil(remainingNanos / current.speed / NANOS_PER_MILLI).toLong()
                    withTimeoutOrNull(waitMillis) { timeline.first { it != current } }
                    continue
                }

                // Keep the cadence, dropping overdue frames if the consumer falls behind.
                val frameMillis = nextMillis + (-remainingNanos / NANOS_PER_MILLI / interval) * interval
                val event = traffic.frame(frameMillis)
                val publish = synchronized(lock) {
                    if (timeline.value.mode != Mode.RUNNING) false else {
                        if (event != null) record(event)
                        true
                    }
                }
                if (publish) {
                    nextMillis = frameMillis + interval
                    if (event != null) emit(event)
                }
            }
        } finally {
            synchronized(lock) {
                updateTimeline(mode = Mode.STOPPED)
                sourceStatus.value = DataSourceStatus(info.id)
                collecting = false
            }
        }
    }

    private fun record(event: DataSourceEvent) {
        sourceStatus.value = when (event) {
            is DataSourceEvent.Snapshot -> DataSourceStatus(
                info.id, DataSourceState.ACTIVE, event.data.receivedAt, event.data.receivedAt
            )
            is DataSourceEvent.Failure -> sourceStatus.value.copy(
                state = DataSourceState.DEGRADED,
                lastAttemptAt = event.error.occurredAt,
                lastError = event.error,
                consecutiveFailures = sourceStatus.value.consecutiveFailures + 1
            )
        }
    }

    private fun changeMode(from: Mode, to: Mode) {
        synchronized(lock) {
            if (timeline.value.mode == from) updateTimeline(mode = to)
        }
    }

    private fun updateTimeline(mode: Mode = timeline.value.mode, speed: Double = timeline.value.speed) {
        val now = nanoTime()
        timeline.value = Timeline(mode, speed, timeline.value.elapsed(now), now)
    }

    private enum class Mode { STOPPED, RUNNING, PAUSED }

    private data class Timeline(
        val mode: Mode = Mode.STOPPED,
        val speed: Double,
        val elapsedNanos: Long = 0,
        val anchorNanos: Long = 0
    ) {
        fun elapsed(now: Long): Long =
            if (mode == Mode.RUNNING) elapsedNanos + ((now - anchorNanos) * speed).toLong() else elapsedNanos
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
