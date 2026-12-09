package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.model.Aircraft

data class RadarUiState(
    val rangeMeters: Double = RadarRanges.DEFAULT_METERS,
    val aircraft: List<Aircraft> = emptyList(),
    val selectedAircraftId: String? = null
) {
    init {
        require(rangeMeters.isFinite() && rangeMeters > 0)
    }

    val canZoomIn: Boolean
        get() = RadarRanges.canZoomIn(rangeMeters)

    val canZoomOut: Boolean
        get() = RadarRanges.canZoomOut(rangeMeters)

    val aircraftCount: Int
        get() = aircraft.size

    val selectedAircraft: Aircraft?
        get() = aircraft.firstOrNull {
            it.identity.id == selectedAircraftId
        }
}
