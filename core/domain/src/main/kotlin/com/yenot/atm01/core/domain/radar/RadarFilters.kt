package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackedAircraft

data class RadarFilters(
    val showGround: Boolean = true,
    val minimumAltitudeMeters: Double? = null,
    val maximumAltitudeMeters: Double? = null
) {
    val isValid: Boolean
        get() = minimumAltitudeMeters?.isFinite() != false && maximumAltitudeMeters?.isFinite() != false &&
            (minimumAltitudeMeters == null || maximumAltitudeMeters == null ||
                minimumAltitudeMeters <= maximumAltitudeMeters)

    val isActive: Boolean
        get() = !showGround || minimumAltitudeMeters != null || maximumAltitudeMeters != null

    fun hiddenTracks(
        targets: Map<TrackKey, TrackedAircraft>,
        selected: TrackKey?,
        confirmedEmergencies: Set<TrackKey>
    ): Set<TrackKey> {
        if (!isActive) return emptySet()
        return buildSet {
            for ((key, target) in targets) {
                if (key == selected || key in confirmedEmergencies) continue
                val observation = target.positionObservation ?: target.latestObservation
                val position = observation.position
                val altitude = position?.barometricAltitudeMeters ?: position?.geometricAltitudeMeters
                if ((!showGround && observation.motion.onGround == true) ||
                    (altitude != null && (minimumAltitudeMeters?.let { altitude < it } == true ||
                        maximumAltitudeMeters?.let { altitude > it } == true))
                ) add(key)
            }
        }
    }
}
