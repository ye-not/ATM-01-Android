package com.yenot.atm01.core.model

/** Latitude in [-90, 90] and longitude in [-180, 180], both in degrees. */
data class GeoPoint(val latitudeDegrees: Double, val longitudeDegrees: Double) {
    init {
        require(latitudeDegrees in -90.0..90.0) { "Latitude must be within [-90, 90] degrees" }
        require(longitudeDegrees in -180.0..180.0) { "Longitude must be within [-180, 180] degrees" }
    }
}
