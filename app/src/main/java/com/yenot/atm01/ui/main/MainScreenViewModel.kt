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
import com.yenot.atm01.data.*
import com.yenot.atm01.core.domain.control.ControlCommand.Radar.Place
import com.yenot.atm01.core.domain.control.ControlCommand.Radar.ClearFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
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
import kotlinx.coroutines.flow.filter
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
    private val book: PlaceBook? = null,
    private val locator: LocationInput? = null,
    eventContext: android.content.Context? = null,
    readRecording: (suspend (BuiltInRecording) -> ReplayRecording)? = null
) : ViewModel() {

    constructor() : this(MainScreenState())

    private val mutableState = MutableStateFlow(initialState)
    val state: StateFlow<MainScreenState> = mutableState.asStateFlow()

    private val confirmedCacheSize = kotlinx.coroutines.CompletableDeferred<Int>()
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
    internal val confirmedRetention = MutableStateFlow(settings.value?.historyRetention)
    internal val events = eventContext?.let { com.yenot.atm01.data.EventDesk(it,viewModelScope,confirmedRetention) { state.value.radar } }
    private val cornerFactor = MutableStateFlow(if (eventContext == null) 1.0 else 0.0)
    internal fun viewport(size: androidx.compose.ui.unit.IntSize) {
        if (size.width > 0 && size.height > 0) {
            cornerFactor.value = com.yenot.atm01.core.domain.radar.RadarViewport(
                size.width.toDouble(),size.height.toDouble(),1.0).maxCornerDistanceMeters
        }
    }

    private val sources = readRecording?.let { loader ->
        val queries = kotlinx.coroutines.flow.combine(state,cornerFactor.filter { it > 0.0 }) { frame, factor ->
            val radar = frame.radar
            val center = radar.navigation.center
            AircraftQuery(center.latitudeDegrees, center.longitudeDegrees,
                radar.rangeMeters * factor * if (radar.followEnabled) 1.05 else 1.0) to radar.followEnabled
        }.filter { approach?.isActive != true }.distinctUntilChanged { old, next ->
            val x = old.first
            val y = next.first
            // Keep a moving FOLLOW center inside the requested margin without cancelling every frame.
            old == next || (old.second && next.second && x.radiusMeters == y.radiusMeters &&
                com.yenot.atm01.core.domain.geo.SphericalGeodesy.inverse(
                    com.yenot.atm01.core.model.GeoPoint(x.latitude,x.longitude),
                    com.yenot.atm01.core.model.GeoPoint(y.latitude,y.longitude)).distanceMeters <= x.radiusMeters / 21)
        }.map { it.first }
        InstrumentSources(viewModelScope, loader, { state.value.radar.navigation.reference }, liveEntry, queries, providers, events) { frame ->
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

    private val bookMutex = Mutex()
    private var locationJob: Job? = null
    private var stopped = false
    private var expiryJob: Job? = null

    private fun scheduleExpiry(home: Home?) {
        expiryJob?.cancel()
        if (home?.kind != HomeKind.CURRENT || locator == null) return
        expiryJob = viewModelScope.launch {
            kotlinx.coroutines.delay(locator.now().remaining(home))
            bookMutex.withLock {
                val radar = state.value.radar
                val places = radar.places ?: return@withLock
                if (places.home == home) {
                    expiryJob = null
                    publishPlaces(places.copy(home = home.copy(kind = HomeKind.LAST)), radar.homeStatus)
                }
            }
        }
    }

    internal fun stopLocation() {
        stopped = true
        locationJob?.cancel()
        if (state.value.radar.homeStatus == "LOCATING…") viewModelScope.launch {
            bookMutex.withLock {
                if (state.value.radar.homeStatus == "LOCATING…") publishPlaces(state.value.radar.places,"CANCELLED")
            }
        }
    }

    internal fun foreground() {
        stopped = false
        considerStartup()
        // Coroutine delays can be suspended during deep sleep.
        scheduleExpiry(state.value.radar.places?.home)
    }

    private suspend fun publishPlaces(value: SavedPlaces?, message: String) = radarStateMutex.withLock {
        val current = mutableState.value
        val radar = current.radar
        mutableState.value = current.copy(radar = radar.copy(places = value, homeStatus = message,
            navigation = radar.navigation.copy(home = value?.home?.point)))
        if (radar.places?.home != value?.home) scheduleExpiry(value?.home)
    }

    private fun locateOnce() {
        if (stopped) return
        val source = locator ?: return
        locationJob?.cancel()
        locationJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { source.locate() }
            bookMutex.withLock {
                val current = state.value.radar.places ?: return@withLock
                if (!current.auto || stopped) return@withLock
                val chosen = source.now().choose(current.home, result.home)
                if (chosen === current.home) {
                    publishPlaces(current, if (result.home == null) result.status else "PREVIOUS HOME RETAINED")
                    return@withLock
                }
                val next = current.copy(home = chosen)
                try {
                    withContext(Dispatchers.IO) { book?.save(next) }
                    publishPlaces(next,result.status)
                } catch (_: IOException) { publishPlaces(current,"HOME NOT SAVED") }
            }
        }
    }

    private suspend fun editPlaces(command: Place): CommandResult = bookMutex.withLock {
        val store = book ?: return@withLock CommandResult.Unsupported
        val old = state.value.radar.places ?: return@withLock CommandResult.Rejected("Places unavailable")
        if (command == Place.Locate && locator == null) return@withLock CommandResult.Rejected("Location unavailable")
        if ((command is Place.Add && command.name.isBlank()) || (command is Place.Rename && command.name.isBlank()))
            return@withLock CommandResult.Rejected("Name required")
        val next = if (command == Place.Locate) old.copy(auto=true) else old.change(command)
        try {
            withContext(Dispatchers.IO) { store.save(next) }
            if (command is Place.ManualHome) locationJob?.cancel()
            publishPlaces(next,when(command) {
                Place.Locate -> "LOCATING…"
                is Place.ManualHome -> "MANUAL"
                else -> state.value.radar.homeStatus
            })
            if (command == Place.Locate) locateOnce()
            CommandResult.Executed
        } catch (_: IOException) { CommandResult.Rejected("Could not save places") }
    }

    internal val startup = MutableStateFlow("WAIT SETTINGS")
    private var online = false
    private var initialized = false
    private var userMoved = false
    private var finished = false
    private var rangeWrite: Job? = null

    internal fun networkAvailable(value: Boolean) {
        online = value
        considerStartup()
    }

    private fun considerStartup() {
        if (finished || !initialized || !mutableSettingsAvailable.value || providers == null || sources == null) return
        val reason = providers.state.value.reason
        if (reason == "LOADING") return
        if (reason == "LOCAL LIMIT REACHED" && settings.value?.autoLive == true) {
            startup.value = "WAIT LOCAL LIMIT"
            return
        }
        startup.value = when {
            settings.value?.autoLive != true -> "OFF"
            reason != null -> reason
            !online || stopped -> "WAIT NETWORK"
            else -> "START REQUESTED"
        }
        if (startup.value == "WAIT NETWORK") return
        finished = true
        if (startup.value == "START REQUESTED") viewModelScope.launch { sources.execute(SourceAction.LaunchLive) }
    }

    init {
        val homeJob = if (book != null) viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { book.load() }
                publishPlaces(saved, "")
                if (saved.auto && !stopped) {
                    locateOnce()
                    locationJob?.join()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { publishPlaces(null,"PLACES UNAVAILABLE") }
        } else null
        if (providers != null) viewModelScope.launch {
            providers.load()
            considerStartup()
            while (true) {
                kotlinx.coroutines.delay(60_000)
                providers.refreshLimit()
                considerStartup()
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
                    confirmedRetention.value = snapshot.confirmedRetention
                    if (!snapshot.available && !finished) startup.value = "WAIT SETTINGS"
                    if (snapshot.available) {
                        confirmedCacheSize.complete(saved.cacheMiB)
                        if (!initialized) homeJob?.join()
                        applyRadarSettings(saved)
                        initialized = true
                    }
                    mutableSettings.value = saved
                    mutableSettingsAvailable.value = snapshot.available
                    considerStartup()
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

    internal fun confirmRetry(name: String, seconds: Int) {
        if (sources?.controls?.value?.type == null) viewModelScope.launch { providers?.confirmRetry(name, seconds) }
    }

    internal fun controlSource(action: SourceAction) {
        val controller = sources ?: return
        finished = true
        startup.value = "MANUAL"
        viewModelScope.launch { controller.execute(action) }
    }

    internal suspend fun updateAirspace(snapshot: AirspaceSnapshot) = radarStateMutex.withLock {
        val current = mutableState.value
        mutableState.value = current.copy(
            radar = current.radar.withAirspace(snapshot),
            system = current.system.copy(sourceStatus = snapshot.status)
        )
    }

    @Volatile private var approach: Job? = null

    private fun RadarUiState.beginFollow(): RadarUiState {
        if (!canFollow) return copy(followEnabled = false)
        val start = navigation.center
        val geodesy = com.yenot.atm01.core.domain.geo.SphericalGeodesy
        approach?.cancel()
        approach = viewModelScope.launch(Dispatchers.Default) {
            val began = System.nanoTime()
            do {
                kotlinx.coroutines.delay(16)
                val t = ((System.nanoTime() - began) / 420_000_000.0).coerceIn(0.0,1.0)
                radarStateMutex.withLock {
                    val current = mutableState.value
                    val radar = current.radar
                    if (!radar.followEnabled || radar.selectedTrackKey != selectedTrackKey) return@launch
                    val end = radar.centerOnSelection().navigation.center
                    val arc = geodesy.inverse(start,end)
                    val point = if (t >= 1.0 || arc.initialAzimuthDegrees == null) end else
                        geodesy.direct(start,requireNotNull(arc.initialAzimuthDegrees),arc.distanceMeters*t*t*(3-2*t)).destination
                    if (t >= 1.0) approach = null
                    mutableState.value = current.copy(radar = radar.copy(navigation = radar.navigation.copy(center = point)))
                }
            } while (t < 1)
        }
        return copy(followEnabled = true)
    }

    internal suspend fun updateFollowCenter() = radarStateMutex.withLock {
        val current = mutableState.value
        if (current.radar.followEnabled && approach?.isActive != true) mutableState.value = current.copy(radar = current.radar.centerOnSelection())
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
        return selected.copy(followEnabled = followEnabled && key == selectedTrackKey)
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
        val reference = when {
            !initialized && !userMoved -> radar.places?.let { places ->
                places.home?.takeIf { (it.kind == HomeKind.MANUAL) != places.auto }?.point
            } ?: UUEE_REFERENCE
            initialized && mutableSettings.value?.observationCenter != settings.observationCenter ->
                settings.observationCenter?.coordinates ?: radar.places?.home?.point ?: UUEE_REFERENCE
            else -> radar.navigation.reference
        }
        val navigation = radar.navigation.let {
            if (reference == it.reference) it else it.copy(reference = reference, center = if (radar.followEnabled) it.center else reference)
        }
        mutableState.value = current.copy(radar = radar.copy(
            rangeMeters = range,
            distanceUnit = settings.distanceUnit,
            navigation = navigation,
            needsReference = false,
            mapProfile = settings.mapProfile,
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

    internal var clearTiles: (() -> Unit)? = null
    internal var resizeTiles: ((Int) -> Unit)? = null
    private val cacheMutex = Mutex()
    private var resizePending = false

    private var startupResizeDone = false

    internal suspend fun applyStartupCacheSize() {
        applyCacheSize(confirmedCacheSize.await(), startup = true)
    }

    private suspend fun applyCacheSize(mib: Int, startup: Boolean = false) = cacheMutex.withLock {
        // APPLY supersedes startup even if its own resize still needs a retry.
        if (startup && startupResizeDone) return@withLock
        if (!startup) startupResizeDone = true
        resizePending = true
        withContext(Dispatchers.IO) { (resizeTiles ?: throw IOException())(mib) }
        resizePending = false
        startupResizeDone = true
    }

    internal fun applySettings(providerEdit: ProviderEdit? = null) {
        val repository = settingsRepository ?: return
        val current = mutableEditor.value ?: return
        val original = current.original ?: return
        val draft = current.draft ?: return
        val updated = draft.validatedSettings() ?: return
        if (current.saving || !mutableSettingsAvailable.value) return
        if (!updated.autoLive || providerEdit != null) {
            finished = true
            startup.value = "SETTINGS CHANGED"
        }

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
                val save = if (draft.retentionEdited || draft.resetRange) repository::updateWithRetention else repository::update
                save { stored ->
                    if (stored.distanceUnit != original.distanceUnit || stored.copy(initialRangeMeters = original.initialRangeMeters) != original) throw SettingsChangedException()
                    if (draft.resetRange) updated else updated.copy(initialRangeMeters = RadarRanges.closestMeters(state.value.radar.rangeMeters, updated.distanceUnit))
                }
                if (draft.resetRange) radarStateMutex.withLock {
                    val snapshot = mutableState.value
                    mutableState.value = snapshot.copy(radar = snapshot.radar.copy(rangeMeters = updated.initialRangeMeters))
                }
                var pending = draft
                fun partial(reason: String) {
                    mutableEditor.value = current.copy(original = updated, draft = pending,
                        saveError = prefix + "General settings saved. $reason Retry or cancel.")
                }
                if (resizePending || updated.cacheMiB != original.cacheMiB) {
                    try { applyCacheSize(updated.cacheMiB) }
                    catch (_: IOException) {
                        partial("Cache size unconfirmed. Clear and HOME skipped.")
                        return@launch
                    }
                }
                if (draft.clearCache) {
                    try { withContext(Dispatchers.IO) { (clearTiles ?: throw IOException())() } }
                    catch (_: IOException) {
                        partial("Cache clear unconfirmed. HOME skipped.")
                        return@launch
                    }
                    pending = draft.copy(clearCache = false)
                }
                if (draft.rulesDraft != null) {
                    if (events?.save(draft.rulesDraft) != true) {
                        partial("Event preferences not saved. HOME skipped.")
                        return@launch
                    }
                    pending = pending.copy(rulesDraft = null)
                }
                val homeCommand = when (draft.homeAuto) {
                    true -> Place.Locate
                    false -> Place.ManualHome(requireNotNull(draft.manualHome))
                    null -> null
                }
                if (homeCommand != null && editPlaces(homeCommand) != CommandResult.Executed) {
                    partial("HOME not saved.")
                    return@launch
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
            is ControlCommand.Radar.Events -> {
                events?.panel?.value = command.panel
                CommandResult.Executed
            }
            is ControlCommand.Radar.EventPreferences -> {
                if (events?.save(command.value) == true) CommandResult.Executed
                else CommandResult.Rejected("Event settings unavailable")
            }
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

            is ClearFilter -> updateRadarPreferences {
                copy(filters = when (command) {
                    ClearFilter.AIRBORNE -> filters.copy(showAirborne = true)
                    ClearFilter.GROUND -> filters.copy(showGround = true)
                    ClearFilter.MINIMUM -> filters.copy(minimumAltitudeMeters = null)
                    ClearFilter.MAXIMUM -> filters.copy(maximumAltitudeMeters = null)
                })
            }

            is ControlCommand.Radar.SetFilters -> {
                if (!command.filters.isValid) CommandResult.Rejected("Invalid altitude range")
                else updateRadarPreferences { copy(filters = command.filters) }
            }

            ControlCommand.Radar.CycleAlertRadius -> updateRadarPreferences {
                val radii = AlertRadius.entries
                copy(alertRadius = radii[(alertRadius.ordinal + 1) % radii.size])
            }

            ControlCommand.Radar.CycleMap -> {
                val store = settingsRepository
                if (store == null) executeTransientCommand(command)
                else if (!mutableSettingsAvailable.value) CommandResult.Rejected("Settings unavailable")
                else try {
                    store.update { it.copy(mapProfile = it.mapProfile.next()) }
                    CommandResult.Executed
                } catch (_: IOException) { CommandResult.Rejected("Map profile not saved") }
            }
            is Place.Add, is Place.Delete, is Place.Move, is Place.Rename,
            is Place.ManualHome, Place.Locate -> editPlaces(command as Place)
            is ControlCommand.Radar.Place.Reference -> saveReference(command.point)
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

                is ControlCommand.Radar.Place.Open -> radar.copy(openSite = command.id)
                is ControlCommand.Radar.Place.Center -> radar.copy(openSite = null, followEnabled = false,
                    navigation = radar.navigation.copy(center = command.point))
                ControlCommand.Radar.CycleMap -> radar.copy(mapProfile = radar.mapProfile.next())
                ControlCommand.Radar.Recenter -> radar.recenter()

                ControlCommand.Radar.ToggleFollow -> when {
                    radar.followEnabled -> radar.copy(followEnabled = false)
                    radar.canFollow -> radar.beginFollow()
                    else -> return@withLock CommandResult.Rejected("Selected aircraft cannot be followed")
                }

                is ControlCommand.Radar.SelectEventTrack -> {
                    val desk = events ?: return@withLock CommandResult.Unsupported
                    if (desk.current.value?.session != command.session || command.key !in radar.airspace.targets)
                        return@withLock CommandResult.Rejected("Aircraft no longer available")
                    val result = applyCommandState(current, radar.select(command.key).copy(openSite = null).beginFollow())
                    if (result == CommandResult.Executed) desk.panel.value = null
                    return@withLock result
                }

                is ControlCommand.Radar.SelectTrack -> {
                    if (command.key !in radar.airspace.targets)
                        return@withLock CommandResult.Rejected("Aircraft no longer available")
                    radar.select(command.key).copy(openSite = null)
                }

                is ControlCommand.Radar.SelectAircraft -> {
                    val track = radar.airspace.targets.entries.singleOrNull { (key, target) ->
                        val observation = target.latestObservation
                        observation.identity.id == command.aircraftId || key.value == command.aircraftId
                    } ?: return@withLock CommandResult.Rejected("Aircraft identifier is missing or ambiguous")
                    radar.select(track.key).copy(openSite = null)
                }

                ControlCommand.Radar.ClearSelection -> radar.copy(selectedTrackKey = null, followEnabled = false, lastLostAircraft = null)
                else -> return@withLock CommandResult.Unsupported
            }

            applyCommandState(current, updatedRadar)
        }
    }

    private suspend fun saveReference(point: com.yenot.atm01.core.model.GeoPoint): CommandResult {
        val store = settingsRepository ?: return CommandResult.Unsupported
        if (!mutableSettingsAvailable.value) return CommandResult.Rejected("Settings unavailable")
        return try {
            store.update { it.copy(observationCenter = com.yenot.atm01.core.domain.settings.ObservationCenter(
                point.latitudeDegrees, point.longitudeDegrees)) }
            radarStateMutex.withLock {
                val current = mutableState.value
                val radar = current.radar
                applyCommandState(current, radar.copy(openSite = null, navigation = radar.navigation.copy(
                    reference = point, center = if (radar.followEnabled) radar.navigation.center else point)))
            }
        } catch (_: IOException) {
            CommandResult.Rejected("Could not save reference")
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
        if (radar.navigation.center != current.radar.navigation.center || radar.followEnabled || radar.rangeMeters != current.radar.rangeMeters) userMoved = true
        if (radar.rangeMeters != current.radar.rangeMeters && settingsRepository != null && mutableSettingsAvailable.value) {
            rangeWrite?.cancel()
            rangeWrite = viewModelScope.launch {
                kotlinx.coroutines.delay(180)
                try {
                    settingsRepository.update { it.copy(initialRangeMeters = RadarRanges.closestMeters(
                        state.value.radar.rangeMeters, it.distanceUnit)) }
                } catch (_: IOException) { startup.value = "RANGE SAVE FAILED" }
            }
        }
        if (!startupRangeResolved && radar.rangeMeters != current.radar.rangeMeters) {
            zoomChangedBeforeStartupRange = true
        }
        if (!radar.followEnabled) approach?.cancel()
        mutableState.value = current.copy(radar = radar)
        return CommandResult.Executed
    }
}
