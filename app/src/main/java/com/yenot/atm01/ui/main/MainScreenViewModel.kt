package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.radar.RadarVectorMode
import com.yenot.atm01.core.domain.radar.RadarTrailMode
import com.yenot.atm01.core.domain.tracking.TrackingPredictionTime
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yenot.atm01.core.domain.control.CommandDispatcher
import com.yenot.atm01.core.domain.control.CommandHandler
import com.yenot.atm01.core.domain.control.CommandRequest
import com.yenot.atm01.core.domain.control.CommandResult
import com.yenot.atm01.core.domain.control.ControlCommand
import com.yenot.atm01.core.domain.control.DefaultCommandDispatcher
import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.radar.UUEE_REFERENCE
import com.yenot.atm01.core.domain.radar.transform
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.SettingsRepository
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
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
    private val settingsRepository: SettingsRepository? = null,
    airspace: StateFlow<AirspaceSnapshot>? = null,
    val motionTime: (() -> TrackingPredictionTime)? = null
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
        if (airspace != null) {
            viewModelScope.launch {
                airspace.collect { snapshot ->
                    radarStateMutex.withLock {
                        val current = mutableState.value
                        val selection = current.radar.selectedTrackKey?.takeIf { it in snapshot.targets }
                        mutableState.value = current.copy(
                            radar = current.radar.copy(airspace = snapshot, selectedTrackKey = selection),
                            system = current.system.copy(sourceStatus = snapshot.status)
                        )
                    }
                }
            }
        }
        if (settingsRepository != null) {
            viewModelScope.launch {
                settingsRepository.snapshots.collect { snapshot ->
                    val saved = snapshot.settings
                    if (snapshot.available) applyRadarSettings(saved)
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

    private suspend fun applyRadarSettings(settings: InstrumentSettings) = radarStateMutex.withLock {
        val current = mutableState.value
        val radar = current.radar
        val range = if (!startupRangeResolved && !zoomChangedBeforeStartupRange) {
            settings.initialRangeMeters
        } else {
            RadarRanges.closestMeters(radar.rangeMeters, settings.distanceUnit)
        }
        startupRangeResolved = true
        val reference = settings.observationCenter?.coordinates ?: UUEE_REFERENCE
        val navigation = radar.navigation.let {
            if (reference == it.reference) it else it.copy(reference = reference, center = reference)
        }
        mutableState.value = current.copy(radar = radar.copy(
            rangeMeters = range,
            distanceUnit = settings.distanceUnit,
            navigation = navigation
        ))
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
                    radar.copy(rangeMeters = RadarRanges.change(radar.rangeMeters, command.steps, radar.distanceUnit))
                }

                is ControlCommand.Radar.Transform -> {
                    val gesture = command.gesture
                    val range = RadarRanges.change(radar.rangeMeters, gesture.zoomSteps, radar.distanceUnit)
                    if (gesture.zoomSteps != 0 && range == radar.rangeMeters) return@withLock CommandResult.Executed
                    val navigation = radar.navigation.transform(gesture, radar.rangeMeters, range)
                        ?: return@withLock CommandResult.Rejected("Invalid radar transform")
                    radar.copy(rangeMeters = range, navigation = navigation)
                }

                ControlCommand.Radar.CycleDataTagMode -> {
                    val modes = ControlCommand.DataTagMode.entries
                    radar.copy(dataTagMode = modes[(radar.dataTagMode.ordinal + 1) % modes.size])
                }

                ControlCommand.Radar.CycleVectorMode -> {
                    val modes = RadarVectorMode.entries
                    radar.copy(vectorMode = modes[(radar.vectorMode.ordinal + 1) % modes.size])
                }

                ControlCommand.Radar.CycleTrailMode -> {
                    val modes = RadarTrailMode.entries
                    radar.copy(trailMode = modes[(radar.trailMode.ordinal + 1) % modes.size])
                }

                ControlCommand.Radar.Recenter -> radar.copy(navigation = radar.navigation.copy(center = radar.navigation.reference))

                is ControlCommand.Radar.SelectAircraft -> {
                    val track = radar.airspace.targets.entries.singleOrNull { (key, target) ->
                        val observation = target.latestObservation
                        observation.identity.id == command.aircraftId || key.value == command.aircraftId
                    } ?: return@withLock CommandResult.Rejected("Aircraft identifier is missing or ambiguous")
                    radar.copy(selectedTrackKey = track.key)
                }

                ControlCommand.Radar.ClearSelection -> radar.copy(selectedTrackKey = null)
                else -> return@withLock CommandResult.Unsupported
            }

            if (!startupRangeResolved && updatedRadar.rangeMeters != radar.rangeMeters) {
                zoomChangedBeforeStartupRange = true
            }
            mutableState.value = current.copy(radar = updatedRadar)
            CommandResult.Executed
        }
    }
}
