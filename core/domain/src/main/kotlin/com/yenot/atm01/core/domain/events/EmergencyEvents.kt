package com.yenot.atm01.core.domain.events

import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackedAircraft
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.model.Aircraft
import java.time.Instant
import java.util.UUID

/** Owned by one source tracker, under the same lock as its accepted observations. */
internal class EmergencyEvents {
    private data class ObservationOrder(val observedAt: Instant?, val receivedAt: Instant) : Comparable<ObservationOrder> {
        override fun compareTo(other: ObservationOrder): Int =
            compareValuesBy(this, other, { it.observedAt }, { it.receivedAt })
    }

    private data class Confirmation(
        val category: EmergencyCategory?,
        val order: ObservationOrder,
        val previousCategoryAt: ObservationOrder?
    )

    private data class ArchivedEpisode(
        val event: AviationEvent,
        val lastConfirmation: Confirmation?,
        val endedAt: ObservationOrder?
    ) {
        fun covers(candidate: AviationEvent, confirmation: Confirmation): Boolean {
            val end = endedAt ?: return false
            val last = lastConfirmation ?: return false
            // Aliases need not report at the same time, but neither may cross a known code change.
            return event.trackKey == candidate.trackKey && event.category == candidate.category &&
                confirmation.order < end &&
                (last.previousCategoryAt == null || confirmation.order > last.previousCategoryAt) &&
                (confirmation.previousCategoryAt == null || last.order > confirmation.previousCategoryAt)
        }
    }

    private val confirmations = HashMap<TrackKey, Confirmation>()
    private val open = LinkedHashMap<TrackKey, AviationEvent>()
    private val recent = ArrayDeque<ArchivedEpisode>()
    val retained: Map<TrackKey, AviationEvent> get() = open
    val closed: List<AviationEvent> get() = recent.map { it.event }

    fun observe(key: TrackKey, track: TrackedAircraft, sample: Aircraft? = null) {
        val observation = track.latestObservation
        val order = ObservationOrder(sample?.lastSeenAt ?: sample?.position?.updatedAt, sample?.receivedAt ?: observation.receivedAt)
        val lastConfirmation = confirmations[key]
        // A later delivery of the same dated live sample cannot reverse an explicit confirmation.
        val tiedLiveSample = sample?.providerId != null && order.observedAt != null &&
            order.observedAt == lastConfirmation?.order?.observedAt
        val code = sample?.squawk.takeIf { !tiedLiveSample && (lastConfirmation == null || order > lastConfirmation.order) }
        val category = EmergencyCategory.fromSquawk(code)
        if (code != null) {
            val previousCategoryAt = if (lastConfirmation?.category != category) lastConfirmation?.order
                else lastConfirmation?.previousCategoryAt
            confirmations[key] = Confirmation(category, order, previousCategoryAt)
        }
        val state = if (track.state == TrackState.LOST) AviationEventState.DATA_LOST else AviationEventState.ACTIVE
        val position = track.positionObservation?.position?.coordinates
        val time = order.observedAt ?: order.receivedAt
        val previous = open[key]?.let {
            it.copy(identity = observation.identity, callsign = observation.flight.callsign ?: it.callsign,
                lastPosition = position ?: it.lastPosition, state = state)
        }

        if (previous != null && code != null && category != previous.category) {
            open.remove(key)
            val closedState = if (category == null) AviationEventState.CLEARED else AviationEventState.CHANGED
            archive(previous.copy(state = closedState), lastConfirmation, order)
        } else if (previous != null) {
            open[key] = if (category == null) previous else previous.copy(lastObservedAt = maxOf(previous.lastObservedAt, time))
            return
        }

        if (category != null) {
            open[key] = AviationEvent(UUID.randomUUID(), key, observation.identity, observation.flight.callsign, category, time, time, position, state)
        }
    }

    fun lose(key: TrackKey) {
        confirmations.remove(key)
        open.remove(key)?.let { archive(it.copy(state = AviationEventState.DATA_LOST)) }
    }

    fun promote(local: TrackKey, canonical: TrackKey, merged: TrackedAircraft) {
        val localConfirmation = confirmations.remove(local)
        val canonicalConfirmation = confirmations[canonical]
        val localEvent = open.remove(local)?.copy(trackKey = canonical)
        val canonicalEvent = open.remove(canonical)
        // The confirmation can outlive an open event and any subsequent observations without a code.
        val localWins = localConfirmation != null &&
            (canonicalConfirmation == null || localConfirmation.order > canonicalConfirmation.order)
        val winner = if (localWins) localConfirmation else canonicalConfirmation
        val older = if (localWins) canonicalConfirmation else localConfirmation
        val active = if (localWins) localEvent else canonicalEvent
        val superseded = if (localWins) canonicalEvent else localEvent

        if (winner != null) {
            val olderBoundary = older?.let { if (it.category == winner.category) it.previousCategoryAt else it.order }
            val boundary = listOfNotNull(winner.previousCategoryAt, olderBoundary).maxOrNull()
            confirmations[canonical] = winner.copy(previousCategoryAt = boundary)
            if (active != null && superseded != null && active.category == superseded.category) {
                // A confirmation before a known change belongs to a previous episode.
                val sameEpisode = older != null && (boundary == null || older.order > boundary)
                open[canonical] = if (sameEpisode) {
                    val start = minOf(active.firstObservedAt, superseded.firstObservedAt)
                    val boundaryTime = boundary?.let { it.observedAt ?: it.receivedAt }
                    active.copy(id = requireNotNull(canonicalEvent).id,
                        firstObservedAt = start.takeIf { boundaryTime == null || it > boundaryTime }
                            ?: active.firstObservedAt)
                } else active
            } else {
                if (active != null) open[canonical] = active
                if (superseded != null && older != null && recent.none { it.covers(superseded, older) }) {
                    val state = if (winner.category == null) AviationEventState.CLEARED else AviationEventState.CHANGED
                    archive(superseded.copy(state = state), older, winner.order)
                }
            }
        }
        observe(canonical, merged)
    }

    private fun archive(
        event: AviationEvent,
        lastConfirmation: Confirmation? = null,
        endedAt: ObservationOrder? = null
    ) {
        if (recent.size >= 256) recent.removeFirst()
        recent.addLast(ArchivedEpisode(event, lastConfirmation, endedAt))
    }
}
