package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.control.METERS_PER_NAUTICAL_MILE
import com.yenot.atm01.core.domain.events.AviationEvent
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.model.GeoPoint

enum class AlertRadius(val nauticalMiles: Int) {
    OFF(0), NM_25(25), NM_50(50), NM_100(100), NM_200(200), NM_320(320);

    val label: String get() = if (this == OFF) "OFF" else "$nauticalMiles NM"

    fun matching(reference: GeoPoint, events: Collection<AviationEvent>): List<AviationEvent> {
        if (this == OFF) return emptyList()
        val limit = nauticalMiles * METERS_PER_NAUTICAL_MILE
        return events.filter { event ->
            val position = event.lastPosition ?: return@filter false
            // Direct/inverse round trips can differ by a few nanometers at the radius.
            SphericalGeodesy.inverse(reference, position).distanceMeters <= limit + 1e-6
        }
    }
}
