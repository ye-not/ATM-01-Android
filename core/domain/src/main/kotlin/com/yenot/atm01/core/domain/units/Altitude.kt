package com.yenot.atm01.core.domain.units

import com.yenot.atm01.core.domain.events.Entry
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.settings.*
import com.yenot.atm01.core.model.GeoPoint
import java.time.Instant
import kotlin.math.roundToLong

enum class TransitionKind { FIXED, CALCULATED, ASSIGNED }

data class Qnh(val station: String, val source: String, val hPa: Double, val observed: Instant, val expires: Instant) {
    fun valid(time: Instant) = source.isNotBlank() && station.isNotBlank() && hPa.isFinite() && hPa > 0 &&
        time >= observed && time < expires
}

class QnhCache {
    private val slots = LinkedHashMap<String,Qnh>()
    @Synchronized fun put(report: Qnh, now: Instant) {
        if (!report.valid(now) || slots[report.station]?.observed?.isAfter(report.observed) == true) return
        slots[report.station] = report
        if (slots.size > 64) slots.remove(slots.keys.first())
    }
    @Synchronized fun get(station: String, now: Instant) = slots[station]?.takeIf { it.valid(now) }
}

/** Synthetic profiles supply a local pressure conversion. No regional rules are assumed. */
data class TransitionProfile(val source: String, val version: String, val validFrom: Instant,
    val expires: Instant, val covers: (GeoPoint) -> Boolean, val kind: TransitionKind,
    val taFeet: Double, val tlFlightLevel: Double?, val station: String,
    val localFeet: (Double,Qnh) -> Double?)

data class Height(val basis: String, val value: Double, val unit: String) {
    fun text(format: (Double) -> String = { it.roundToLong().toString() }) =
        if (unit == "FL") "FL" + Math.nextUp(value).roundToLong().toString().padStart(3,'0') else "${format(value)} $unit"
    fun display() = if (unit == "FL") text() else "$basis ${text()}"
}

/** Inputs are pressure altitude in metres at standard datum and geometric altitude in metres. */
fun height(baro: Double?, geo: Double?, unit: AltitudeUnit, point: GeoPoint? = null,
           time: Instant? = null, profile: TransitionProfile? = null, report: Qnh? = null): Height? {
    val meters = (baro ?: geo)?.takeIf { it.isFinite() } ?: return null
    val basis = if (baro == null) "GEO" else "BARO"
    if (unit == AltitudeUnit.M) return Height(basis,meters,"M")
    val feet = meters / 0.3048
    if (!feet.isFinite()) return null
    val fallback = Height(basis,feet,"FT")
    if (baro == null || unit == AltitudeUnit.FT || feet < 0 && unit == AltitudeUnit.FL) return fallback
    val fl = Height("STD",feet / 100,"FL")
    if (unit == AltitudeUnit.FL) return fl
    // Display heuristic only. This is neither a local transition rule nor a clearance.
    if (profile == null && unit == AltitudeUnit.AUTO && meters >= 5000 * 0.3048) return fl
    if (profile == null || point == null || time == null || !profile.covers(point) ||
        profile.version.isBlank() || profile.source.isBlank() || time < profile.validFrom ||
        time >= profile.expires || !profile.taFeet.isFinite()) return fallback
    val pressure = report?.takeIf { it.valid(time) && it.station == profile.station }
    if (profile.kind == TransitionKind.CALCULATED && pressure == null) return fallback
    val local = pressure?.let { profile.localFeet(meters,it) }?.takeIf { it.isFinite() }
    val above = profile.tlFlightLevel?.let { it.isFinite() && it > 0 && fl.value > it } == true
    if (above && (local == null || local > profile.taFeet)) return fl
    if (!above && local != null && local < profile.taFeet) return Height("≈QNH",local,"FT")
    return fallback
}

data class AuxIdentity(val id: String, val callsign: String?, val icao: String?, val registration: String?,
    val type: String?, val category: String, val status: String, val utc: Instant)
data class AuxPosition(val altitude: Height?, val distance: Double?, val unit: DistanceUnit,
    val positionTime: Instant?, val current: Boolean)

fun Entry.aux(reference: GeoPoint?, settings: InstrumentSettings): Pair<AuxIdentity,AuxPosition> {
    val a = aircraft
    val p = a?.position
    val meters = if (reference != null && p != null) SphericalGeodesy.inverse(reference,p.coordinates).distanceMeters else null
    return AuxIdentity(track,a?.flight?.callsign,a?.identity?.icao24,a?.identity?.registration,
        a?.identity?.aircraftType,topic.name,status,updated) to AuxPosition(
        height(p?.barometricAltitudeMeters,p?.geometricAltitudeMeters,settings.altitudeUnit),
        meters?.div(if (settings.distanceUnit == DistanceUnit.NM) 1852.0 else 1000.0),
        settings.distanceUnit,p?.updatedAt,status == "ACTIVE" && p?.updatedAt == updated)
}
