package com.yenot.atm01.data.live

import android.util.JsonReader
import android.util.JsonToken
import com.yenot.atm01.core.model.*
import java.io.IOException
import java.io.StringReader
import java.time.Instant
import kotlin.math.roundToLong

private typealias Fields = Map<String, Any>
private val supportedFields = setOf(
    "hex", "type", "r", "t", "category", "lat", "lon", "alt_baro", "alt_geom", "gs", "track",
    "true_heading", "baro_rate", "geom_rate", "flight", "squawk", "emergency", "seen", "seen_pos", "mlat"
)
private val address = Regex("~?[0-9a-f]{6}")
private val octal = Regex("[0-7]{4}")
private val localTypes = setOf("adsb_other", "adsr_other", "tisb_other", "tisb_trackfile")
private val adsbTypes = setOf("adsb_icao", "adsb_icao_nt", "adsb_other")

internal fun decodeAircraft(body: String, provider: Provider, received: Instant, onTime: (Instant) -> Unit = {}): List<Aircraft> {
    try {
        return JsonReader(StringReader(body)).use { json ->
            var epoch: Double? = null
            var rows: List<Fields>? = null
            json.beginObject()
            while (json.hasNext()) {
                when (json.nextName()) {
                    "now" -> {
                        if (epoch != null || json.peek() != JsonToken.NUMBER) throw InvalidPayload()
                        epoch = json.nextDouble()
                    }
                    "ac" -> {
                        if (rows != null) throw InvalidPayload()
                        json.beginArray()
                        val records = mutableListOf<Fields>()
                        while (json.hasNext()) {
                            if (records.size >= 20000) throw InvalidPayload()
                            if (json.peek() == JsonToken.BEGIN_OBJECT) {
                                records.add(json.record())
                            } else {
                                json.skipValue()
                                records.add(emptyMap())
                            }
                        }
                        json.endArray()
                        rows = records
                    }
                    "error" -> throw InvalidPayload()
                    else -> json.skipValue()
                }
            }
            json.endObject()
            if (json.peek() != JsonToken.END_DOCUMENT) throw InvalidPayload()
            val timestamp = epoch ?: throw InvalidPayload()
            val millis = if (provider.milliseconds) timestamp else timestamp * 1000
            if (millis !in 0.0..253402300799999.0) throw InvalidPayload()
            val snapshot = Instant.ofEpochMilli(millis.roundToLong())
            val observations = rows?.mapNotNull { it.aircraft(snapshot, provider.id, received) } ?: throw InvalidPayload()
            if (observations.isEmpty() && rows.isNotEmpty()) throw InvalidPayload()
            onTime(snapshot)
            observations
        }
    } catch (_: IOException) {
        throw InvalidPayload()
    } catch (_: IllegalStateException) {
        throw InvalidPayload()
    } catch (_: NumberFormatException) {
        throw InvalidPayload()
    }
}

private fun JsonReader.record(): Fields {
    val fields = mutableMapOf<String, Any>()
    beginObject()
    while (hasNext()) {
        val name = nextName()
        if (name !in supportedFields) {
            skipValue()
            continue
        }
        when (peek()) {
            JsonToken.STRING -> fields[name] = nextString()
            JsonToken.NUMBER -> nextString().toDoubleOrNull()?.takeIf { it.isFinite() }?.let { fields[name] = it }
            JsonToken.BEGIN_ARRAY -> if (name == "mlat") {
                beginArray()
                fields[name] = hasNext()
                while (hasNext()) skipValue()
                endArray()
            } else skipValue()
            else -> skipValue()
        }
    }
    endObject()
    return fields
}

private fun Fields.aircraft(snapshot: Instant, source: String, received: Instant): Aircraft? {
    fun text(field: String) = (get(field) as? String)?.trim()?.takeIf { it.isNotEmpty() }
    fun number(field: String) = get(field) as? Double
    fun degrees(field: String) = number(field)?.takeIf { it >= 0 && it < 360 }
    fun observed(field: String) = number(field)?.takeIf { it >= 0 && it <= snapshot.toEpochMilli() / 1000.0 }
        ?.let { snapshot.minusMillis((it * 1000).roundToLong()) }

    val hex = text("hex")?.lowercase()?.takeIf(address::matches) ?: return null
    val type = text("type")
    val local = hex.startsWith('~') || type in localTypes
    val id = if (local) "~${hex.removePrefix("~")}" else hex
    val lat = number("lat")
    val lon = number("lon")
    if (containsKey("lat") || containsKey("lon")) {
        if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    }
    val ground = text("alt_baro") == "ground"
    val position = if (lat != null && lon != null) {
        AircraftPosition(lat, lon, number("alt_baro")?.times(0.3048), number("alt_geom")?.times(0.3048),
            observed("seen_pos"))
    } else null
    val vertical = number("baro_rate") ?: number("geom_rate")
    return Aircraft(
        identity = AircraftIdentity(id, hex.takeUnless { local }, text("r"), text("t"), category = text("category")),
        position = position,
        motion = AircraftMotion(
            groundSpeedMetersPerSecond = number("gs")?.takeIf { it >= 0 }?.times(1852.0 / 3600),
            trackDegrees = degrees("track"),
            headingDegrees = degrees("true_heading"),
            verticalRateMetersPerSecond = vertical?.times(0.3048 / 60),
            onGround = when {
                ground -> true
                number("alt_baro") != null -> false
                else -> null
            }
        ),
        flight = AircraftFlight(text("flight")),
        squawk = text("squawk")?.takeIf(octal::matches),
        emergency = text("emergency"),
        sourceId = source,
        lastSeenAt = observed("seen"),
        receivedAt = received,
        providerId = source,
        nonIcao = local,
        adsb = when (type) {
            in adsbTypes -> true
            "other", null -> null
            "mlat", "mode_s", "adsc", "adsr_other", "adsr_icao", "tisb_other", "tisb_icao", "tisb_trackfile" -> false
            else -> null
        },
        mlat = if (type == "mlat") true else get("mlat") as? Boolean
    )
}
