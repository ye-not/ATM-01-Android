package com.yenot.atm01.core.domain.events

import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.tracking.*
import com.yenot.atm01.core.model.*
import java.time.Instant
import java.util.UUID

enum class Topic { EMERGENCY, SPECIAL, WATCHLIST, SYSTEM }
enum class MatchField { ICAO24, REGISTRATION, TYPE, CALLSIGN }

data class Rule(val field: MatchField, val values: Set<String>, val name: String,
                val group: String? = null, val enabled: Boolean = true) {
    val topic get() = if (group == null) Topic.WATCHLIST else Topic.SPECIAL
    fun valid() = name.isNotBlank() && name.length <= 48 && values.isNotEmpty() &&
        (group == null || field == MatchField.TYPE && group in groups) &&
        values.all { when (field) {
            MatchField.ICAO24 -> it.matches(Regex("[A-F0-9]{6}"))
            MatchField.TYPE -> it in setOf("ИЛ-76","IL-76") || it.matches(Regex("[A-Z0-9]{2,4}"))
            MatchField.CALLSIGN -> it.matches(Regex("[A-Z0-9]{1,8}"))
            MatchField.REGISTRATION -> it.matches(Regex("[A-Z0-9][A-Z0-9-]{0,15}"))
        } }
    fun matches(a: Aircraft) = enabled && when (field) {
        MatchField.ICAO24 -> a.identity.icao24.takeUnless { a.nonIcao == true }
        MatchField.REGISTRATION -> a.identity.registration
        MatchField.TYPE -> a.identity.aircraftType
        MatchField.CALLSIGN -> a.flight.callsign
    }?.trim()?.uppercase() in values

    companion object {
        val groups = listOf("Heavy transport","Special cargo","Rare passenger","Historic","Experimental","Government","Military","Passenger")
    }
}

data class EventOptions(
    val rules: List<Rule> = factory,
    val audible: Set<Topic> = setOf(Topic.EMERGENCY,Topic.SPECIAL,Topic.WATCHLIST),
    val simulatorSound: Boolean = false,
    val replaySound: Boolean = false
) {
    fun valid() = rules.all { it.valid() } && rules.flatMap { rule ->
        rule.values.map { Triple(rule.topic,rule.field,it) }
    }.let { it.size == it.distinct().size }
    fun sounds(entry: Entry) = entry.topic != Topic.SYSTEM && entry.topic in audible && when (entry.mode) {
        DataSourceType.LIVE -> true
        DataSourceType.SIMULATOR -> simulatorSound
        DataSourceType.REPLAY -> replaySound
    }
    companion object {
        // No validated designator list shipped. Only the exact family name is known.
        val factory = listOf(Rule(MatchField.TYPE,setOf("ИЛ-76","IL-76"),"Ил-76",Rule.groups.first()))
    }
}

data class Entry(val id: String, val topic: Topic, val mode: DataSourceType, val session: String,
                 val source: String, val track: String, val start: Instant, val updated: Instant,
                 val status: String, val reason: String, val aircraft: Aircraft? = null, val revision: Int = 0, val global: Boolean = false)
data class Fix(val track: String, val position: AircraftPosition, val source: String)
data class Delta(val entries: List<Entry>, val fixes: List<Fix>, val alerts: List<Entry>,
                 val promotions: Map<String,String> = emptyMap())
fun Delta.forAlerts(radius: com.yenot.atm01.core.domain.radar.AlertRadius,
                    reference: GeoPoint, frame: AirspaceSnapshot): Delta {
    if (alerts.none { it.topic == Topic.EMERGENCY && !it.global }) return this
    val allowed = radius.matching(reference, frame.emergencies.values).mapTo(hashSetOf()) { it.trackKey.recordKey() }
    return copy(alerts = alerts.filter { it.topic != Topic.EMERGENCY || it.global || it.track in allowed })
}

fun TrackKey.recordKey() = "${kind.name}:$value"

/** Independent, already confirmed active episodes. No geographic query or second tracker. */
fun interface GlobalEmergencyChannel {
    fun active(): List<AviationEvent>
}

