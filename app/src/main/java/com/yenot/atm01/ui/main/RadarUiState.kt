package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.maps.MapProfile
import com.yenot.atm01.core.domain.radar.RadarNavigation
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.domain.settings.RadarPreferences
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
    val preferences: RadarPreferences = RadarPreferences(),
    val followEnabled: Boolean = false,
    val lastLostAircraft: Aircraft? = null,
    val places: com.yenot.atm01.data.SavedPlaces? = null,
    val homeStatus: String = "",
    val needsReference: Boolean = false,
    val openSite: Long? = null,
    val mapProfile: MapProfile = MapProfile.OFF
) {
    init {
        require(rangeMeters in RadarRanges.optionsMeters(distanceUnit))
    }

    val dataTagMode get() = preferences.dataTagMode
    val vectorMode get() = preferences.vectorMode
    val trailMode get() = preferences.trailMode
    val filters get() = preferences.filters
    val alertRadius get() = preferences.alertRadius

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
