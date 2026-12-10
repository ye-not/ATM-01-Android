package com.yenot.atm01.core.domain.geo

import com.yenot.atm01.core.model.GeoPoint

interface Geodesy {
    /**
     * Follows the supplied true azimuth for a finite nonnegative distance in meters.
     * At a starting pole, its longitude defines the reference meridian for the azimuth.
     * Throws [IllegalArgumentException] for nonfinite input or negative distance.
     */
    fun direct(start: GeoPoint, azimuthDegrees: Double, distanceMeters: Double): DirectGeodesic

    /**
     * Finds the shortest surface path. Coincident or ambiguous endpoints have null azimuths.
     * An azimuth at a pole is null even when the path is unique.
     */
    fun inverse(start: GeoPoint, end: GeoPoint): InverseGeodesic
}

/** The final azimuth points forward along the path at arrival. It is null at a pole or for zero travel. */
data class DirectGeodesic(val destination: GeoPoint, val finalAzimuthDegrees: Double?)

/** Azimuths are true, clockwise from north, in [0, 360). The final azimuth points forward at arrival. */
data class InverseGeodesic(
    val distanceMeters: Double,
    val initialAzimuthDegrees: Double?,
    val finalAzimuthDegrees: Double?
)

/** Wraps a finite longitude into [-180, 180). */
fun normalizeLongitude(degrees: Double): Double {
    require(degrees.isFinite()) { "Longitude must be finite" }
    val remainder = degrees % 360.0
    return when {
        remainder < -180.0 -> remainder + 360.0
        remainder >= 180.0 -> remainder - 360.0
        else -> remainder + 0.0
    }
}

/** Wraps a finite azimuth into [0, 360). */
fun normalizeAzimuth(degrees: Double): Double {
    require(degrees.isFinite()) { "Azimuth must be finite" }
    val remainder = degrees % 360.0
    if (remainder >= 0.0) return remainder + 0.0
    val positive = remainder + 360.0
    return if (positive == 360.0) 0.0 else positive
}