/** Inputs are already ordered, reconciled and aged by the single tracker. */
class Journal(val mode: DataSourceType, val source: String, val session: String = UUID.randomUUID().toString(),
              private val global: GlobalEmergencyChannel? = null) {
    val persistent get() = mode != DataSourceType.LIVE
    private val open = mutableMapOf<Pair<String,Topic>,Entry>()
    private val lastFix = mutableMapOf<String,Instant>()
    private var state: String? = null

    fun frame(snapshot: AirspaceSnapshot, now: Instant, rules: List<Rule> = emptyList()): Delta {
        val entries = mutableListOf<Entry>()
        val alerts = mutableListOf<Entry>()
        val fixes = mutableListOf<Fix>()
        val promotions = mutableMapOf<String,String>()
        val present = mutableSetOf<String>()
        val seen = mutableSetOf<Pair<String,Topic>>()
        snapshot.status?.state?.name?.let {
            if (state != it) {
                state = it
                entries += system(now,it)
            }
        }
        val remote = global?.active().orEmpty().asSequence()
            .filter { it.state == AviationEventState.ACTIVE && it.identity.icao24 != null && it.lastObservedAt <= now }
            .take(1000).groupBy { it.identity.icao24!!.lowercase() }
            .mapValues { it.value.maxBy { e -> e.lastObservedAt } }.toMutableMap()
        for ((key, target) in snapshot.targets) {
            val track = key.recordKey()
            present += track
            for (alias in target.promotedFrom.keys) {
                val old = alias.recordKey()
                if (alias in snapshot.targets) continue
                lastFix.remove(old)?.let {
                    promotions[old] = track
                    lastFix[track] = maxOf(lastFix[track] ?: it,it)
                }
                for (topic in Topic.entries) open.remove(old to topic)?.let {
                    promotions[old] = track
                    if (track to topic !in open) open[track to topic] = it.copy(track = track)
                    else entries += it.copy(status = "MERGED",updated = now)
                }
            }
            val a = target.aircraftForDisplay()
            val p = a.position
            val time = p?.updatedAt
            if (p != null && time != null && time > (lastFix[track] ?: Instant.MIN)) {
                lastFix[track] = time
                if (persistent && a.providerId == null && a.sourceId == source) fixes += Fix(track,p,source)
            }
            val other = if (key.kind == TrackKeyKind.ICAO24) remote.remove(key.value.lowercase()) else null
            val emergency = snapshot.emergencies[key] ?: other?.takeIf {
                a.squawk == null || it.lastObservedAt > (target.lastObservedAt ?: Instant.MIN)
            }
            var alert: Entry? = null
            fun match(topic: Topic, reason: String, at: Instant) {
                val index = track to topic
                seen += index
                val old = open[index]
                val status = if (target.state == TrackState.LOST) "DATA_LOST" else "ACTIVE"
                val changed = old != null && topic == Topic.EMERGENCY && old.reason != reason
                if (changed) entries += old!!.copy(status = "CHANGED",updated = at)
                val entry = Entry(old?.id ?: UUID.randomUUID().toString(),topic,mode,session,source,track,
                    old?.start ?: at,maxOf(old?.updated ?: at,at),status,reason,a,(old?.revision ?: 0) + if (changed) 1 else 0, global = topic == Topic.EMERGENCY && other != null)
                if (entry != old) {
                    open[index] = entry
                    entries += entry
                    if (alert == null && (old == null || changed) && status == "ACTIVE" &&
                        (topic == Topic.EMERGENCY || emergency == null)) alert = entry
                }
            }
            if (emergency != null) match(Topic.EMERGENCY, emergency.category.squawk, emergency.lastObservedAt)
            for ((topic, matches) in rules.filter { it.matches(a) }.groupBy { it.topic }) {
                if (target.state == TrackState.CURRENT || track to topic in open)
                    match(topic,matches.joinToString { it.name },target.lastObservedAt ?: now)
            }
            alert?.let { alerts += it }
        }
        for ((icao, event) in remote) {
            val track = TrackKey(source,TrackKeyKind.ICAO24,icao).recordKey()
            val index = track to Topic.EMERGENCY
            seen += index
            val old = open[index]
            if (old != null && old.updated >= event.lastObservedAt) continue
            val reason = event.category.squawk
            val change = old != null && old.reason != reason
            if (change) entries += old!!.copy(status = "CHANGED",updated = event.lastObservedAt)
            val row = Entry(old?.id ?: event.id.toString(),Topic.EMERGENCY,mode,session,source,track,
                old?.start ?: event.firstObservedAt,event.lastObservedAt,"ACTIVE",reason,
                Aircraft(event.identity,flight = AircraftFlight(event.callsign),sourceId = event.sourceId,
                    receivedAt = event.lastObservedAt),(old?.revision ?: 0) + if (change) 1 else 0, global = true)
            open[index] = row
            entries += row
            if (old == null || change) alerts += row
        }
        lastFix.keys.retainAll(present)
        for (index in open.keys.toList()) if (index !in seen) {
            entries += open.remove(index)!!.copy(updated = now,
                status = if (index.first in present) "CLEARED" else "REMOVED")
        }
        return Delta(entries,fixes,alerts,promotions)
    }

    fun information(now: Instant, message: String) =
        Delta(listOf(system(now,message)),emptyList(),emptyList())

    private fun system(now: Instant, reason: String) = Entry(UUID.randomUUID().toString(),
        Topic.SYSTEM,mode,session,source,"",now,now,"INFO",reason)

    fun stop(now: Instant): Delta {
        val rows = open.values.map { it.copy(status = "STOPPED",updated = maxOf(it.updated,now)) }
        open.clear()
        lastFix.clear()
        return Delta(rows + system(now,"STOPPED"), emptyList(), emptyList())
    }
}
