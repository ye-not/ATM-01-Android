package com.yenot.atm01.core.domain.tracking

import java.time.Duration
import java.time.Instant

data class TrackingPolicy(
    val freshFor: Duration,
    val lostAfter: Duration,
    val retainFor: Duration,
    val maxTargets: Int,
    val extrapolateFor: Duration = freshFor,
    val maxTrailPointsPerTrack: Int = 256,
    val liveIntervals: Map<String,Long> = emptyMap()
) {
    fun forProvider(id: String?): TrackingPolicy {
        val interval = liveIntervals[id] ?: return this
        return copy(freshFor = Duration.ofMillis(interval + 5000),
            lostAfter = Duration.ofMillis(interval * 3), retainFor = Duration.ofMillis(interval * 6),
            liveIntervals = emptyMap())
    }
    init {
        require(freshFor > Duration.ZERO && lostAfter > freshFor && retainFor > lostAfter)
        require(maxTargets > 0)
        require(maxTrailPointsPerTrack in 2..256)
        require(extrapolateFor >= Duration.ZERO && extrapolateFor <= freshFor)
    }
}

/** Elapsed time is measured from an arbitrary, stable origin. */
data class TrackingTime(val utc: Instant, val elapsed: Duration)

fun interface TrackingClock {
    fun now(): TrackingTime

    companion object {
        fun system(): TrackingClock {
            val origin = System.nanoTime()
            return TrackingClock { TrackingTime(Instant.now(), Duration.ofNanos(System.nanoTime() - origin)) }
        }
    }
}


/** Source-clock sample shared with presentation and its configured extrapolation cap. */
data class TrackingPredictionTime(val now: Instant, val horizon: Duration) {
    init { require(horizon >= Duration.ZERO) }
}
