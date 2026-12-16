package com.yenot.atm01.core.domain.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

data class SettingsSnapshot(
    val settings: InstrumentSettings,
    val available: Boolean,
    val retentionValid: Boolean = available
) {
    val confirmedRetention get() = settings.historyRetention.takeIf { available && retentionValid }
}

interface SettingsRepository {
    val snapshots: Flow<SettingsSnapshot>
    val settings: Flow<InstrumentSettings>
        get() = snapshots.map { it.settings }.distinctUntilChanged()

    /** Applies a change to the latest stored configuration in one transaction. */
    suspend fun update(transform: (InstrumentSettings) -> InstrumentSettings)

    /** Only an explicit retention edit may replace an invalid stored policy with the UI fallback. */
    suspend fun updateWithRetention(transform: (InstrumentSettings) -> InstrumentSettings) = update(transform)

    suspend fun resetToDefaults()
}
