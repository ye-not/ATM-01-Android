package com.yenot.atm01.core.domain.replay

import com.yenot.atm01.core.domain.datasource.AircraftDataSource
import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.datasource.DataSourceInfo
import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.tracking.TrackingClock
import com.yenot.atm01.core.domain.tracking.TrackingTime
import com.yenot.atm01.core.domain.tracking.VirtualTimeline
import com.yenot.atm01.core.domain.tracking.VirtualTimeline.Companion.NANOS_PER_MILLI
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

/** Replays the fixed query recorded in the input, in receipt order. */
class ReplayAircraftSource(
    val recording: ReplayRecording,
    initialSpeed: Double = 1.0,
    nanoTime: () -> Long = System::nanoTime
) : AircraftDataSource {
    init {
        require(initialSpeed in 0.1..100.0)
    }

    override val info = DataSourceInfo(REPLAY_SOURCE_ID, "REPLAY", DataSourceType.REPLAY, false)
    private val sourceStatus = MutableStateFlow(DataSourceStatus(info.id))
    override val status = sourceStatus.asStateFlow()
    private val timeline = VirtualTimeline(initialSpeed, nanoTime)
    private var paused = false
    private var nextIndex = 0

    // Tracking cannot advance beyond an event that the collector has not processed yet.
    private var boundaryNanos = nextBoundary()
    private val elapsedNanos: Long get() = synchronized(timeline) {
        minOf(timeline.elapsedNanos(), boundaryNanos)
    }

    val positionMillis: Long get() = elapsedNanos / NANOS_PER_MILLI

    val clock = TrackingClock {
        val elapsed = Duration.ofNanos(elapsedNanos)
        TrackingTime(recording.epoch.plus(elapsed), elapsed)
    }

    @Volatile
    var completed: Boolean = false
        private set

    fun pause() {
        synchronized(timeline) {
            paused = true
            timeline.pause()
        }
    }

    fun resume() {
        synchronized(timeline) {
            paused = false
            timeline.resume()
        }
    }

    fun setSpeed(speed: Double) = timeline.setSpeed(speed)

    fun stop() = timeline.stop()

    override fun observeAircraft(query: AircraftQuery) = flow {
        require(query == recording.query) { "REPLAY requires the recorded query" }
        synchronized(timeline) { timeline.start(paused) }
        try {
            while (nextIndex < recording.frames.size) {
                val frame = recording.frames[nextIndex]
                if (timeline.await(frame.offsetMillis * NANOS_PER_MILLI) == null) return@flow
                if (!timeline.isRunning) continue
                emit(frame.event)
                advance(frame)
            }
            if (timeline.await(recording.durationMillis * NANOS_PER_MILLI) != null) {
                completed = true
            }
        } finally {
            synchronized(timeline) {
                val position = elapsedNanos
                timeline.finish()
                timeline.positionAt(position)
                sourceStatus.value = sourceStatus.value.copy(state = DataSourceState.IDLE)
            }
        }
    }

    /** Called on a fresh source/clock before publishing a reconstructed tracker. */
    internal suspend fun restore(offsetMillis: Long, accept: suspend (DataSourceEvent) -> Unit) {
        require(offsetMillis in 0..recording.durationMillis)
        check(nextIndex == 0 && positionMillis == 0L)
        while (nextIndex < recording.frames.size) {
            val frame = recording.frames[nextIndex]
            if (frame.offsetMillis > offsetMillis) break
            timeline.positionAt(frame.offsetMillis * NANOS_PER_MILLI)
            accept(frame.event)
            advance(frame)
        }
        timeline.positionAt(offsetMillis * NANOS_PER_MILLI)
        completed = offsetMillis == recording.durationMillis
    }

    private fun advance(frame: ReplayFrame) {
        synchronized(timeline) {
            nextIndex++
            boundaryNanos = nextBoundary()
            val current = sourceStatus.value
            sourceStatus.value = when (val event = frame.event) {
                is DataSourceEvent.Snapshot -> current.copy(
                    state = DataSourceState.ACTIVE,
                    lastAttemptAt = event.data.receivedAt,
                    lastSuccessAt = event.data.receivedAt,
                    lastError = null,
                    consecutiveFailures = 0
                )
                is DataSourceEvent.Failure -> current.copy(
                    state = DataSourceState.DEGRADED,
                    lastAttemptAt = event.error.occurredAt,
                    lastError = event.error,
                    consecutiveFailures = current.consecutiveFailures + 1
                )
            }
        }
    }

    private fun nextBoundary() =
        (recording.frames.getOrNull(nextIndex)?.offsetMillis ?: recording.durationMillis) * NANOS_PER_MILLI
}
