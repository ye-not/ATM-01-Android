package com.yenot.atm01.core.domain.replay

import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class ReplayState { STOPPED, PLAYING, PAUSED, COMPLETED }

/** Owns playback and atomically replaces the visible tracker state after a seek. */
class ReplaySession(
    private val recording: ReplayRecording,
    private val policy: TrackingPolicy,
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    private val nanoTime: () -> Long = System::nanoTime
) {
    var bindEvents: ((AircraftTracker, Boolean) -> Unit)? = null
        set(value) {
            field = value
            value?.invoke(run.tracker, false)
        }

    private val commands = Mutex()
    private var speed = 1.0

    @Volatile
    private var run = newRun()
    private var playback: Job? = null
    private val mutableSnapshots = MutableStateFlow(run.tracker.snapshots.value)
    val snapshots = mutableSnapshots.asStateFlow()
    private val mutableState = MutableStateFlow(ReplayState.STOPPED)
    val state = mutableState.asStateFlow()

    val positionMillis: Long get() = run.source.positionMillis
    fun motionTime() = run.tracker.motionTime()

    suspend fun start() = commands.withLock {
        when (state.value) {
            ReplayState.PAUSED -> {
                mutableState.value = ReplayState.PLAYING
                run.source.resume()
                if (playback == null) launchPlayback()
            }
            ReplayState.STOPPED -> launchPlayback()
            ReplayState.COMPLETED -> {
                replaceRun()
                launchPlayback()
            }
            ReplayState.PLAYING -> Unit
        }
    }

    suspend fun stop() = commands.withLock {
        cancelPlayback()
        mutableState.value = if (run.source.completed) ReplayState.COMPLETED else ReplayState.STOPPED
    }

    suspend fun pause() = commands.withLock {
        if (mutableState.compareAndSet(ReplayState.PLAYING, ReplayState.PAUSED)) {
            run.source.pause()
        }
    }

    suspend fun setSpeed(multiplier: Double) = commands.withLock {
        run.source.setSpeed(multiplier)
        speed = multiplier
    }

    suspend fun restart() = commands.withLock {
        replaceRun()
        launchPlayback()
    }

    suspend fun seekTo(offsetMillis: Long) = commands.withLock {
        require(offsetMillis in 0..recording.durationMillis)
        val beforeSeek = state.value
        replaceRun(offsetMillis)
        when {
            run.source.completed -> mutableState.value = ReplayState.COMPLETED
            beforeSeek == ReplayState.PLAYING -> launchPlayback()
            beforeSeek == ReplayState.PAUSED -> mutableState.value = ReplayState.PAUSED
        }
    }

    private suspend fun replaceRun(offsetMillis: Long? = null) {
        cancelPlayback()
        mutableState.value = ReplayState.STOPPED
        val next = newRun()
        if (offsetMillis != null) {
            next.source.restore(offsetMillis, next.tracker::accept)
            next.tracker.advanceTime()
        }
        run = next
        bindEvents?.invoke(next.tracker, true)
        mutableSnapshots.value = next.tracker.snapshots.value
    }

    private suspend fun cancelPlayback() {
        playback?.cancelAndJoin()
        playback = null
    }

    private fun launchPlayback() {
        val active = run
        active.source.resume()
        mutableState.value = ReplayState.PLAYING
        playback = scope.launch(worker, start = CoroutineStart.UNDISPATCHED) {
            try {
                coroutineScope {
                    val publisher = launch {
                        active.tracker.snapshots.collect { mutableSnapshots.value = it }
                    }
                    try {
                        active.tracker.collect(active.source, recording.query, ticks())
                        active.tracker.advanceTime()
                    } finally {
                        publisher.cancelAndJoin()
                    }
                }
            } finally {
                mutableSnapshots.value = active.tracker.snapshots.value
                mutableState.value = if (active.source.completed) ReplayState.COMPLETED else ReplayState.STOPPED
            }
        }
    }

    private fun newRun(): Run {
        val source = ReplayAircraftSource(recording, speed, nanoTime)
        return Run(source, AircraftTracker(source.info.id, policy, source.clock, worker))
    }

    private fun ticks() = flow {
        while (true) {
            delay(250)
            emit(Unit)
        }
    }

    private data class Run(val source: ReplayAircraftSource, val tracker: AircraftTracker)
}
