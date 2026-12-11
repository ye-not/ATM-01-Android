package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.radar.AlertRadius
import com.yenot.atm01.core.domain.radar.RadarFilters
import com.yenot.atm01.core.domain.radar.RadarNavigation
import com.yenot.atm01.core.domain.radar.RadarVectorMode
import com.yenot.atm01.core.domain.radar.RadarTrailMode
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.model.Aircraft

data class RadarUiState(
    val rangeMeters: Double = RadarRanges.DEFAULT_METERS,
    val airspace: AirspaceSnapshot = AirspaceSnapshot.NO_SOURCE,
    val selectedTrackKey: TrackKey? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.NM,
    val navigation: RadarNavigation = RadarNavigation(),
    val dataTagMode: DataTagMode = DataTagMode.BASIC,
    val vectorMode: RadarVectorMode = RadarVectorMode.MINUTE_1,
    val trailMode: RadarTrailMode = RadarTrailMode.MINUTES_5,
    val filters: RadarFilters = RadarFilters(),
    val alertRadius: AlertRadius = AlertRadius.NM_200,
    val followEnabled: Boolean = false,
    val lastLostAircraft: Aircraft? = null
) {
    init {
        require(rangeMeters in RadarRanges.optionsMeters(distanceUnit))
    }

    val canZoomIn: Boolean
        get() = RadarRanges.canZoomIn(rangeMeters, distanceUnit)

    val canZoomOut: Boolean
        get() = RadarRanges.canZoomOut(rangeMeters, distanceUnit)

    val selectedLost: Boolean
        get() = airspace.targets[selectedTrackKey]?.state == TrackState.LOST || lastLostAircraft != null

    val canFollow: Boolean
        get() = airspace.targets[selectedTrackKey]?.let { it.state != TrackState.LOST && it.positionObservation?.position != null } == true

    val selectedAircraft
        get() = airspace.targets[selectedTrackKey]?.aircraftForDisplay() ?: lastLostAircraft
}
