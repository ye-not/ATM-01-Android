package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.settings.AltitudeUnit
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.SpeedUnit
import com.yenot.atm01.core.domain.settings.VerticalSpeedUnit
import com.yenot.atm01.core.model.Aircraft
import java.util.Locale
import kotlin.math.roundToLong

internal data class TagUnits(val altitude: AltitudeUnit, val speed: SpeedUnit, val vertical: VerticalSpeedUnit) {
    constructor(settings: InstrumentSettings) : this(settings.altitudeUnit, settings.speedUnit, settings.verticalSpeedUnit)
}

internal fun formatTag(aircraft: Aircraft, units: TagUnits, full: Boolean): List<String> {
    fun identifier(value: String?): String? = value?.filterNot { it.isISOControl() }?.trim()
        ?.takeIf { it.isNotEmpty() }?.take(16)
    val name = identifier(aircraft.flight?.callsign)
        ?: identifier(aircraft.identity.registration)?.let { "REG $it" }
        ?: aircraft.identity.icao24?.uppercase(Locale.ROOT)?.let { "ICAO $it" }
        ?: "---"
    val position = aircraft.position
    val barometric = position?.barometricAltitudeMeters
    val altitude = barometric ?: position?.geometricAltitudeMeters
    val kind = if (barometric != null) "BARO" else if (altitude != null) "GEO" else "ALT"
    val height = compactValue(altitude?.let { altitudeValue(it, units.altitude) }, units.altitude.name)
    val basic = listOf(name, "$kind $height")
    if (!full) return basic

    val speed = compactValue(aircraft.motion.groundSpeedMetersPerSecond?.let { speedValue(it, units.speed) },
        if (units.speed == SpeedUnit.KT) "KT" else "KM/H")
    val vertical = aircraft.motion.verticalRateMetersPerSecond
    val rate = compactValue(vertical?.let { verticalSpeedValue(it, units.vertical) },
        if (units.vertical == VerticalSpeedUnit.FPM) "FPM" else "M/S")
    val arrow = when {
        vertical == null || !vertical.isFinite() -> ""
        vertical > 0.0 -> "↑ "
        vertical < 0.0 -> "↓ "
        else -> ""
    }
    return basic + listOf("GS $speed", "VS $arrow$rate")
}

private fun compactValue(value: Double?, unit: String): String =
    if (value == null || !value.isFinite() || value !in Long.MIN_VALUE.toDouble()..Long.MAX_VALUE.toDouble()) "---"
    else "${value.roundToLong()} $unit"
