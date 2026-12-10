package com.yenot.atm01.ui.diagnostics

internal enum class SettingsReadHealth {
    LOADING,
    READY,
    RETRYING_WITH_DEFAULTS,
    RETRYING_WITH_LAST_KNOWN,
    RECOVERED;

    fun afterRead(available: Boolean): SettingsReadHealth = if (available) {
        when (this) {
            LOADING, READY -> READY
            else -> RECOVERED
        }
    } else {
        when (this) {
            LOADING, RETRYING_WITH_DEFAULTS -> RETRYING_WITH_DEFAULTS
            else -> RETRYING_WITH_LAST_KNOWN
        }
    }
}
