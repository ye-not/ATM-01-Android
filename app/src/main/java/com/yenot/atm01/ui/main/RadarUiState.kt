package com.yenot.atm01.ui.main

import com.yenot.atm01.core.model.Aircraft

internal const val METERS_PER_NAUTICAL_MILE = 1_852.0
internal val RADAR_RANGES_METERS = listOf(5, 10, 20, 40, 80, 160, 320)
    .map { it * METERS_PER_NAUTICAL_MILE }

data class RadarUiState(
    val rangeMeters: Double = 40 * METERS_PER_NAUTICAL_MILE,
    val aircraft: List<Aircraft> = emptyList(),
    val selectedAircraftId: String? = null
) {
    init {
        require(rangeMeters.isFinite() && rangeMeters > 0)
    }

    val canZoomIn: Boolean
        get() = rangeMeters > RADAR_RANGES_METERS.first()

    val canZoomOut: Boolean
        get() = rangeMeters < RADAR_RANGES_METERS.last()

    val aircraftCount: Int
        get() = aircraft.size

    val selectedAircraft: Aircraft?
        get() = aircraft.firstOrNull {
            it.identity.id == selectedAircraftId
        }
}
