package com.yenot.atm01.core.domain.settings

import kotlinx.coroutines.flow.Flow

interface SettingsRepository {
    val settings: Flow<InstrumentSettings>

    /** Applies a change to the latest stored configuration in one transaction. */
    suspend fun update(transform: (InstrumentSettings) -> InstrumentSettings)

    suspend fun resetToDefaults()
}
