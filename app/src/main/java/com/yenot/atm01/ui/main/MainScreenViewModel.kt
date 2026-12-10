package com.yenot.atm01.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yenot.atm01.core.domain.control.CommandDispatcher
import com.yenot.atm01.core.domain.control.CommandHandler
import com.yenot.atm01.core.domain.control.CommandRequest
import com.yenot.atm01.core.domain.control.CommandResult
import com.yenot.atm01.core.domain.control.ControlCommand
import com.yenot.atm01.core.domain.control.DefaultCommandDispatcher
import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.SettingsRepository
import com.yenot.atm01.ui.settings.SettingsDraft
import com.yenot.atm01.ui.settings.SettingsEditorState
import com.yenot.atm01.ui.diagnostics.SettingsReadHealth
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MainScreenViewModel internal constructor(
    initialState: MainScreenState,
    private val settingsRepository: SettingsRepository? = null
) : ViewModel() {

    constructor() : this(MainScreenState())

    private val mutableState = MutableStateFlow(initialState)
    val state: StateFlow<MainScreenState> = mutableState.asStateFlow()

    private val mutableSettings = MutableStateFlow(if (settingsRepository == null) InstrumentSettings() else null)
    val settings: StateFlow<InstrumentSettings?> = mutableSettings.asStateFlow()

    private val mutableSettingsAvailable = MutableStateFlow(false)
    val settingsAvailable = mutableSettingsAvailable.asStateFlow()
    private val mutableSettingsHealth = MutableStateFlow(SettingsReadHealth.LOADING)
    internal val settingsHealth = mutableSettingsHealth.asStateFlow()
    private val mutableEditor = MutableStateFlow<SettingsEditorState?>(null)
    internal val editor = mutableEditor.asStateFlow()

    private val dispatcher: CommandDispatcher = DefaultCommandDispatcher(listOf(RadarCommandHandler()))
    private val radarStateMutex = Mutex()
    private var startupRangeResolved = false
    private var zoomChangedBeforeStartupRange = false

    init {
        require(initialState.radar.rangeMeters in RadarRanges)
        if (settingsRepository != null) {
            viewModelScope.launch {
                settingsRepository.snapshots.collect { snapshot ->
                    val saved = snapshot.settings
                    if (snapshot.available) resolveStartupRange(saved.initialRangeMeters)
                    mutableSettings.value = saved
                    mutableSettingsAvailable.value = snapshot.available
                    mutableSettingsHealth.value = mutableSettingsHealth.value.afterRead(snapshot.available)
                    val openEditor = mutableEditor.value
                    if (snapshot.available && openEditor != null && openEditor.draft == null) {
                        mutableEditor.value = SettingsEditorState(saved, SettingsDraft(saved))
                    }
                }
            }
        }
    }

    suspend fun dispatch(request: CommandRequest): CommandResult = dispatcher.dispatch(request)

    private suspend fun resolveStartupRange(rangeMeters: Double) = radarStateMutex.withLock {
        if (startupRangeResolved) return@withLock
        startupRangeResolved = true
        if (!zoomChangedBeforeStartupRange) {
            val current = mutableState.value
            mutableState.value = current.copy(radar = current.radar.copy(rangeMeters = rangeMeters))
        }
    }

    internal fun openSettings() {
        if (settingsRepository == null || mutableEditor.value != null) return
        val saved = mutableSettings.value.takeIf { mutableSettingsAvailable.value }
        mutableEditor.value = SettingsEditorState(saved, saved?.let { SettingsDraft(it) })
    }

    internal fun closeSettings() {
        if (mutableEditor.value?.saving != true) mutableEditor.value = null
    }

    internal fun editSettings(transform: (SettingsDraft) -> SettingsDraft) {
        val current = mutableEditor.value ?: return
        val draft = current.draft ?: return
        if (!current.saving) mutableEditor.value = current.copy(draft = transform(draft), saveError = null)
    }

    internal fun applySettings() {
        val repository = settingsRepository ?: return
        val current = mutableEditor.value ?: return
        val original = current.original ?: return
        val updated = current.draft?.validatedSettings() ?: return
        if (current.saving || !mutableSettingsAvailable.value) return

        mutableEditor.value = current.copy(saving = true, saveError = null)
        viewModelScope.launch {
            try {
                repository.update { stored ->
                    if (stored != original) throw SettingsChangedException()
                    updated
                }
                mutableEditor.value = null
            } catch (_: IOException) {
                mutableEditor.value = current.copy(saveError = "Could not save settings. Try again.")
            } catch (_: SettingsChangedException) {
                mutableEditor.value = current.copy(saveError = "Saved settings changed. Close and reopen settings.")
            }
        }
    }

    private class SettingsChangedException : Exception()

    private inner class RadarCommandHandler : CommandHandler {

        override fun supports(command: ControlCommand): Boolean = command is ControlCommand.Radar

        override suspend fun execute(request: CommandRequest): CommandResult = radarStateMutex.withLock {
            val current = mutableState.value
            val radar = current.radar
            val updatedRadar = when (val command = request.command) {
                is ControlCommand.Radar.ChangeZoom -> {
                    val range = RadarRanges.change(radar.rangeMeters, command.steps)
                    if (!startupRangeResolved && range != radar.rangeMeters) {
                        zoomChangedBeforeStartupRange = true
                    }
                    radar.copy(rangeMeters = range)
                }

                is ControlCommand.Radar.SelectAircraft -> {
                    if (radar.aircraft.none { it.identity.id == command.aircraftId }) {
                        return@withLock CommandResult.Rejected("Aircraft is not in the current radar state")
                    }
                    radar.copy(selectedAircraftId = command.aircraftId)
                }

                ControlCommand.Radar.ClearSelection -> radar.copy(selectedAircraftId = null)
                else -> return@withLock CommandResult.Unsupported
            }

            mutableState.value = current.copy(radar = updatedRadar)
            CommandResult.Executed
        }
    }
}
