package com.yenot.atm01

import androidx.lifecycle.viewModelScope
import androidx.datastore.preferences.preferencesDataStore
import com.yenot.atm01.data.PlaceBook
import com.yenot.atm01.data.LocationInput
import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.datasource.AircraftDataSource
import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.AircraftSnapshot
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.datasource.DataSourceInfo
import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.geo.AzimuthalEquidistantProjection
import com.yenot.atm01.core.domain.geo.PlanePoint
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.radar.AircraftSymbol
import com.yenot.atm01.core.domain.radar.RadarVectorMode
import com.yenot.atm01.core.domain.radar.RadarTrailMode
import com.yenot.atm01.core.domain.radar.UUEE_REFERENCE
import com.yenot.atm01.core.domain.maps.MapTiles
import com.yenot.atm01.core.domain.maps.TileResponse
import com.yenot.atm01.core.domain.maps.TileSource
import com.yenot.atm01.data.maps.MapTileCache
import java.io.IOException
import com.yenot.atm01.core.domain.replay.ReplayAircraftSource
import com.yenot.atm01.core.domain.replay.ReplayRecording
import com.yenot.atm01.core.domain.simulator.SimulatorConfig
import com.yenot.atm01.core.domain.simulator.SimulatorScenario
import com.yenot.atm01.core.domain.simulator.SyntheticAircraftSource
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.TrackingClock
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import com.yenot.atm01.core.domain.tracking.TrackingTime
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.domain.settings.ObservationCenter
import com.yenot.atm01.core.domain.settings.SettingsRepository
import com.yenot.atm01.core.domain.settings.SettingsSnapshot
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftFlight
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.data.settings.DataStoreSettingsRepository
import com.yenot.atm01.ui.main.MainScreenState
import com.yenot.atm01.ui.main.MainScreenViewModel
import com.yenot.atm01.ui.main.SystemUiState
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch

private val android.content.Context.nightSettings by preferencesDataStore("night_test_settings")

class RadarDefaultsActivity : MainActivity() {
    override val instrumentRepository: SettingsRepository by lazy {
        ScenarioSettings(DataStoreSettingsRepository(applicationContext)) { InstrumentSettings() }
    }
}

/** Explicit ADB entry point in debug builds. No launcher entry or live source. */
class RadarTestActivity : MainActivity() {
    private val scenario by lazy { intent.getStringExtra("scenario") ?: "categories" }
    override val testData = true
    private val demo = TileSource { tile ->
        if (tile.zoom == 8 && tile.y == 79 && tile.x in 154..155)
            TileResponse(assets.open("test-maps/8-${tile.x}-79.mvt").use { it.readBytes() }, Duration.ofDays(30))
        else null
    }

    override val mapTiles: MapTiles? by lazy {
        if (scenario == "vko" || scenario == "night") return@lazy fixtureMaps()
        if (scenario != "map" && scenario != "sim-normal") return@lazy null
        val fault = intent.getStringExtra("mapFault")
        val simulated = TileSource { tile ->
            if (fault == "all" || (fault == "partial" && tile.x == 155)) throw IOException("Test tile unavailable")
            demo.fetch(tile)
        }
        MapTiles("fixture", "mvt2-v1", simulated,
            cache = if (fault == null) demoCache(applicationContext) else null, zooms = 8..8)
    }

