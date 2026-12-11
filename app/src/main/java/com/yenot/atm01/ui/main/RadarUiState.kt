package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.radar.RadarNavigation
import com.yenot.atm01.core.domain.radar.RadarVectorMode
import com.yenot.atm01.core.domain.radar.RadarTrailMode
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey

data class RadarUiState(
    val rangeMeters: Double = RadarRanges.DEFAULT_METERS,
    val airspace: AirspaceSnapshot = AirspaceSnapshot.NO_SOURCE,
    val selectedTrackKey: TrackKey? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.NM,
    val navigation: RadarNavigation = RadarNavigation(),
    val dataTagMode: DataTagMode = DataTagMode.BASIC,
    val vectorMode: RadarVectorMode = RadarVectorMode.MINUTE_1,
    val trailMode: RadarTrailMode = RadarTrailMode.MINUTES_5
) {
    init {
        require(rangeMeters in RadarRanges.optionsMeters(distanceUnit))
    }

    val canZoomIn: Boolean
        get() = RadarRanges.canZoomIn(rangeMeters, distanceUnit)

    val canZoomOut: Boolean
        get() = RadarRanges.canZoomOut(rangeMeters, distanceUnit)

    val selectedAircraft
        get() = airspace.targets[selectedTrackKey]?.aircraftForDisplay()
}
