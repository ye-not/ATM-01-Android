package com.yenot.atm01.core.domain.tracking

import java.time.Duration
import java.time.Instant

data class TrackingPolicy(
    val freshFor: Duration,
    val lostAfter: Duration,
    val retainFor: Duration,
    val maxTargets: Int
) {
    init {
        require(freshFor > Duration.ZERO && lostAfter > freshFor && retainFor > lostAfter)
        require(maxTargets > 0)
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