    override fun createMainScreenModel(): MainScreenViewModel {
        if (scenario == "night") {
            val app = applicationContext
            return MainScreenViewModel(MainScreenState(), DataStoreSettingsRepository(app.nightSettings),
                book = PlaceBook.at(noBackupFilesDir.resolve("night_test.preferences_pb")),
                locator = object : LocationInput {
                    override fun problem(): String? = null
                    override fun last(): com.yenot.atm01.data.Home? = null
                    override suspend fun single() = com.yenot.atm01.data.Home(GeoPoint(55.636,37.324), com.yenot.atm01.data.HomeKind.CURRENT, System.currentTimeMillis())
                },
                readRecording = { entry -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    app.assets.open(entry.asset).bufferedReader().use(ReplayRecording::read)
                } })
        }
        if (scenario == "replay") {
            val recording = assets.open("synthetic-demo.replay.tsv").bufferedReader(Charsets.UTF_8)
                .use(ReplayRecording::read)
            val source = ReplayAircraftSource(recording)
            return createRadarModel(source, source.clock, moving = true, query = recording.query)
        }
        val simulatorScenario = SimulatorScenario.entries.firstOrNull {
            scenario.equals("sim-${it.name.replace('_', '-')}", ignoreCase = true)
        }
        if (simulatorScenario != null) {
            val source = SyntheticAircraftSource(SimulatorConfig(
                scenario = simulatorScenario,
                seed = intent.getIntExtra("seed", 0),
                denseTargetCount = intent.getIntExtra("targetCount", 100).coerceIn(1, 1000)
            ))
            return createRadarModel(source, source.clock, moving = true)
        }
        val source = SyntheticRadarSource(scenario)
        return createRadarModel(source, source.clock, source.moving)
    }

    private fun createRadarModel(
        source: AircraftDataSource,
        clock: TrackingClock,
        moving: Boolean,
        query: AircraftQuery = AircraftQuery(UUEE_REFERENCE.latitudeDegrees, UUEE_REFERENCE.longitudeDegrees, 160_000.0)
    ): MainScreenViewModel {
        val tracker = AircraftTracker(source.info.id, TrackingPolicy(seconds(10), seconds(20), seconds(if (scenario == "trails-events") 180 else 40), 1000), clock)
        val model = MainScreenViewModel(
            MainScreenState(system = SystemUiState(sourceName = source.info.displayName)),
            scenarioSettings(),
            tracker.snapshots,
            (tracker::motionTime).takeIf { moving },
            book = if (scenario == "vko" || intent.getBooleanExtra("placeBook",false)) com.yenot.atm01.data.PlaceBook.at(
                noBackupFilesDir.resolve("test-places.preferences_pb")) else null,
            locator = if (scenario == "vko") object : com.yenot.atm01.data.LocationInput {
                override fun problem(): String? = null
                override fun last(): com.yenot.atm01.data.Home? = null
                override suspend fun single() = com.yenot.atm01.data.Home(GeoPoint(55.636,37.324), com.yenot.atm01.data.HomeKind.CURRENT, System.currentTimeMillis())
            } else null
        )
        val ticks = flow {
            while (moving) {
                delay(250)
                emit(Unit)
            }
        }
        model.viewModelScope.launch {
            tracker.collect(source, query, ticks)
            if (source.info.type == DataSourceType.REPLAY) tracker.advanceTime()
        }
        return model
    }
    private fun scenarioSettings(): SettingsRepository {
        val stored = DataStoreSettingsRepository(applicationContext)
        val tags = DataTagMode.entries.firstOrNull { it.name == intent.getStringExtra("tagMode") }
        val vectors = RadarVectorMode.entries.firstOrNull { it.name == intent.getStringExtra("vectorMode") }
        val trails = RadarTrailMode.entries.firstOrNull { it.name == intent.getStringExtra("trailMode") }
        val mapScenario = scenario in listOf("map","vko","sim-normal")
        // These fixtures place targets at fractions of the default range.
        val fixedRange = scenario in listOf("tags","dense","categories","states")
        if (tags == null && vectors == null && trails == null && !mapScenario && !fixedRange) return stored
        return ScenarioSettings(stored) {
            val base = if (mapScenario || fixedRange) InstrumentSettings(radar = com.yenot.atm01.core.domain.settings.RadarPreferences()) else this
            val updated = base.copy(radar = base.radar.copy(
                dataTagMode = tags ?: base.radar.dataTagMode,
                vectorMode = vectors ?: base.radar.vectorMode,
                trailMode = trails ?: base.radar.trailMode
            ))
            if (mapScenario) updated.copy(
                mapProfile = if (scenario == "sim-normal") com.yenot.atm01.core.domain.maps.MapProfile.NAV else com.yenot.atm01.core.domain.maps.MapProfile.OFF,
                distanceUnit = DistanceUnit.NM,
                observationCenter = if (scenario == "vko") ObservationCenter(55.591499, 37.261501) else ObservationCenter(UUEE_REFERENCE.latitudeDegrees, UUEE_REFERENCE.longitudeDegrees),
                initialRangeMeters = RadarRanges.closestMeters(
                    intent.getIntExtra("rangeNm", 40).coerceIn(1, 320) * 1852.0, DistanceUnit.NM
                )
            ) else updated
        }
    }
}

