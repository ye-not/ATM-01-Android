package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.METERS_PER_NAUTICAL_MILE
import com.yenot.atm01.core.domain.settings.DistanceUnit
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

internal fun formatRadarDistance(meters: Double, unit: DistanceUnit, locale: Locale): String {
    val number = NumberFormat.getNumberInstance(locale).apply {
        maximumFractionDigits = 2
        isGroupingUsed = false
    }
    val metersPerUnit = when (unit) {
        DistanceUnit.NM -> METERS_PER_NAUTICAL_MILE
        DistanceUnit.KM -> 1_000.0
    }
    return "${number.format(meters / metersPerUnit)} ${unit.name}"
}

internal fun com.yenot.atm01.core.domain.radar.AlertRadius.display(unit: DistanceUnit): String =
    if (nauticalMiles == 0) label else formatRadarDistance(nauticalMiles * METERS_PER_NAUTICAL_MILE,unit,Locale.ROOT)

internal fun com.yenot.atm01.core.domain.radar.AlertRadius.radarLabel(unit: DistanceUnit): String =
    if (nauticalMiles == 0 || unit == DistanceUnit.NM) label
    else "${(nauticalMiles * METERS_PER_NAUTICAL_MILE / 1000.0).roundToInt()} KM"
