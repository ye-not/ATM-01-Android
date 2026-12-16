package com.yenot.atm01.ui.settings

import com.yenot.atm01.core.domain.settings.AltitudeUnit
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.ObservationCenter
import com.yenot.atm01.ui.main.altitudeText
import com.yenot.atm01.ui.main.readAltitude
import com.yenot.atm01.core.domain.settings.MAX_HISTORY_DAYS
import java.time.Duration

internal fun Double.editCoordinate(): String = java.math.BigDecimal.valueOf(this).toPlainString()

internal data class SettingsDraft(
    val values: InstrumentSettings,
    val homeAuto: Boolean? = null,
    val homeLat: String = "",
    val homeLon: String = "",
    val resetRange: Boolean = false,
    val clearCache: Boolean = false,
    val rulesDraft: com.yenot.atm01.core.domain.events.EventOptions? = null,
    val latitude: String = values.observationCenter?.latitudeDegrees?.editCoordinate().orEmpty(),
    val longitude: String = values.observationCenter?.longitudeDegrees?.editCoordinate().orEmpty(),
    val retentionEdited: Boolean = false,
    val historyDays: String = values.historyRetention.toDays().toString(),
    val minimumAltitude: String = values.radar.filters.minimumAltitudeMeters?.let { altitudeText(it, values.altitudeUnit) }.orEmpty(),
    val maximumAltitude: String = values.radar.filters.maximumAltitudeMeters?.let { altitudeText(it, values.altitudeUnit) }.orEmpty()
) {
    val manualHome: com.yenot.atm01.core.model.GeoPoint?
        get() = if (homeLat.coordinate() in -90.0..90.0 && homeLon.coordinate() in -180.0..180.0)
            com.yenot.atm01.core.model.GeoPoint(homeLat.coordinate(),homeLon.coordinate()) else null

    val coordinateError: String?
        get() = when {
            latitude.isBlank() && longitude.isBlank() -> null
            latitude.isBlank() || longitude.isBlank() -> "Enter both coordinates or leave both blank."
            latitude.coordinate() !in -90.0..90.0 -> "Latitude must be between −90 and 90."
            longitude.coordinate() !in -180.0..180.0 -> "Longitude must be between −180 and 180."
            else -> null
        }

    val historyError: String?
        get() = if (retention() == null) "Enter 1 to $MAX_HISTORY_DAYS days." else null

    private val filters
        get() = values.radar.filters.copy(
            minimumAltitudeMeters = readAltitude(minimumAltitude, values.radar.filters.minimumAltitudeMeters, values.altitudeUnit),
            maximumAltitudeMeters = readAltitude(maximumAltitude, values.radar.filters.maximumAltitudeMeters, values.altitudeUnit)
        )

    val altitudeError: String?
        get() {
            val parsed = filters
            return when {
                minimumAltitude.isNotBlank() && parsed.minimumAltitudeMeters == null ||
                    maximumAltitude.isNotBlank() && parsed.maximumAltitudeMeters == null -> "Enter a finite altitude."
                !parsed.isValid -> "Minimum must not exceed maximum."
                else -> null
            }
        }

    fun withAltitudeUnit(unit: AltitudeUnit): SettingsDraft {
        if (unit == values.altitudeUnit) return this
        val parsed = filters
        return copy(
            values = values.copy(altitudeUnit = unit),
            minimumAltitude = parsed.minimumAltitudeMeters?.let { altitudeText(it, unit) } ?: minimumAltitude,
            maximumAltitude = parsed.maximumAltitudeMeters?.let { altitudeText(it, unit) } ?: maximumAltitude
        )
    }

    fun validatedSettings(): InstrumentSettings? {
        if ((homeAuto == false && manualHome == null) || coordinateError != null || altitudeError != null) return null
        val duration = retention() ?: return null
        val center = if (latitude.isBlank()) null else ObservationCenter(latitude.coordinate(), longitude.coordinate())
        return values.copy(
            observationCenter = center,
            historyRetention = duration,
            radar = values.radar.copy(filters = filters)
        )
    }

    private fun retention(): Duration? {
        if (historyDays == values.historyRetention.toDays().toString()) return values.historyRetention
        val days = historyDays.trim().toLongOrNull() ?: return null
        if (days !in 1..MAX_HISTORY_DAYS) return null
        return Duration.ofDays(days)
    }
}

internal data class SettingsEditorState(
    val original: InstrumentSettings? = null,
    val draft: SettingsDraft? = null,
    val saving: Boolean = false,
    val saveError: String? = null
)

private val decimalCoordinate = Regex("[+-]?(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)")

private fun String.coordinate(): Double {
    val input = trim()
    if (!decimalCoordinate.matches(input)) return Double.NaN
    return input.replace(',', '.').toDoubleOrNull() ?: Double.NaN
}