/** Intent overrides belong to the fixture and must not overwrite saved instrument settings. */
private class ScenarioSettings(
    stored: SettingsRepository,
    overrideSettings: InstrumentSettings.() -> InstrumentSettings
) : SettingsRepository {
    private val session = MutableStateFlow<SettingsSnapshot?>(null)
    private val mutex = Mutex()
    override val snapshots = combine(stored.snapshots, session) { saved, local ->
        local ?: saved.copy(settings = saved.settings.overrideSettings())
    }

    override suspend fun update(transform: (InstrumentSettings) -> InstrumentSettings) {
        mutex.withLock {
            session.value = SettingsSnapshot(transform(snapshots.first { it.available }.settings), available = true)
        }
    }

    override suspend fun resetToDefaults() = update { InstrumentSettings() }

}

private var fixtureCache: MapTileCache? = null

@Synchronized
private fun demoCache(context: android.content.Context): MapTileCache =
    fixtureCache ?: MapTileCache(context.noBackupFilesDir.resolve("fixture-map.db")).also { fixtureCache = it }

private const val TEST_SOURCE = "synthetic-radar-test"
private val start = Instant.parse("2026-01-01T00:00:00Z")
private fun seconds(time: Long) = Duration.ofSeconds(time)

// Independent aircraft positions matching the four synthetic fixes of 8/154/79.
// OFF and failed tile reads must never require map data to generate traffic.
private val mapScenarioPositions = listOf(
    GeoPoint(55.981866142793486, 37.377891540527344),
    GeoPoint(55.943432315934444, 37.489471435546875),
    GeoPoint(56.022180593466864, 37.59590148925781),
    GeoPoint(55.91650592188955, 37.901458740234375)
)

internal class SyntheticRadarSource(private val scenario: String) : AircraftDataSource {
    override val info = DataSourceInfo(TEST_SOURCE, "TEST DATA", DataSourceType.SIMULATOR, false)
    override val status = MutableStateFlow(DataSourceStatus(TEST_SOURCE))
    private var elapsed = 0L
    val moving = scenario == "motion" || scenario.startsWith("motion-")
    private val anchor = System.nanoTime()
    val clock = TrackingClock {
        val duration = if (moving) Duration.ofNanos(System.nanoTime() - anchor) else seconds(elapsed)
        TrackingTime(start.plus(duration), duration)
    }
    private val projection = AzimuthalEquidistantProjection(UUEE_REFERENCE)

