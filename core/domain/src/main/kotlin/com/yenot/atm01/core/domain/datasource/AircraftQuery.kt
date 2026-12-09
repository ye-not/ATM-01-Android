package com.yenot.atm01.core.domain.datasource

data class AircraftQuery(
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Double
) {
    init {
        require(latitude in -90.0..90.0)
        require(longitude in -180.0..180.0)
        require(radiusMeters.isFinite() && radiusMeters > 0.0)
    }
}
