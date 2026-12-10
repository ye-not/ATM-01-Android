package com.yenot.atm01.core.model

import java.time.Instant

data class AircraftPosition(
    val latitude: Double,
    val longitude: Double,
    val barometricAltitudeMeters: Double? = null,
    val geometricAltitudeMeters: Double? = null,
    val updatedAt: Instant? = null
) {
    val coordinates = GeoPoint(latitude, longitude)

    init {
        require(barometricAltitudeMeters?.isFinite() != false)
        require(geometricAltitudeMeters?.isFinite() != false)
    }
}
