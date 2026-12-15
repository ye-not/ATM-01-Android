package com.yenot.atm01.core.domain.tracking

import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.core.domain.events.AviationEvent
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftMotion
import java.time.Instant
import java.util.Collections

enum class TrackKeyKind { ICAO24, SOURCE_LOCAL }

data class TrackKey(val sourceId: String, val kind: TrackKeyKind, val value: String)

enum class TrackState { CURRENT, STALE, LOST }

data class TrackedAircraft(
    val latestObservation: Aircraft,
    val positionObservation: Aircraft?,
    val lastObservedAt: Instant?,
    val trackedSince: Instant,
    val state: TrackState,
    val promotedFrom: Map<TrackKey, Instant> = emptyMap(),
    val squawkAt: Instant? = if (latestObservation.squawk == null) null
        else latestObservation.lastSeenAt ?: latestObservation.position?.updatedAt
) {
    /** Metadata and the last usable position are separate cohorts. Motion follows the position cohort. */
    fun aircraftForDisplay(): Aircraft = latestObservation.copy(
        providerId = positionObservation?.providerId ?: latestObservation.providerId,
        position = positionObservation?.position,
        motion = positionObservation?.motion ?: AircraftMotion()
    )
}

class AirspaceSnapshot(
    val status: DataSourceStatus? = null,
    val lastSuccessfulQuery: AircraftQuery? = null,
    val reportedCount: Int? = null,
    targets: Map<TrackKey, TrackedAircraft> = emptyMap(),
    val history: TrackHistorySnapshot = TrackHistorySnapshot.EMPTY,
    emergencies: Map<TrackKey, AviationEvent> = emptyMap(),
    recentEvents: List<AviationEvent> = emptyList()
) {
    val targets: Map<TrackKey, TrackedAircraft> = Collections.unmodifiableMap(LinkedHashMap(targets))

    val emergencies: Map<TrackKey, AviationEvent> = Collections.unmodifiableMap(LinkedHashMap(emergencies))
    val recentEvents: List<AviationEvent> = Collections.unmodifiableList(ArrayList(recentEvents))

    /** The retained collection can include aircraft outside the latest successful query. */
    val trackedCount: Int? get() = if (reportedCount == null) null else targets.size

    companion object {
        val NO_SOURCE = AirspaceSnapshot()
    }
}
