package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.METERS_PER_NAUTICAL_MILE
import com.yenot.atm01.core.domain.settings.AltitudeUnit
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.SpeedUnit
import com.yenot.atm01.core.domain.settings.VerticalSpeedUnit
import com.yenot.atm01.core.model.Aircraft
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.roundToInt

private const val UNKNOWN = "---"
private const val METERS_PER_FOOT = 0.3048
private const val SECONDS_PER_MINUTE = 60.0
private const val SECONDS_PER_HOUR = 3_600.0

internal data class AircraftInfoValues(
    val trackedCount: String,
    val callsign: String,
    val registration: String,
    val aircraftType: String,
    val icao24: String,
    val barometricAltitude: String,
    val groundSpeed: String,
    val track: String,
    val verticalSpeed: String,
    val squawk: String,
    val departure: String,
    val destination: String,
    val positionAge: String
)

// Drop binary conversion noise, retaining fractional flight levels and the source feet.
private fun detailedLevel(level: Double): String {
    val fl = BigDecimal.valueOf(level).round(MathContext(14)).stripTrailingZeros()
    val decimal = fl.toPlainString()
    val padding = (3 - decimal.substringBefore('.').length).coerceAtLeast(0)
    return "FL${"0".repeat(padding)}$decimal / ${fl.movePointRight(2).toPlainString()} FT"
}

internal fun formatAircraftInfo(
    trackedCount: Int?,
    aircraft: Aircraft?,
    now: Instant,
    locale: Locale,
    settings: InstrumentSettings = InstrumentSettings()
): AircraftInfoValues {
    val number = NumberFormat.getIntegerInstance(locale).apply {
        roundingMode = RoundingMode.HALF_UP
    }
    val verticalNumber = if (settings.verticalSpeedUnit == VerticalSpeedUnit.MPS) {
        NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = 2
            roundingMode = RoundingMode.HALF_UP
        }
    } else number
    val position = aircraft?.position
    val height = com.yenot.atm01.core.domain.units.height(position?.barometricAltitudeMeters,
        position?.geometricAltitudeMeters,settings.altitudeUnit)
    val motion = aircraft?.motion
    val positionAgeSeconds = position?.updatedAt?.let { Duration.between(it, now).seconds.coerceAtLeast(0) }

    return AircraftInfoValues(
        trackedCount = trackedCount?.let { number.format(it) } ?: UNKNOWN,
        callsign = displayText(aircraft?.flight?.callsign),
        registration = displayText(aircraft?.identity?.registration),
        aircraftType = displayText(aircraft?.identity?.aircraftType),
        icao24 = displayText(aircraft?.identity?.icao24?.uppercase(Locale.ROOT)),
        barometricAltitude = if (height?.unit == "FL") detailedLevel(height.value) else height?.takeUnless { it.basis == "GEO" }?.text {
            number.format(if (kotlin.math.abs(it) < 0.5) 0.0 else it)
        } ?: UNKNOWN,
        groundSpeed = number.withUnit(
            motion?.groundSpeedMetersPerSecond?.let { speedValue(it, settings.speedUnit) },
            settings.speedUnit.name
        ),
        track = motion?.trackDegrees?.let { "${number.format(it.roundToInt() % 360)}°" } ?: UNKNOWN,
        verticalSpeed = verticalNumber.withUnit(
            motion?.verticalRateMetersPerSecond?.let { verticalSpeedValue(it, settings.verticalSpeedUnit) },
            settings.verticalSpeedUnit.name
        ),
        squawk = displayText(aircraft?.squawk),
        departure = displayText(aircraft?.flight?.departureAirport),
        destination = displayText(aircraft?.flight?.arrivalAirport),
        positionAge = positionAgeSeconds?.let { "${number.format(it)} s" } ?: UNKNOWN
    )
}

private fun NumberFormat.withUnit(value: Double?, unit: String): String {
    val finiteValue = value?.takeIf { it.isFinite() } ?: return UNKNOWN
    // Avoid displaying a signed zero when a small negative value rounds to zero.
    val halfStep = 0.5 * Math.pow(10.0, -maximumFractionDigits.toDouble())
    val displayValue = if (finiteValue > -halfStep && finiteValue < halfStep) 0.0 else finiteValue
    return "${format(displayValue)} $unit"
}

private fun displayText(value: String?): String =
    value?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN


internal fun altitudeMeters(value: Double, unit: AltitudeUnit): Double =
    if (unit.filterUnit == AltitudeUnit.FT) value * METERS_PER_FOOT else value

internal fun altitudeValue(meters: Double, unit: AltitudeUnit): Double =
    if (unit.filterUnit == AltitudeUnit.FT) meters / METERS_PER_FOOT else meters

internal fun speedValue(metersPerSecond: Double, unit: SpeedUnit): Double =
    metersPerSecond * (SECONDS_PER_HOUR / if (unit == SpeedUnit.KT) METERS_PER_NAUTICAL_MILE else 1_000.0)

internal fun verticalSpeedValue(metersPerSecond: Double, unit: VerticalSpeedUnit): Double =
    if (unit == VerticalSpeedUnit.FPM) metersPerSecond * (SECONDS_PER_MINUTE / METERS_PER_FOOT) else metersPerSecond
