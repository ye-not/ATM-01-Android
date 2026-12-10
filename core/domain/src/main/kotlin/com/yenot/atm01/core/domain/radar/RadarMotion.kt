package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.geo.Geodesy
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackedAircraft
import com.yenot.atm01.core.model.GeoPoint
import java.time.Duration
import com.yenot.atm01.core.domain.tracking.TrackingPredictionTime
import kotlin.math.abs

enum class RadarVectorMode(val seconds: Long, val label: String) {
    OFF(0, "OFF"), SECONDS_30(30, "30 SEC"), MINUTE_1(60, "1 MIN"), MINUTES_2(120, "2 MIN"), MINUTES_5(300, "5 MIN")
}

data class RadarMotionSample(
    val observed: GeoPoint,
    val displayed: GeoPoint,
    val trackDegrees: Double?,
    val groundSpeedMetersPerSecond: Double?,
    val canAdvance: Boolean
)

fun sampleRadarMotion(
    target: TrackedAircraft,
    time: TrackingPredictionTime?,
    geodesy: Geodesy = SphericalGeodesy
): RadarMotionSample? {
    val observation = target.positionObservation ?: return null
    val position = observation.position ?: return null
    val coordinates = position.coordinates
    val track = observation.motion.trackDegrees
    val speed = observation.motion.groundSpeedMetersPerSecond
    val observedAt = position.updatedAt
    val unchanged = RadarMotionSample(coordinates, coordinates, track, speed, false)
    if (time == null || observedAt == null || track == null || speed == null || speed <= 0.0 ||
        abs(coordinates.latitudeDegrees) == 90.0 || time.horizon.isZero
    ) return unchanged
    val age = Duration.between(observedAt, time.now)
    if (age.isNegative) return unchanged.copy(trackDegrees = null)
    val motionAge = minOf(age, time.horizon)
    val distance = motionAge.secondsDouble() * speed
    if (!validMovement(distance)) return unchanged.copy(trackDegrees = null)
    val canAdvance = age < time.horizon && target.state == TrackState.CURRENT
    if (distance == 0.0) return unchanged.copy(canAdvance = canAdvance)
    val destination = geodesy.direct(coordinates, track, distance)
    return RadarMotionSample(coordinates, destination.destination, destination.finalAzimuthDegrees, speed, canAdvance)
}

fun predictRadarVector(
    sample: RadarMotionSample,
    mode: RadarVectorMode,
    geodesy: Geodesy = SphericalGeodesy
): GeoPoint? {
    val speed = sample.groundSpeedMetersPerSecond ?: return null
    val course = sample.trackDegrees ?: return null
    val distance = speed * mode.seconds
    if (distance <= 0.0 || !validMovement(distance) || abs(sample.displayed.latitudeDegrees) == 90.0) return null
    return geodesy.direct(sample.displayed, course, distance).destination
}

/** The symbol must be inside the viewport. Only the outgoing endpoint can cross its rectangle. */
fun RadarViewport.clipVectorEnd(start: ScreenPoint, end: ScreenPoint): ScreenPoint? {
    if (start !in this || start == end) return null
    val dx = end.xPixels - start.xPixels
    val dy = end.yPixels - start.yPixels
    val xLimit = when {
        dx > 0.0 -> (widthPixels - start.xPixels) / dx
        dx < 0.0 -> -start.xPixels / dx
        else -> 1.0
    }
    val yLimit = when {
        dy > 0.0 -> (heightPixels - start.yPixels) / dy
        dy < 0.0 -> -start.yPixels / dy
        else -> 1.0
    }
    val fraction = minOf(1.0, xLimit, yLimit)
    if (fraction <= 0.0) return null
    return ScreenPoint((start.xPixels + fraction * dx).coerceIn(0.0, widthPixels),
        (start.yPixels + fraction * dy).coerceIn(0.0, heightPixels))
}

private fun validMovement(distance: Double): Boolean =
    distance.isFinite() && distance >= 0.0 && distance < SphericalGeodesy.ANTIPODAL_DISTANCE_METERS

private fun Duration.secondsDouble(): Double = seconds + nano / 1_000_000_000.0
