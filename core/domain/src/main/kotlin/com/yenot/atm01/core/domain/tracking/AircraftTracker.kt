package com.yenot.atm01.core.domain.tracking

import com.yenot.atm01.core.domain.events.EmergencyEvents
import com.yenot.atm01.core.domain.datasource.AircraftDataSource
import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.AircraftSnapshot
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.core.model.Aircraft
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The owner of one active source's retained tracks. Start a new instance for a different source or replay seek. */
class AircraftTracker(
    private val sourceId: String,
    private val policy: TrackingPolicy,
    private val clock: TrackingClock = TrackingClock.system(),
    private val worker: CoroutineDispatcher = Dispatchers.Default
) {
    init {
        require(sourceId.isNotBlank())
    }

    private val providerLimits = policy.liveIntervals.keys.associateWith(policy::forProvider)
    private fun limitsFor(provider: String?) = providerLimits[provider] ?: policy
    private val mutex = Mutex()
    private val subscription = Mutex()
    private val origin = clock.now()
    private var elapsed = origin.elapsed
    private val tracks = LinkedHashMap<TrackKey, TrackedAircraft>()
    // Retain one local alias per provider per live track across position handovers.
    private val providerAliases = HashMap<TrackKey, MutableMap<String, String>>()
    private val emergencies = EmergencyEvents()
    private val history = TrackHistory(policy.maxTrailPointsPerTrack)
    // Recent expirations prevent undated repeats from being reinserted indefinitely.
    private val retired = LinkedHashSet<TrackKey>()
    private val state = MutableStateFlow(AirspaceSnapshot(status = DataSourceStatus(sourceId)))
    val snapshots = state.asStateFlow()

    /** Installed by the session owner before collection. Never perform I/O in this callback. */
    @Volatile var onPublished: ((AirspaceSnapshot, Instant) -> Unit)? = null

    /**
     * The caller owns cancellation and can supply one shared tick stream. Cancelling leaves the last
     * published snapshot intact. A new query can be collected once the previous collection has stopped.
     */
    suspend fun collect(
        source: AircraftDataSource,
        query: AircraftQuery,
        ticks: Flow<Unit> = emptyFlow()
    ) = withContext(worker) {
        require(source.info.id == sourceId)
        check(subscription.tryLock()) { "An aircraft source is already being collected" }
        try {
            // Take ticks as timer notifications. A completed source also stops collection of ticks.
            coroutineScope {
                val timer = launch { ticks.collect { advanceTime() } }
                try {
                    source.observeAircraft(query).collect { accept(it) }
                } finally {
                    timer.cancel()
                }
            }
        } finally {
            subscription.unlock()
        }
    }

    suspend fun accept(event: DataSourceEvent) = withContext(worker) {
        mutex.withLock {
            when (event) {
                is DataSourceEvent.Snapshot -> if (event.data.sourceId == sourceId) ingest(event.data)
                is DataSourceEvent.Failure -> if (event.sourceId == sourceId) {
                    val previous = state.value
                    val status = checkNotNull(previous.status)
                    val now = now()
                    expire(now)
                    val error = event.error
                    val updated = if (status.lastError == error ||
                        status.lastAttemptAt?.isAfter(error.occurredAt) == true
                    ) status else status.copy(
                        state = DataSourceState.DEGRADED,
                        lastAttemptAt = error.occurredAt,
                        lastError = error,
                        consecutiveFailures = (status.consecutiveFailures.toLong() + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                        lastResponseTimeMillis = null
                    )
                    publish(updated, previous.lastSuccessfulQuery, previous.reportedCount, now)
                }
            }
        }
    }

    suspend fun advanceTime() = withContext(worker) {
        mutex.withLock {
            val now = now()
            expire(now)
            val previous = state.value
            publish(checkNotNull(previous.status), previous.lastSuccessfulQuery, previous.reportedCount, now)
        }
    }

    fun motionTime(): TrackingPredictionTime = TrackingPredictionTime(now(), policy.extrapolateFor)

    @Synchronized
    private fun now(): Instant {
        elapsed = maxOf(elapsed, clock.now().elapsed)
        return origin.utc.plus(elapsed.minus(origin.elapsed))
    }

    @Volatile var responses: Map<String,Receipt> = emptyMap()
        private set

    private fun ingest(snapshot: AircraftSnapshot) {
        val now = now()
        expire(now)
        val valid = snapshot.aircraft.filter {
            it.sourceId == sourceId && it.position?.updatedAt?.isAfter(now) != true && it.lastSeenAt?.isAfter(now) != true
        }
        val aliases = HashMap<String, MutableSet<String>>()
        for ((key, track) in tracks) {
            if (key.kind != TrackKeyKind.ICAO24) continue
            providerAliases[key]?.values?.forEach { aliases.getOrPut(it) { HashSet() }.add(key.value) }
            aliases.getOrPut(track.latestObservation.identity.id) { HashSet() }.add(key.value)
            track.positionObservation?.let { aliases.getOrPut(it.identity.id) { HashSet() }.add(key.value) }
        }
        for (observation in valid) {
            observation.identity.icao24?.lowercase()?.let {
                aliases.getOrPut(observation.identity.id) { HashSet() }.add(it)
            }
        }
        var accepted = 0
        var missing = 0
        var stale = 0
        var duplicates = 0
        var other = 0
        val reported = HashSet<TrackKey>()
        // Sort known identities first so a local key can be promoted before processing undated aliases.
        for (observation in valid.sortedBy { it.identity.icao24 == null }) {
            val identity = observation.identity
            val known = aliases[identity.id].orEmpty()
            val localKey = TrackKey(sourceId, TrackKeyKind.SOURCE_LOCAL, identity.id)
            if (known.size > 1 && tracks.remove(localKey) != null) {
                emergencies.lose(localKey)
                history.remove(localKey)
                retire(localKey)
            }
            val icao = identity.icao24?.lowercase() ?: known.singleOrNull()
            if (icao == null && known.size > 1) { other++; continue }
            val key = icao?.let { TrackKey(sourceId, TrackKeyKind.ICAO24, it) } ?: localKey
            if (key != localKey && known.size == 1) promote(localKey, key)
            reported.add(key)
            val time = observation.position?.updatedAt
            val previousTime = tracks[key]?.positionObservation?.position?.updatedAt
            val previousFix = tracks[key]?.positionObservation
            // A live transponder cannot cross continents between consecutive fixes.
            // Use escape velocity as a deliberately loose physical bound, with one second
            // for timestamp quantization. Do not compare stale tracks or simulator jumps.
            if (previousTime != null && time != null && time > previousTime &&
                observation.providerId in providerLimits && previousFix?.providerId in providerLimits &&
                tracks[key]?.state == TrackState.CURRENT) {
                val seconds = Duration.between(previousTime,time).toMillis()/1000.0
                val meters = com.yenot.atm01.core.domain.geo.SphericalGeodesy.inverse(
                    previousFix!!.position!!.coordinates,observation.position!!.coordinates).distanceMeters
                if (meters > 11200.0 * (seconds + 1)) { other++; continue }
            }
            update(key, observation, now)
            when {
                time == null -> missing++
                time == previousTime -> duplicates++
                previousTime != null && time < previousTime -> stale++
                tracks[key]?.positionObservation?.position?.updatedAt == time -> accepted++
                previousTime == null && tracks.size >= policy.maxTargets -> other++
                else -> stale++
            }
            if (identity.icao24 != null && key in tracks) {
                observation.providerId?.let { provider ->
                    providerAliases.getOrPut(key) { HashMap() }[provider] = identity.id
                }
            }
        }
        snapshot.provider?.let { provider ->
            if (provider in policy.liveIntervals) {
                val receipt = Receipt(snapshot.receivedAt, snapshot.aircraft.size,accepted,stale,
                    snapshot.aircraft.size - valid.size,duplicates,missing,other,
                    snapshot.generated,snapshot.httpDate)
                responses = responses + (provider to receipt.checked(responses[provider]))
            }
        }
        expire(now)
        val old = state.value
        val status = checkNotNull(old.status)
        if (snapshot.aircraft.isNotEmpty() && valid.isEmpty() ||
            status.lastAttemptAt?.isAfter(snapshot.receivedAt) == true
        ) {
            // A malformed or superseded batch supplies no new count or source health.
            publish(status, old.lastSuccessfulQuery, old.reportedCount, now)
            return
        }
        publish(status.copy(
            state = DataSourceState.ACTIVE,
            lastAttemptAt = snapshot.receivedAt,
            lastSuccessAt = snapshot.receivedAt,
            lastError = null,
            consecutiveFailures = 0,
            lastResponseTimeMillis = null
        ), snapshot.query, reported.size.takeUnless { snapshot.aircraft.isNotEmpty() && it == 0 }, now)
    }

    private fun promote(local: TrackKey, canonical: TrackKey) {
        val existing = tracks.remove(local)
        if (existing != null) {
            val merged = tracks[canonical]?.let { mergeTracks(it, existing) } ?: existing
            val aliases = (merged.promotedFrom + (local to existing.trackedSince)).entries
                .toList().takeLast(policy.maxTargets).associate { it.key to it.value }
            val promoted = merged.copy(promotedFrom = java.util.Collections.unmodifiableMap(aliases))
            tracks[canonical] = promoted
            emergencies.promote(local, canonical, promoted)
            history.promote(local, canonical)
        }
        if (retired.remove(local) && canonical !in tracks) retire(canonical)
    }

    private fun update(key: TrackKey, observation: Aircraft, now: Instant) {
        val old = tracks[key]
        val limits = limitsFor(observation.providerId)
        val dated = observation.position?.updatedAt ?: observation.lastSeenAt.takeIf { observation.position == null }
        val fresh = dated != null && Duration.between(dated, now) < limits.freshFor
        val position = observation.takeIf {
            val fix = it.position ?: return@takeIf false
            fix.updatedAt?.let { time -> Duration.between(time, now) < limits.retainFor } ?: true
        }
        val fixTime = position?.position?.updatedAt
        val evidence = when {
            fixTime != null -> fixTime
            old?.positionObservation?.position?.updatedAt != null -> null
            else -> dated
        }
        if (old == null) {
            val initialStale = observation.providerId in policy.liveIntervals && fixTime != null &&
                Duration.between(fixTime,now) < limits.lostAfter && key !in retired
            if ((!fresh && !initialStale && (dated != null || key in retired)) || tracks.size >= policy.maxTargets) return
            retired.remove(key)
            val created = TrackedAircraft(observation, position, evidence, now,
                if (fresh) TrackState.CURRENT else TrackState.STALE)
            tracks[key] = created
            emergencies.observe(key, created, observation)
            history.append(key, position?.position)
            return
        }
        if (old.state == TrackState.LOST && !fresh && !(observation.providerId in providerLimits &&
                fixTime != null && Duration.between(fixTime,now) < limits.lostAfter)) return
        val next = mergeTracks(old, TrackedAircraft(observation, position, evidence, old.trackedSince, old.state))
        val updated = next.copy(state = classify(next, now))
        if (updated != old) {
            tracks[key] = updated
            if (updated.positionObservation !== old.positionObservation) {
                history.append(key, updated.positionObservation?.position)
            }
        }
        // An explicit code may predate the latest metadata but follow the last explicit code.
        if (updated != old || observation.squawk != null) emergencies.observe(key, updated, observation)
    }

    private fun mergeTracks(old: TrackedAircraft, candidate: TrackedAircraft): TrackedAircraft {
        val observations = old.latestObservation
        val next = candidate.latestObservation
        val nextTime = next.lastSeenAt ?: next.position?.updatedAt
        val oldTime = observations.lastSeenAt ?: observations.position?.updatedAt
        val primary = if (next.copy(receivedAt = observations.receivedAt) != observations &&
            (isNewer(nextTime, oldTime, next.receivedAt, observations.receivedAt) ||
                nextTime == oldTime && next.receivedAt > observations.receivedAt)
        ) next else observations
        val secondary = if (primary === next) observations else next
        val newerCode = next.squawk != null && (observations.squawk == null ||
            candidate.squawkAt?.let { old.squawkAt == null || it > old.squawkAt } == true)
        val nextMetadata = if (primary.providerId == null || secondary.providerId == null) primary else
            primary.copy(squawk = if (newerCode) next.squawk else observations.squawk,
                identity = primary.identity.copy(
                registration = primary.identity.registration ?: secondary.identity.registration,
                aircraftType = primary.identity.aircraftType ?: secondary.identity.aircraftType,
                category = primary.identity.category ?: secondary.identity.category),
                flight = primary.flight.copy(callsign = primary.flight.callsign ?: secondary.flight.callsign))
        val currentFix = old.positionObservation
        val nextFix = candidate.positionObservation
        val position = when {
            nextFix == null -> currentFix
            currentFix == null -> nextFix
            nextFix.providerId != null && currentFix.providerId != null &&
                nextFix.position?.updatedAt != null && nextFix.position?.updatedAt == currentFix.position?.updatedAt -> {
                val preferNext = when {
                    nextFix.mlat == true && currentFix.adsb == true -> false
                    currentFix.mlat == true && nextFix.adsb == true -> true
                    else -> nextFix.providerId == "adsb.fi" && currentFix.providerId != "adsb.fi"
                }
                val best = if (preferNext) nextFix else currentFix
                val extra = if (preferNext) currentFix else nextFix
                val pos = best.position!!
                val other = extra.position!!
                val motion = best.motion
                if (pos.coordinates != other.coordinates ||
                    motion.onGround != null && extra.motion.onGround != null && motion.onGround != extra.motion.onGround) best
                else best.copy(position = pos.copy(
                    barometricAltitudeMeters = pos.barometricAltitudeMeters ?: other.barometricAltitudeMeters,
                    geometricAltitudeMeters = pos.geometricAltitudeMeters ?: other.geometricAltitudeMeters),
                    motion = motion.copy(
                        groundSpeedMetersPerSecond = motion.groundSpeedMetersPerSecond ?: extra.motion.groundSpeedMetersPerSecond,
                        trackDegrees = motion.trackDegrees ?: extra.motion.trackDegrees,
                        headingDegrees = motion.headingDegrees ?: extra.motion.headingDegrees,
                        verticalRateMetersPerSecond = motion.verticalRateMetersPerSecond ?: extra.motion.verticalRateMetersPerSecond,
                        onGround = motion.onGround ?: extra.motion.onGround))
            }
            nextFix.position == currentFix.position && nextFix.motion == currentFix.motion -> currentFix
            isNewer(nextFix.position?.updatedAt, currentFix.position?.updatedAt, nextFix.receivedAt, currentFix.receivedAt) -> nextFix
            else -> currentFix
        }
        val evidence = if (position == null) later(old.lastObservedAt, candidate.lastObservedAt)
        else position.position?.updatedAt
        return old.copy(
            latestObservation = nextMetadata,
            squawkAt = if (newerCode) candidate.squawkAt else old.squawkAt,
            positionObservation = position,
            lastObservedAt = evidence,
            trackedSince = minOf(old.trackedSince, candidate.trackedSince)
        )
    }

    private fun later(first: Instant?, second: Instant?): Instant? = when {
        first == null -> second
        second == null -> first
        else -> maxOf(first, second)
    }

    private fun isNewer(nextTime: Instant?, oldTime: Instant?, nextReceipt: Instant, oldReceipt: Instant): Boolean =
        if (nextTime == null) oldTime == null && nextReceipt > oldReceipt
        else oldTime == null || nextTime > oldTime

    private fun classify(track: TrackedAircraft, now: Instant): TrackState {
        val limits = limitsFor((track.positionObservation ?: track.latestObservation).providerId)
        val age = Duration.between(track.lastObservedAt ?: track.trackedSince, now)
        return when {
            age >= limits.lostAfter -> TrackState.LOST
            track.lastObservedAt == null || age >= limits.freshFor -> TrackState.STALE
            else -> TrackState.CURRENT
        }
    }

    private fun expire(now: Instant) {
        val cutoff = now.minus(TrackHistorySnapshot.WINDOW)
        val iterator = tracks.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val track = entry.value
            if (Duration.between(track.lastObservedAt ?: track.trackedSince, now) >= limitsFor((track.positionObservation ?: track.latestObservation).providerId).retainFor) {
                retire(entry.key)
                if (entry.key.kind == TrackKeyKind.ICAO24) {
                    retire(TrackKey(sourceId, TrackKeyKind.SOURCE_LOCAL, track.latestObservation.identity.id))
                }
                providerAliases.remove(entry.key)
                emergencies.lose(entry.key)
                history.remove(entry.key)
                iterator.remove()
            } else {
                history.prune(entry.key, cutoff)
                val lifecycle = classify(track, now)
                if (lifecycle != track.state) {
                    val updated = track.copy(state = lifecycle)
                    entry.setValue(updated)
                    emergencies.observe(entry.key, updated)
                }
            }
        }
    }

    private fun retire(key: TrackKey) {
        if (retired.add(key) && retired.size > policy.maxTargets) retired.remove(retired.first())
    }

    private fun publish(status: DataSourceStatus, query: AircraftQuery?, reportedCount: Int?, now: Instant) {
        val previous = state.value
        val trails = history.snapshot(now)
        if (trails !== previous.history || status != previous.status || query != previous.lastSuccessfulQuery ||
            reportedCount != previous.reportedCount || tracks != previous.targets ||
            emergencies.retained != previous.emergencies
        ) {
            val next = AirspaceSnapshot(status, query, reportedCount, tracks, trails, emergencies.retained, emergencies.closed)
            state.value = next
            onPublished?.invoke(next, now)
        }
    }
}
