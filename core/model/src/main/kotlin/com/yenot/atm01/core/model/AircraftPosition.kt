package com.yenot.atm01.core.model

import java.time.Instant

data class AircraftPosition(
    val latitude: Double,
    val longitude: Double,
    val barometricAltitudeMeters: Double? = null,
    val geometricAltitudeMeters: Double? = null,
    val updatedAt: Instant? = null
) {
    init {
        require(latitude in -90.0..90.0)
        require(longitude in -180.0..180.0)
        require(barometricAltitudeMeters?.isFinite() != false)
        require(geometricAltitudeMeters?.isFinite() != false)
    }
}
