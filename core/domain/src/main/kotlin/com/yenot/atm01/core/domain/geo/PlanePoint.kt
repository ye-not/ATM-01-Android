package com.yenot.atm01.core.domain.geo

/** Projected point in meters relative to CENTER, with positive axes east and north. */
data class PlanePoint(val eastMeters: Double, val northMeters: Double) {
    init {
        require(eastMeters.isFinite() && northMeters.isFinite()) { "Plane coordinates must be finite" }
    }
}
