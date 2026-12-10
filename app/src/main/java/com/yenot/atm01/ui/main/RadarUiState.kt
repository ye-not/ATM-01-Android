package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.radar.RadarNavigation
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.model.Aircraft

data class RadarUiState(
    val rangeMeters: Double = RadarRanges.DEFAULT_METERS,
    val aircraft: List<Aircraft> = emptyList(),
    val selectedAircraftId: String? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.NM,
    val navigation: RadarNavigation = RadarNavigation()
) {
    init {
        require(rangeMeters in RadarRanges.optionsMeters(distanceUnit))
    }

    val canZoomIn: Boolean
        get() = RadarRanges.canZoomIn(rangeMeters, distanceUnit)

    val canZoomOut: Boolean
        get() = RadarRanges.canZoomOut(rangeMeters, distanceUnit)

    val aircraftCount: Int
        get() = aircraft.size

    val selectedAircraft: Aircraft?
        get() = aircraft.firstOrNull {
            it.identity.id == selectedAircraftId
        }
}
