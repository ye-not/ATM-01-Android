package com.yenot.atm01.ui.sources

import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.LivePolling
import com.yenot.atm01.core.domain.datasource.LiveDiagnostics
import com.yenot.atm01.core.domain.datasource.ProviderStats
import com.yenot.atm01.data.live.standbyProviders
import kotlinx.coroutines.flow.Flow
import com.yenot.atm01.data.live.*
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.replay.ReplayRecording
import com.yenot.atm01.core.domain.replay.ReplaySession
import com.yenot.atm01.core.domain.replay.ReplayState
import com.yenot.atm01.core.domain.simulator.SimulatorConfig
import com.yenot.atm01.core.domain.simulator.SimulatorScenario
import com.yenot.atm01.core.domain.simulator.SyntheticAircraftSource
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import com.yenot.atm01.core.domain.tracking.TrackingPredictionTime
import com.yenot.atm01.core.model.GeoPoint
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class BuiltInRecording(val asset: String, val label: String) {
    SYNTHETIC_DEMO("synthetic-demo.replay.tsv", "Synthetic demo · 3 aircraft")
}

internal sealed interface SourceAction {
    data object LaunchLive : SourceAction
    data object Auxiliary : SourceAction
    class StartLive(val session: LivePolling, val queries: Flow<AircraftQuery>, val synthetic: Boolean = false) : SourceAction
    data class StartSimulator(val scenario: SimulatorScenario, val count: Int) : SourceAction
    data class StartReplay(val recording: BuiltInRecording) : SourceAction
    data class Speed(val multiplier: Double) : SourceAction
    data class Seek(val offsetMillis: Long) : SourceAction
    data object Stop : SourceAction
    data object Pause : SourceAction
    data object Resume : SourceAction
    data object Reset : SourceAction
}

private val standby = LiveDiagnostics(standbyProviders.map {
    ProviderStats(it.provider.name, it.policy.enabled, it.policy.intervalMs)
}, 0)

internal data class SourceControlsState(
    val live: LiveDiagnostics = standby,
    val provider: ProviderSetting? = null,
    val startup: String = "",
    val liveButton: String? = null,
    val syntheticLive: Boolean = false,
    val type: DataSourceType? = null,
    val playback: ReplayState = ReplayState.STOPPED,
    val speed: Double = 1.0,
    val scenario: SimulatorScenario = SimulatorScenario.NORMAL,
    val targetCount: Int = 6,
    val positionMillis: Long = 0,
    val durationMillis: Long? = null,
    val error: String? = null
)

internal data class InstrumentFrame(
    val airspace: AirspaceSnapshot = AirspaceSnapshot.NO_SOURCE,
    val sourceName: String? = null,
    val clock: (() -> TrackingPredictionTime)? = null,
    val clearSelection: Boolean = false,
    val liveState: com.yenot.atm01.core.domain.datasource.DataSourceState? = null
)