    override fun observeAircraft(query: AircraftQuery) = flow {
        if (scenario == "map") {
            val fixes = mapScenarioPositions
            for (time in 0L..30L step 15L) {
                elapsed = time
                val records = fixes.mapIndexed { index, fix ->
                    val aircraft = aircraft(index, AircraftSymbol.AIRPLANE, 0.0, 0.0, time)
                    val point = if (time == 30L) fix else
                        SphericalGeodesy.direct(fix, 250.0 + index * 10, (30L - time) * 85.0).destination
                    aircraft.copy(position = aircraft.position?.copy(
                        latitude = point.latitudeDegrees, longitude = point.longitudeDegrees
                    ))
                }
                emit(DataSourceEvent.Snapshot(snapshot(query, records)))
            }
            return@flow
        }
        if (scenario == "trails" || scenario.startsWith("trails-")) {
            val count = scenario.removePrefix("trails-").removeSuffix("-stress").toIntOrNull()
            val interval = if (scenario.endsWith("-stress")) 1L else 5L
            val tracks = if (count != null) grid(count) else listOf(
                aircraft(0, AircraftSymbol.AIRPLANE, 0.32, 0.32, 0),
                aircraft(1, AircraftSymbol.GLIDER, 0.42, -0.3, 0),
                aircraft(2, AircraftSymbol.HELICOPTER, -0.6, 0.0, 0)
            )
            for (time in 0L..900L step interval) {
                elapsed = time
                val remaining = (900 - time) / 30.0
                val records = tracks.mapIndexedNotNull { index, aircraft ->
                    if (scenario == "trails-events" &&
                        ((index == 0 && time in 700L..770L) || (index == 1 && time > 870) || (index == 2 && time > 885)))
                        return@mapIndexedNotNull null
                    val base = checkNotNull(aircraft.position)
                    val bearing = if (count != null) (index * 47.0) % 360 else if (index == 1) 225.0 else 255.0
                    val distance = when {
                        count != null -> remaining * 950.0
                        index == 2 -> 0.0
                        index == 1 && time < 450 -> remaining * 1800.0
                        else -> remaining * 2300.0
                    }
                    val fix = if (count == null && index == 0 && time < 450) {
                        val turn = SphericalGeodesy.direct(base.coordinates, bearing, 15 * 2300.0).destination
                        SphericalGeodesy.direct(turn, 315.0, (450 - time) / 30.0 * 2300.0).destination
                    } else SphericalGeodesy.direct(base.coordinates, bearing, distance).destination
                    aircraft.at(elapsed).copy(position = base.copy(latitude = fix.latitudeDegrees,
                        longitude = fix.longitudeDegrees, updatedAt = start.plusSeconds(elapsed)))
                }
                emit(DataSourceEvent.Snapshot(snapshot(query, records)))
            }
            return@flow
        }
        if (moving) {
            val count = scenario.removePrefix("motion-").toIntOrNull()
            var movingRecords = if (count != null) grid(count) else listOf(
                aircraft(0, AircraftSymbol.AIRPLANE, -0.18, 0.10, 0),
                aircraft(1, AircraftSymbol.GLIDER, 0.0, 0.08, 0),
                aircraft(2, AircraftSymbol.HELICOPTER, 0.12, -0.11, 0),
                aircraft(3, AircraftSymbol.AIRPLANE, 1.58, 0.30, 0),
                aircraft(4, AircraftSymbol.AIRPLANE, -0.15, -0.09, 0)
            )
            val first = clock.now().utc
            fun flight(index: Int, record: Aircraft): Aircraft = record.copy(
                position = record.position?.copy(updatedAt = first), receivedAt = first,
                motion = record.motion.copy(
                    groundSpeedMetersPerSecond = when {
                        count != null -> 100.0 + index % 90
                        index == 1 -> 0.0
                        index == 2 -> null
                        else -> 270.0
                    },
                    trackDegrees = if (count != null) (index * 47.0) % 360 else if (index == 4) null else 90.0,
                    headingDegrees = if (count != null) ((index * 47.0) + 35.0) % 360 else 0.0
                )
            )
            movingRecords = movingRecords.mapIndexed(::flight)
            emit(DataSourceEvent.Snapshot(AircraftSnapshot(TEST_SOURCE, query, movingRecords, first)))
            val updates = if (count == null) 4 else 12
            for (step in 1..updates) {
                delay(4_000)
                val now = clock.now().utc
                movingRecords = movingRecords.mapIndexed { index, record ->
                    val old = checkNotNull(record.position)
                    val course = record.motion.trackDegrees
                    val speed = record.motion.groundSpeedMetersPerSecond
                    val dt = Duration.between(checkNotNull(old.updatedAt), now).toNanos() / 1e9
                    val point = if (course != null && speed != null && speed > 0) {
                        SphericalGeodesy.direct(old.coordinates, course, dt * speed).destination
                    } else old.coordinates
                    record.copy(position = old.copy(latitude = point.latitudeDegrees, longitude = point.longitudeDegrees,
                        updatedAt = now), motion = record.motion.copy(
                            trackDegrees = if (step == 2 && index == 0) 135.0 else course
                        ), receivedAt = now)
                }
                emit(DataSourceEvent.Snapshot(AircraftSnapshot(TEST_SOURCE, query, movingRecords, now)))
            }
            awaitCancellation() // Shared tracker ticks continue after observations stop.
        }
        val records = when (scenario) {
            "states" -> (0..5).map { index ->
                aircraft(index, AircraftSymbol.AIRPLANE, (index % 3 - 1) * 0.62,
                    if (index < 3) 0.32 else -0.32, 0).copy(squawk = emergencyCode(index - 3))
            }
            "emergencies" -> listOf(
                aircraft(0, AircraftSymbol.AIRPLANE, -0.60, 0.40, 0).copy(squawk = emergencyCode(0)),
                aircraft(1, AircraftSymbol.HELICOPTER, 2.50, 0.0, 0).copy(squawk = emergencyCode(1)),
                aircraft(2, AircraftSymbol.AIRPLANE, 6.25, 0.0, 0).copy(squawk = emergencyCode(2))
            )
            "tags" -> (0..5).map { index ->
                aircraft(index, AircraftSymbol.entries[index], (index % 3 - 1) * 0.7,
                    if (index < 3) 0.4 else -0.4, 0)
            }
            "dense" -> (0..35).map { index ->
                aircraft(index, AircraftSymbol.entries[index % AircraftSymbol.entries.size],
                    (index % 6 - 2.5) * 0.10, (index / 6 - 2.5) * 0.10, 0)
            }
            "edges" -> listOf(-1.60 to 0.0, 1.60 to 0.0, 0.0 to 0.96, 0.0 to -0.96)
                .mapIndexed { index, (east, north) -> aircraft(index, AircraftSymbol.AIRPLANE, east, north, 0) }
            "0" -> emptyList()
            "50", "100", "250", "500", "1000" -> grid(scenario.toInt())
            else -> categories()
        }
        emit(DataSourceEvent.Snapshot(snapshot(query, records)))
        if (scenario == "states") {
            elapsed = 12
            emit(DataSourceEvent.Snapshot(snapshot(query, listOf(records[1].at(elapsed), records[4].at(elapsed)))))
            elapsed = 24
            emit(DataSourceEvent.Snapshot(snapshot(query, listOf(records[0].at(elapsed), records[3].at(elapsed)))))
        }
    }

