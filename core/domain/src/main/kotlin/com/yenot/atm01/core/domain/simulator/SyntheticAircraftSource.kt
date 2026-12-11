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
import com.yenot.atm01.core.domain.tracking.VirtualTimeline
import com.yenot.atm01.core.domain.tracking.VirtualTimeline.Companion.NANOS_PER_MILLI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

enum class SimulatorScenario { NORMAL, EMERGENCY, SIGNAL_LOSS, DENSE_TRAFFIC, DEMO }

data class SimulatorConfig(
    val scenario: SimulatorScenario = SimulatorScenario.NORMAL,
    val seed: Int = 0,
    val denseTargetCount: Int = 100,
    val publicationIntervalMillis: Long = 1_000,
    val epoch: Instant = Instant.parse("2026-01-01T00:00:00Z"),
    val initialSpeed: Double = 1.0,
    val scenarioTargetCount: Int? = null
) {
    init {
        require(denseTargetCount > 0)
        require(publicationIntervalMillis in 100..5_000)
        require(initialSpeed in 0.1..100.0)
        require(scenarioTargetCount == null || scenarioTargetCount > 0)
    }
}

/**
 * Collection starts the simulator; stop or cancellation freezes its clock and ends acquisition.
 * To reset, stop and join the previous collection (including tracker ticks), reset this source,
 * then create a fresh tracker before collecting again.
 */
class SyntheticAircraftSource(
    private val config: SimulatorConfig = SimulatorConfig(),
    nanoTime: () -> Long = System::nanoTime
) : AircraftDataSource {
    override val info = DataSourceInfo("atm-simulator", "SIMULATOR", DataSourceType.SIMULATOR, false)
    private val sourceStatus = MutableStateFlow(DataSourceStatus(info.id))
    override val status = sourceStatus.asStateFlow()
    private val timeline = VirtualTimeline(config.initialSpeed, nanoTime)
    private var paused = false

    val clock = TrackingClock {
        val elapsed = Duration.ofNanos(timeline.elapsedNanos())
        TrackingTime(config.epoch.plus(elapsed), elapsed)
    }

    fun pause() = synchronized(timeline) {
        paused = true
        timeline.pause()
    }

    fun resume() = synchronized(timeline) {
        paused = false
        timeline.resume()
    }

    fun setSpeed(speed: Double) = timeline.setSpeed(speed)

    fun stop() {
        synchronized(timeline) {
            timeline.stop()
            sourceStatus.value = DataSourceStatus(info.id)
        }
    }

    fun reset() = synchronized(timeline) {
        timeline.positionAt(0)
        paused = false
    }

    override fun observeAircraft(query: AircraftQuery) = flow {
        val startMillis = synchronized(timeline) {
            val start = timeline.start(paused)
            sourceStatus.value = DataSourceStatus(info.id, DataSourceState.CONNECTING)
            start / NANOS_PER_MILLI
        }
        try {
            val traffic = SyntheticTraffic(config, query, info.id)
            val interval = config.publicationIntervalMillis
            var nextMillis = startMillis
            while (true) {
                val elapsedMillis = (timeline.await(nextMillis * NANOS_PER_MILLI) ?: break) / NANOS_PER_MILLI
                // Keep the cadence, dropping overdue frames if the consumer falls behind.
                val frameMillis = nextMillis + ((elapsedMillis - nextMillis) / interval) * interval
                val event = traffic.frame(frameMillis)
                val publish = synchronized(timeline) {
                    if (!timeline.isRunning) false else {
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
            synchronized(timeline) {
                timeline.finish()
                sourceStatus.value = DataSourceStatus(info.id)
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
}
