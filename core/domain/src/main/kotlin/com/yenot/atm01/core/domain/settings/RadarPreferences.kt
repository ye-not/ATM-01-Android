package com.yenot.atm01.core.domain.settings

import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.radar.AlertRadius
import com.yenot.atm01.core.domain.radar.RadarFilters
import com.yenot.atm01.core.domain.radar.RadarTrailMode
import com.yenot.atm01.core.domain.radar.RadarVectorMode

data class RadarPreferences(
    val dataTagMode: DataTagMode = DataTagMode.BASIC,
    val vectorMode: RadarVectorMode = RadarVectorMode.MINUTE_1,
    val trailMode: RadarTrailMode = RadarTrailMode.MINUTES_5,
    val filters: RadarFilters = RadarFilters(),
    val alertRadius: AlertRadius = AlertRadius.NM_200
) {
    init {
        require(filters.isValid)
    }
}