    private fun emergencyCode(index: Int): String? = listOf("7500", "7600", "7700").getOrNull(index)

    private fun categories(): List<Aircraft> = listOf(AircraftSymbol.AIRPLANE, AircraftSymbol.HELICOPTER, AircraftSymbol.GLIDER, AircraftSymbol.GROUND_VEHICLE, AircraftSymbol.UAV, AircraftSymbol.UNKNOWN).mapIndexed { index, symbol ->
        aircraft(index, symbol, (index % 3 - 1) * 0.62, if (index < 3) 0.43 else -0.31, 0, index % 3)
    } + listOf(
        aircraft(6, AircraftSymbol.AIRPLANE, 1.24, 0.20, 0),
        aircraft(7, AircraftSymbol.GLIDER, 1.8, 0.0, 0),
        aircraft(8, AircraftSymbol.UNKNOWN, 0.0, 0.0, 0).copy(position = null)
    )

    private fun grid(count: Int): List<Aircraft> {
        val columns = ceil(sqrt(count * 1.5)).toInt()
        val rows = (count + columns - 1) / columns
        return (0 until count).map { index ->
            val east = -1.25 + 2.5 * (index % columns) / (columns - 1)
            val north = -0.84 + 1.68 * (index / columns) / (rows - 1)
            aircraft(index, AircraftSymbol.entries[index % AircraftSymbol.entries.size], east, north, 0, index % 3)
        }
    }

    private fun snapshot(query: AircraftQuery, records: List<Aircraft>) =
        AircraftSnapshot(TEST_SOURCE, query, records, start.plusSeconds(elapsed))

    private fun aircraft(
        index: Int, symbol: AircraftSymbol, east: Double, north: Double, time: Long, mode: Int = 0
    ): Aircraft {
        val range = RadarRanges.DEFAULT_METERS
        val point = requireNotNull(projection.unproject(PlanePoint(east * range, north * range)))
        val bearing = (index * 47.0) % 360
        return Aircraft(
            AircraftIdentity("test-$index", icao24 = (0xA00000 + index).toString(16).takeIf { index % 6 == 2 && scenario != "states" },
                registration = "N${1000 + index}".takeIf { index % 6 == 1 },
                category = symbol.name.takeUnless { symbol == AircraftSymbol.UNKNOWN }),
            position = AircraftPosition(point.latitudeDegrees, point.longitudeDegrees,
                barometricAltitudeMeters = (800.0 + index * 6).takeIf { index % 6 in listOf(0, 1, 4) },
                geometricAltitudeMeters = (1000.0 + index * 6).takeIf { index % 6 == 2 },
                updatedAt = start.plusSeconds(time)),
            motion = AircraftMotion(
                groundSpeedMetersPerSecond = (85.0 + index % 80).takeIf { index % 6 != 3 },
                verticalRateMetersPerSecond = listOf(3.2, -2.4, 0.0, null)[index % 4],
                headingDegrees = bearing.takeIf { mode == 0 },
                trackDegrees = ((bearing + 90.0) % 360).takeIf { mode != 2 },
                onGround = symbol == AircraftSymbol.GROUND_VEHICLE
            ),
            flight = AircraftFlight(callsign = "ATM${1000 + index}".takeIf { index % 6 !in 1..3 }),
            sourceId = TEST_SOURCE,
            receivedAt = start.plusSeconds(time)
        )
    }

    private fun Aircraft.at(time: Long): Aircraft {
        val instant = start.plusSeconds(time)
        return copy(position = position?.copy(updatedAt = instant), receivedAt = instant)
    }
}
