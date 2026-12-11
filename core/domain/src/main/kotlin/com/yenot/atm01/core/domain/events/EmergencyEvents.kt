package com.yenot.atm01.core.domain.events

import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackedAircraft
import com.yenot.atm01.core.domain.tracking.TrackState
import java.util.UUID

/** Owned by one source tracker, under the same lock as its accepted observations. */
internal class EmergencyEvents {
    private val open = LinkedHashMap<TrackKey, AviationEvent>()
    private val recent = ArrayDeque<AviationEvent>()
    val retained: Map<TrackKey, AviationEvent> get() = open
    val closed: List<AviationEvent> get() = recent.toList()

    fun observe(key: TrackKey, track: TrackedAircraft, metadataChanged: Boolean) {
        val observation = track.latestObservation
        val code = observation.squawk.takeIf { metadataChanged }
        val category = EmergencyCategory.fromSquawk(code)
        val state = if (track.state == TrackState.LOST) AviationEventState.DATA_LOST else AviationEventState.ACTIVE
        val position = track.positionObservation?.position?.coordinates
        val time = observation.lastSeenAt ?: observation.position?.updatedAt ?: observation.receivedAt
        val previous = open[key]?.let {
            it.copy(identity = observation.identity, callsign = observation.flight.callsign ?: it.callsign,
                lastPosition = position ?: it.lastPosition, state = state)
        }

        if (previous != null && code != null && category != previous.category) {
            open.remove(key)
            archive(previous.copy(state = if (category == null) AviationEventState.CLEARED else AviationEventState.CHANGED))
        } else if (previous != null) {
            open[key] = if (category == null) previous else previous.copy(lastObservedAt = maxOf(previous.lastObservedAt, time))
            return
        }

        if (category != null) {
            open[key] = AviationEvent(UUID.randomUUID(), key, observation.identity, observation.flight.callsign, category, time, time, position, state)
        }
    }

    fun lose(key: TrackKey) {
        open.remove(key)?.let { archive(it.copy(state = AviationEventState.DATA_LOST)) }
    }

    fun promote(local: TrackKey, canonical: TrackKey) {
        val old = open.remove(local) ?: return
        val current = open[canonical]
        open[canonical] = when {
            current == null -> old.copy(trackKey = canonical)
            current.category == old.category -> {
                val newest = if (old.lastObservedAt > current.lastObservedAt) old else current
                newest.copy(id = current.id, trackKey = canonical,
                    firstObservedAt = minOf(old.firstObservedAt, current.firstObservedAt))
            }
            old.lastObservedAt > current.lastObservedAt -> old.copy(trackKey = canonical)
            else -> current
        }
    }

    private fun archive(event: AviationEvent) {
        if (recent.size >= 256) recent.removeFirst()
        recent.addLast(event)
    }
}
