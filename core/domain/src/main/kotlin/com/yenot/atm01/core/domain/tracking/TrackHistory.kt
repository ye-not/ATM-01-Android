package com.yenot.atm01.core.domain.tracking

import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.core.model.GeoPoint
import java.time.Duration
import java.time.Instant
import java.util.Collections

data class HistoricalFix(val coordinates: GeoPoint, val observedAt: Instant)

/** Lists are immutable and shared across successive publications when the track did not change. */
class TrackHistorySnapshot internal constructor(
    val asOf: Instant,
    tracks: Map<TrackKey, List<HistoricalFix>>
) {
    val tracks: Map<TrackKey, List<HistoricalFix>> = Collections.unmodifiableMap(tracks.toMap())

    companion object {
        val WINDOW: Duration = Duration.ofMinutes(15)
        val EMPTY = TrackHistorySnapshot(Instant.EPOCH, emptyMap())
    }
}

/** Owned by AircraftTracker and accessed under its existing mutex. */
internal class TrackHistory(private val maxPoints: Int) {
    private val buffers = LinkedHashMap<TrackKey, ArrayDeque<HistoricalFix>>()
    private val publishedTracks = HashMap<TrackKey, List<HistoricalFix>>()
    private val dirty = HashSet<TrackKey>()
    private var published = TrackHistorySnapshot.EMPTY

    fun append(key: TrackKey, position: AircraftPosition?) {
        val time = position?.updatedAt ?: return
        val samples = buffers[key] ?: run {
            if (buffers.size >= MAX_TRACKS) return
            ArrayDeque<HistoricalFix>().also { buffers[key] = it }
        }
        if (samples.lastOrNull()?.observedAt?.let { time <= it } == true) return
        samples.addLast(HistoricalFix(position.coordinates, time))
        compact(samples)
        dirty += key
    }

    fun prune(key: TrackKey, cutoff: Instant) {
        val samples = buffers[key] ?: return
        if (samples.first().observedAt >= cutoff) return
        while (samples.firstOrNull()?.observedAt?.let { it < cutoff } == true) samples.removeFirst()
        if (samples.isEmpty()) buffers.remove(key)
        dirty += key
    }

    fun remove(key: TrackKey) {
        if (buffers.remove(key) != null) dirty += key
    }

    fun promote(local: TrackKey, canonical: TrackKey) {
        val source = buffers.remove(local) ?: return
        dirty += local
        val existing = buffers[canonical]
        if (existing == null) {
            buffers[canonical] = source
        } else {
            // Prefer the canonical observation at an ambiguous timestamp.
            val merged = (existing + source).distinctBy(HistoricalFix::observedAt).sortedBy(HistoricalFix::observedAt)
            buffers[canonical] = ArrayDeque(merged).also(::compact)
        }
        dirty += canonical
    }

    fun snapshot(now: Instant): TrackHistorySnapshot {
        if (dirty.isEmpty()) return published
        for (key in dirty) {
            val samples = buffers[key]
            if (samples == null) publishedTracks.remove(key)
            else publishedTracks[key] = Collections.unmodifiableList(samples.toList())
        }
        dirty.clear()
        published = TrackHistorySnapshot(now, publishedTracks)
        return published
    }

    private fun compact(samples: ArrayDeque<HistoricalFix>) {
        while (samples.size > maxPoints) {
            // Thin the older portion at capacity; preserve the oldest, newest and all retained original values.
            val keepRecentFrom = maxOf(2, samples.size / 2)
            val previousSize = samples.size
            repeat(previousSize) { index ->
                val sample = samples.removeFirst()
                if (index == 0 || index >= keepRecentFrom || index % 2 == 0) samples.addLast(sample)
            }
        }
    }

    private companion object {
        const val MAX_TRACKS = 1000
    }
}
