package com.yenot.atm01.core.domain.tracking

import kotlin.math.ceil
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Monotonic, suspendable scheduler for sources whose time is independent of wall-clock UTC. */
internal class VirtualTimeline(initialSpeed: Double, private val nanoTime: () -> Long) {
    private val state = MutableStateFlow(Time(speed = initialSpeed))
    private var collecting = false

    val isRunning: Boolean get() = state.value.mode == Mode.RUNNING

    @Synchronized
    fun elapsedNanos(): Long = state.value.elapsed(nanoTime())

    @Synchronized
    fun start(paused: Boolean = false): Long {
        check(!collecting) { "A timed source collection is already active" }
        collecting = true
        update(mode = if (paused) Mode.PAUSED else Mode.RUNNING)
        return state.value.baseNanos
    }

    @Synchronized
    fun finish() {
        update(mode = Mode.STOPPED)
        collecting = false
    }

    @Synchronized
    fun stop() = update(mode = Mode.STOPPED)

    @Synchronized
    fun positionAt(nanos: Long) {
        check(!collecting) { "Join the source collection before repositioning" }
        state.value = state.value.copy(baseNanos = nanos)
    }

    @Synchronized
    fun pause() {
        if (state.value.mode == Mode.RUNNING) update(mode = Mode.PAUSED)
    }

    @Synchronized
    fun resume() {
        if (state.value.mode == Mode.PAUSED) update(mode = Mode.RUNNING)
    }

    @Synchronized
    fun setSpeed(speed: Double) {
        require(speed in 0.1..100.0)
        update(speed = speed)
    }

    /** Returns the current virtual time when due, or null when stopped. */
    suspend fun await(deadlineNanos: Long): Long? {
        while (true) {
            currentCoroutineContext().ensureActive()
            val (time, now) = synchronized(this) { state.value to nanoTime() }
            when (time.mode) {
                Mode.STOPPED -> return null
                Mode.PAUSED -> state.first { it != time }
                Mode.RUNNING -> {
                    val elapsed = time.elapsed(now)
                    if (elapsed >= deadlineNanos) return elapsed
                    val waitMillis = ceil((deadlineNanos - elapsed) / time.speed / NANOS_PER_MILLI).toLong()
                    withTimeoutOrNull(waitMillis) { state.first { it != time } }
                }
            }
        }
    }

    private fun update(mode: Mode = state.value.mode, speed: Double = state.value.speed) {
        val now = nanoTime()
        state.value = Time(mode, speed, state.value.elapsed(now), now)
    }

    private enum class Mode { STOPPED, RUNNING, PAUSED }

    private data class Time(
        val mode: Mode = Mode.STOPPED,
        val speed: Double,
        val baseNanos: Long = 0,
        val anchorNanos: Long = 0
    ) {
        fun elapsed(now: Long): Long {
            if (mode != Mode.RUNNING) return baseNanos
            val delta = ((now - anchorNanos) * speed).toLong()
            return baseNanos + delta.coerceIn(0, Long.MAX_VALUE - baseNanos)
        }
    }

    companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
