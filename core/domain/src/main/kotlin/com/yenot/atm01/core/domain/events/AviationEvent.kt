package com.yenot.atm01.core.domain.events

import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.GeoPoint
import java.time.Instant
import java.util.UUID

enum class EmergencyCategory(val squawk: String, val label: String) {
    HIJACK("7500", "HIJACK"),
    RADIO_FAILURE("7600", "RADIO FAILURE"),
    EMERGENCY("7700", "EMERGENCY");

    companion object {
        fun fromSquawk(value: String?): EmergencyCategory? = entries.firstOrNull { it.squawk == value }
    }
}

enum class AviationEventState { ACTIVE, CLEARED, CHANGED, DATA_LOST }

data class AviationEvent(
    val id: UUID,
    val trackKey: TrackKey,
    val identity: AircraftIdentity,
    val callsign: String?,
    val category: EmergencyCategory,
    val firstObservedAt: Instant,
    val lastObservedAt: Instant,
    val lastPosition: GeoPoint?,
    val state: AviationEventState
) {
    val sourceId: String get() = trackKey.sourceId
}
