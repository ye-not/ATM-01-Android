package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.radar.RadarVectorMode
import com.yenot.atm01.core.domain.radar.AlertRadius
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
import com.yenot.atm01.core.domain.radar.sampleRadarMotion
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.RadarPreferences
import com.yenot.atm01.core.domain.settings.SettingsRepository
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.replay.ReplayRecording
import com.yenot.atm01.ui.sources.BuiltInRecording
import com.yenot.atm01.ui.sources.InstrumentSources
import com.yenot.atm01.ui.sources.SourceAction
import com.yenot.atm01.ui.sources.SourceControlsState
import com.yenot.atm01.ui.settings.SettingsDraft
import com.yenot.atm01.ui.settings.SettingsEditorState
import com.yenot.atm01.ui.diagnostics.SettingsReadHealth
import java.io.IOException
import com.yenot.atm01.data.live.*
import com.yenot.atm01.core.domain.datasource.AircraftQuery
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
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
    val motionTime: (() -> TrackingPredictionTime)? = null,
    liveEntry: LiveEntry? = null,
    internal val providers: LiveProviders? = null,
    readRecording: (suspend (BuiltInRecording) -> ReplayRecording)? = null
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
    private val sources = readRecording?.let { loader ->
        val queries = state.map {
            val center = it.radar.navigation.center
            AircraftQuery(center.latitudeDegrees, center.longitudeDegrees, it.radar.rangeMeters)
        }.distinctUntilChanged()
        InstrumentSources(viewModelScope, loader, { state.value.radar.navigation.reference }, liveEntry, queries, providers) { frame ->
            radarStateMutex.withLock {
                val current = mutableState.value
                val radar = current.radar.withAirspace(frame.airspace)
                mutableState.value = current.copy(
                    radar = if (frame.clearSelection) {
                        (if (radar.followEnabled) radar.recenter() else radar)
                            .copy(selectedTrackKey = null, lastLostAircraft = null)
                    } else radar,
                    system = current.system.copy(sourceName = frame.sourceName, sourceStatus = frame.airspace.status?.let {
                        if (frame.liveState == null) it else it.copy(state = frame.liveState)
                    }),
                    sourceMotionTime = frame.clock
                )
            }
        }
    }
    internal val sourceControls: StateFlow<SourceControlsState> = sources?.controls
        ?: MutableStateFlow(SourceControlsState())
    internal val sourceControlsAvailable = sources != null
    private var startupRangeResolved = false
    private var zoomChangedBeforeStartupRange = false

    init {
        if (providers != null) viewModelScope.launch {
            providers.load()
            while (true) {
                kotlinx.coroutines.delay(60_000)
                if (providers.state.value.used > 0) providers.refreshLimit()
            }
        }
        if (airspace != null) {
            viewModelScope.launch {
                airspace.collect { updateAirspace(it) }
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

    internal fun controlSource(action: SourceAction) {
        val controller = sources ?: return
        viewModelScope.launch { controller.execute(action) }
    }

    internal suspend fun updateAirspace(snapshot: AirspaceSnapshot) = radarStateMutex.withLock {
        val current = mutableState.value
        mutableState.value = current.copy(
            radar = current.radar.withAirspace(snapshot),
            system = current.system.copy(sourceStatus = snapshot.status)
        )
    }

    internal suspend fun updateFollowCenter() = radarStateMutex.withLock {
        val current = mutableState.value
        if (current.radar.followEnabled) mutableState.value = current.copy(radar = current.radar.centerOnSelection())
    }

    private fun RadarUiState.centerOnSelection(): RadarUiState {
        val target = airspace.targets[selectedTrackKey] ?: return this
        val clock = mutableState.value.sourceMotionTime ?: motionTime
        val point = sampleRadarMotion(target, clock?.invoke())?.displayed ?: return this
        return copy(navigation = navigation.copy(center = point))
    }

    private fun RadarUiState.withAirspace(snapshot: AirspaceSnapshot): RadarUiState {
        val updated = copy(airspace = snapshot)
        if (airspace.status?.sourceId != snapshot.status?.sourceId) {
            return (if (followEnabled) updated.recenter() else updated).copy(
                selectedTrackKey = null, lastLostAircraft = null)
        }
        val oldKey = selectedTrackKey ?: return updated
        val oldTrack = airspace.targets[oldKey]
        val nextKey = oldKey.takeIf { key ->
            snapshot.targets[key]?.let { oldTrack == null || it.trackedSince <= oldTrack.trackedSince } == true
        } ?: snapshot.targets.entries.singleOrNull { (_, track) ->
            oldTrack != null && track.promotedFrom[oldKey] == oldTrack.trackedSince
        }?.key
        val next = snapshot.targets[nextKey]
        if (followEnabled && (next == null || next.state == TrackState.LOST)) {
            return updated.recenter().copy(selectedTrackKey = nextKey,
                lastLostAircraft = next?.aircraftForDisplay() ?: selectedAircraft)
        }
        return updated.copy(selectedTrackKey = nextKey,
            lastLostAircraft = lastLostAircraft.takeIf { next == null || next.state == TrackState.LOST })
    }

    private fun RadarUiState.recenter(): RadarUiState =
        copy(followEnabled = false, navigation = navigation.copy(center = navigation.reference))

    private fun RadarUiState.select(key: TrackKey): RadarUiState {
        val selected = copy(selectedTrackKey = key, lastLostAircraft = null)
        return if (selected.canFollow) selected.copy(followEnabled = true).centerOnSelection()
            else selected.copy(followEnabled = false)
    }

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
            if (reference == it.reference) it else it.copy(reference = reference, center = if (radar.followEnabled) it.center else reference)
        }
        mutableState.value = current.copy(radar = radar.copy(
            rangeMeters = range,
            distanceUnit = settings.distanceUnit,
            navigation = navigation,
            preferences = settings.radar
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

    internal fun applySettings(providerEdit: ProviderEdit? = null) {
        val repository = settingsRepository ?: return
        val current = mutableEditor.value ?: return
        val original = current.original ?: return
        val updated = current.draft?.validatedSettings() ?: return
        if (current.saving || !mutableSettingsAvailable.value) return

        mutableEditor.value = current.copy(saving = true, saveError = null)
        viewModelScope.launch {
            // Stop LIVE and complete credential changes before an unrelated DataStore write can fail.
            if (providerEdit != null) {
                try {
                    val owner = sources ?: throw IOException()
                    owner.configure(providerEdit)
                } catch (_: IOException) {
                    mutableEditor.value = current.copy(saveError = "LIVE blocked. Provider save unconfirmed. Check DATA SOURCES.")
                    return@launch
                }
            }
            val prefix = if (providerEdit == null) "" else "Provider saved. "
            try {
                repository.update { stored ->
                    if (stored != original) throw SettingsChangedException()
                    updated
                }
                mutableEditor.value = null
            } catch (_: IOException) {
                mutableEditor.value = current.copy(saveError = prefix + "Could not save settings. Try again.")
            } catch (_: SettingsChangedException) {
                mutableEditor.value = current.copy(saveError = prefix + "Saved settings changed. Close and reopen settings.")
            }
        }
    }

    private class SettingsChangedException : Exception()

    private inner class RadarCommandHandler : CommandHandler {

        override fun supports(command: ControlCommand): Boolean = command is ControlCommand.Radar

        override suspend fun execute(request: CommandRequest): CommandResult = when (val command = request.command) {
            ControlCommand.Radar.CycleDataTagMode -> updateRadarPreferences {
                val modes = ControlCommand.DataTagMode.entries
                copy(dataTagMode = modes[(dataTagMode.ordinal + 1) % modes.size])
            }

            ControlCommand.Radar.CycleVectorMode -> updateRadarPreferences {
                val modes = RadarVectorMode.entries
                copy(vectorMode = modes[(vectorMode.ordinal + 1) % modes.size])
            }

            ControlCommand.Radar.CycleTrailMode -> updateRadarPreferences {
                val modes = RadarTrailMode.entries
                copy(trailMode = modes[(trailMode.ordinal + 1) % modes.size])
            }

            is ControlCommand.Radar.SetFilters -> {
                if (!command.filters.isValid) CommandResult.Rejected("Invalid altitude range")
                else updateRadarPreferences { copy(filters = command.filters) }
            }

            ControlCommand.Radar.CycleAlertRadius -> updateRadarPreferences {
                val radii = AlertRadius.entries
                copy(alertRadius = radii[(alertRadius.ordinal + 1) % radii.size])
            }

            else -> executeTransientCommand(command)
        }

        private suspend fun executeTransientCommand(command: ControlCommand): CommandResult = radarStateMutex.withLock {
            val current = mutableState.value
            val radar = current.radar
            val updatedRadar = when (command) {
                is ControlCommand.Radar.ChangeZoom -> {
                    radar.copy(rangeMeters = RadarRanges.change(radar.rangeMeters, command.steps, radar.distanceUnit))
                }

                is ControlCommand.Radar.Transform -> {
                    val gesture = command.gesture
                    val range = RadarRanges.change(radar.rangeMeters, gesture.zoomSteps, radar.distanceUnit)
                    if (gesture.zoomSteps != 0 && range == radar.rangeMeters) return@withLock CommandResult.Executed
                    if (radar.followEnabled && gesture.zoomSteps != 0) {
                        return@withLock applyCommandState(current, radar.copy(rangeMeters = range))
                    }
                    val navigation = radar.navigation.transform(gesture, radar.rangeMeters, range)
                        ?: return@withLock CommandResult.Rejected("Invalid radar transform")
                    radar.copy(rangeMeters = range, navigation = navigation, followEnabled = false)
                }

                ControlCommand.Radar.Recenter -> radar.recenter()

                ControlCommand.Radar.ToggleFollow -> when {
                    radar.followEnabled -> radar.copy(followEnabled = false)
                    radar.canFollow -> radar.copy(followEnabled = true).centerOnSelection()
                    else -> return@withLock CommandResult.Rejected("Selected aircraft cannot be followed")
                }

                is ControlCommand.Radar.SelectTrack -> {
                    if (command.key !in radar.airspace.targets)
                        return@withLock CommandResult.Rejected("Aircraft no longer available")
                    radar.select(command.key)
                }

                is ControlCommand.Radar.SelectAircraft -> {
                    val track = radar.airspace.targets.entries.singleOrNull { (key, target) ->
                        val observation = target.latestObservation
                        observation.identity.id == command.aircraftId || key.value == command.aircraftId
                    } ?: return@withLock CommandResult.Rejected("Aircraft identifier is missing or ambiguous")
                    radar.select(track.key)
                }

                ControlCommand.Radar.ClearSelection -> radar.copy(selectedTrackKey = null, followEnabled = false, lastLostAircraft = null)
                else -> return@withLock CommandResult.Unsupported
            }

            applyCommandState(current, updatedRadar)
        }
    }

    // DataStore applies each edit to the latest stored settings without holding the radar-state mutex.
    private suspend fun updateRadarPreferences(
        transform: RadarPreferences.() -> RadarPreferences
    ): CommandResult {
        val repository = settingsRepository
        if (repository == null) return radarStateMutex.withLock {
            val current = mutableState.value
            val radar = current.radar
            applyCommandState(current, radar.copy(preferences = radar.preferences.transform()))
        }
        if (!mutableSettingsAvailable.value) return CommandResult.Rejected("Settings storage is unavailable.")
        return try {
            repository.update { stored -> stored.copy(radar = stored.radar.transform()) }
            CommandResult.Executed
        } catch (_: IOException) {
            CommandResult.Rejected("Could not save radar settings. Try again.")
        }
    }

    private fun applyCommandState(current: MainScreenState, radar: RadarUiState): CommandResult {
        if (!startupRangeResolved && radar.rangeMeters != current.radar.rangeMeters) {
            zoomChangedBeforeStartupRange = true
        }
        mutableState.value = current.copy(radar = radar)
        return CommandResult.Executed
    }
}
