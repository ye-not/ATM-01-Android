package com.yenot.atm01.ui.settings

import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.ObservationCenter
import java.time.Duration

internal data class SettingsDraft(
    val values: InstrumentSettings,
    val latitude: String = values.observationCenter?.latitudeDegrees?.toString().orEmpty(),
    val longitude: String = values.observationCenter?.longitudeDegrees?.toString().orEmpty(),
    val historyDays: String = values.historyRetention.toDays().toString()
) {
    val coordinateError: String?
        get() = when {
            latitude.isBlank() && longitude.isBlank() -> null
            latitude.isBlank() || longitude.isBlank() -> "Enter both coordinates or leave both blank."
            latitude.coordinate() !in -90.0..90.0 -> "Latitude must be between −90 and 90."
            longitude.coordinate() !in -180.0..180.0 -> "Longitude must be between −180 and 180."
            else -> null
        }

    val historyError: String?
        get() = if (retention() == null) "Enter a positive number of days." else null

    fun validatedSettings(): InstrumentSettings? {
        if (coordinateError != null) return null
        val duration = retention() ?: return null
        val center = if (latitude.isBlank()) null else ObservationCenter(latitude.coordinate(), longitude.coordinate())
        return values.copy(observationCenter = center, historyRetention = duration)
    }

    private fun retention(): Duration? {
        if (historyDays == values.historyRetention.toDays().toString()) return values.historyRetention
        val days = historyDays.trim().toLongOrNull() ?: return null
        if (days !in 1..Long.MAX_VALUE / 86_400) return null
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