/** Owns the sole instrument subscription. The provided scope is tied to the instrument ViewModel. */
internal class InstrumentSources(
    private val scope: CoroutineScope,
    private val readRecording: suspend (BuiltInRecording) -> ReplayRecording,
    private val reference: () -> GeoPoint,
    private val entry: LiveEntry? = null,
    private val queries: Flow<AircraftQuery>? = null,
    private val providers: LiveProviders? = null,
    private val events: com.yenot.atm01.data.EventDesk? = null,
    private val showFrame: suspend (InstrumentFrame) -> Unit
) {
    private val policy = TrackingPolicy(Duration.ofSeconds(10), Duration.ofSeconds(20), Duration.ofSeconds(40), 1000)
    private val commands = Mutex()
    private val state = MutableStateFlow(SourceControlsState(liveButton = entry?.label))
    val controls = state.asStateFlow()

    private var liveCollection: Job? = null
    private var simulator: Simulator? = null
    private var replay: ReplaySession? = null
    private var observer: Job? = null

    suspend fun configure(edit: ProviderEdit) = commands.withLock {
        if (state.value.type == DataSourceType.LIVE && !state.value.syntheticLive) stop()
        (providers ?: throw IOException()).apply(edit)
    }

    suspend fun execute(command: SourceAction) = commands.withLock {
        val action = if (command == SourceAction.LaunchLive) {
            val session = providers?.session() ?: return@withLock
            SourceAction.StartLive(session, checkNotNull(queries))
        } else if (command == SourceAction.Auxiliary) {
            val launch = entry ?: return@withLock
            val session = launch.create()
            if (session == null) {
                state.value = state.value.copy(error = "LIVE configuration unavailable.")
                return@withLock
            }
            SourceAction.StartLive(session, checkNotNull(queries), launch.synthetic)
        } else command
        when (action) {
            SourceAction.LaunchLive, SourceAction.Auxiliary -> Unit
            is SourceAction.StartLive -> {
                stop()
                val session = action.session
                val tracker = AircraftTracker(session.live.info.id, policy.copy(liveIntervals = session.intervals))
                events?.bind(tracker, DataSourceType.LIVE)
                val clock = tracker::motionTime
                val label = if (action.synthetic) "LIVE · TEST DATA" else "LIVE"
                showFrame(InstrumentFrame(tracker.snapshots.value, label, clock, clearSelection = true))
                liveCollection = scope.launch { session.collect(tracker, action.queries, ticks()) }
                state.value = state.value.copy(type = DataSourceType.LIVE, syntheticLive = action.synthetic, live = session.diagnostics(tracker))
                observer = scope.launch {
                    var previous: AirspaceSnapshot? = null
                    while (isActive) {
                        val frame = tracker.snapshots.value
                        val stats = session.diagnostics(tracker)
                        if (previous !== frame || stats.state != state.value.live.state) {
                            showFrame(InstrumentFrame(frame, label, clock, liveState = stats.state))
                            previous = frame
                        }
                        state.value = state.value.copy(live = stats)
                        delay(200)
                    }
                }
            }
            is SourceAction.StartSimulator -> {
                stop()
                state.value = state.value.copy(scenario = action.scenario, targetCount = action.count)
                val config = SimulatorConfig(
                    scenario = action.scenario, scenarioTargetCount = action.count, initialSpeed = state.value.speed
                )
                val center = reference()
                val query = AircraftQuery(center.latitudeDegrees, center.longitudeDegrees, 160_000.0)
                startSimulator(SyntheticAircraftSource(config), query)
            }
            is SourceAction.StartReplay -> {
                val recording = try {
                    readRecording(action.recording)
                } catch (_: IOException) {
                    state.value = state.value.copy(error = "Could not read the built-in recording.")
                    return@withLock
                } catch (_: IllegalArgumentException) {
                    state.value = state.value.copy(error = "The built-in recording is invalid.")
                    return@withLock
                }
                stop()
                val session = ReplaySession(recording, policy, scope)
                session.bindEvents = { tracker, restored -> events?.bind(tracker, DataSourceType.REPLAY, restored) }
                session.setSpeed(state.value.speed)
                replay = session
                state.value = state.value.copy(type = DataSourceType.REPLAY, durationMillis = recording.durationMillis)
                session.start()
                observeReplay(session)
            }
            is SourceAction.Speed -> {
                simulator?.source?.setSpeed(action.multiplier)
                replay?.setSpeed(action.multiplier)
                state.value = state.value.copy(speed = action.multiplier)
            }
            is SourceAction.Seek -> replay?.let { session ->
                observeAgain(session) { session.seekTo(action.offsetMillis) }
            }
            SourceAction.Stop -> stop()
            SourceAction.Pause -> {
                simulator?.let {
                    it.source.pause()
                    state.value = state.value.copy(
                        playback = ReplayState.PAUSED, positionMillis = it.source.clock.now().elapsed.toMillis()
                    )
                }
                replay?.let {
                    it.pause()
                    refreshReplay(it)
                }
            }
            SourceAction.Resume -> {
                simulator?.let {
                    it.source.resume()
                    state.value = state.value.copy(playback = ReplayState.PLAYING)
                }
                replay?.let {
                    it.start()
                    refreshReplay(it)
                }
            }
            SourceAction.Reset -> {
                val active = simulator
                if (active != null) {
                    stop()
                    active.source.reset()
                    startSimulator(active.source, active.query, restored = true)
                } else replay?.let { session ->
                    observeAgain(session) { session.restart() }
                }
            }
        }
        Unit
    }

    private suspend fun startSimulator(source: SyntheticAircraftSource, query: AircraftQuery, restored: Boolean = false) {
        val tracker = AircraftTracker(source.info.id, policy, source.clock)
        events?.bind(tracker, DataSourceType.SIMULATOR, restored)
        val clock = tracker::motionTime
        showFrame(InstrumentFrame(tracker.snapshots.value, SIMULATOR_LABEL, clock, clearSelection = true))
        val collection = scope.launch { tracker.collect(source, query, ticks()) }
        simulator = Simulator(source, query, collection)
        state.value = state.value.copy(
            type = DataSourceType.SIMULATOR, playback = ReplayState.PLAYING
        )
        observe(SIMULATOR_LABEL, clock, { tracker.snapshots.value }) {
            state.value = state.value.copy(positionMillis = source.clock.now().elapsed.toMillis())
        }
    }

    private suspend fun observeReplay(session: ReplaySession) {
        val clock = session::motionTime
        showFrame(InstrumentFrame(session.snapshots.value, REPLAY_LABEL, clock, clearSelection = true))
        refreshReplay(session)
        observe(REPLAY_LABEL, clock, { session.snapshots.value }) { refreshReplay(session) }
    }

    private fun observe(
        name: String,
        clock: () -> TrackingPredictionTime,
        snapshot: () -> AirspaceSnapshot,
        refreshControls: () -> Unit
    ) {
        observer = scope.launch {
            var previous: AirspaceSnapshot? = null
            while (isActive) {
                val latest = snapshot()
                if (latest !== previous) {
                    showFrame(InstrumentFrame(latest, name, clock))
                    previous = latest
                }
                refreshControls()
                delay(200)
            }
        }
    }

    private suspend fun observeAgain(session: ReplaySession, operation: suspend () -> Unit) {
        observer?.cancelAndJoin()
        operation()
        observeReplay(session)
    }

    private fun refreshReplay(session: ReplaySession) {
        state.value = state.value.copy(playback = session.state.value, positionMillis = session.positionMillis)
    }

    private suspend fun stop() {
        observer?.cancelAndJoin()
        observer = null
        liveCollection?.cancelAndJoin()
        liveCollection = null
        simulator?.collection?.cancelAndJoin()
        simulator = null
        replay?.stop()
        replay = null
        events?.stop()
        showFrame(InstrumentFrame(clearSelection = true))
        state.value = state.value.copy(
            live = standby, syntheticLive = false, type = null, playback = ReplayState.STOPPED, positionMillis = 0, durationMillis = null, error = null
        )
    }

    private fun ticks() = flow {
        while (true) {
            delay(250)
            emit(Unit)
        }
    }

    private data class Simulator(val source: SyntheticAircraftSource, val query: AircraftQuery, val collection: Job)

    private companion object {
        const val SIMULATOR_LABEL = "SIMULATOR · SYNTHETIC"
        const val REPLAY_LABEL = "REPLAY · SYNTHETIC RECORDING"
    }
}
