package com.yenot.atm01

import androidx.lifecycle.viewModelScope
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
import com.yenot.atm01.core.domain.radar.AircraftSymbol
import com.yenot.atm01.core.domain.radar.UUEE_REFERENCE
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackKeyKind
import com.yenot.atm01.core.domain.tracking.TrackingClock
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import com.yenot.atm01.core.domain.tracking.TrackingTime
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftFlight
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.data.settings.DataStoreSettingsRepository
import com.yenot.atm01.ui.main.MainScreenState
import com.yenot.atm01.ui.main.MainScreenViewModel
import com.yenot.atm01.ui.main.SystemUiState
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** Explicit ADB entry point in debug builds. No launcher entry or live source. */
class RadarTestActivity : MainActivity() {
    private val scenario by lazy { intent.getStringExtra("scenario") ?: "categories" }
    override val testData = true
    override val confirmedEmergencies: Set<TrackKey>
        get() = if (scenario == "states") emergencyKeys else emptySet()

    override fun createMainScreenModel(): MainScreenViewModel {
        val source = SyntheticRadarSource(scenario)
        val tracker = AircraftTracker(TEST_SOURCE, TrackingPolicy(seconds(10), seconds(20), seconds(40), 1000), source.clock)
        val model = MainScreenViewModel(
            MainScreenState(system = SystemUiState(sourceName = "TEST DATA")),
            DataStoreSettingsRepository(applicationContext),
            tracker.snapshots
        )
        val query = AircraftQuery(UUEE_REFERENCE.latitudeDegrees, UUEE_REFERENCE.longitudeDegrees, 160_000.0)
        model.viewModelScope.launch { tracker.collect(source, query) }
        return model
    }
}

private const val TEST_SOURCE = "synthetic-radar-test"
private val start = Instant.parse("2026-01-01T00:00:00Z")
private fun seconds(time: Long) = Duration.ofSeconds(time)
private val emergencyKeys = (3..5).map { TrackKey(TEST_SOURCE, TrackKeyKind.SOURCE_LOCAL, "test-$it") }.toSet()

internal class SyntheticRadarSource(private val scenario: String) : AircraftDataSource {
    override val info = DataSourceInfo(TEST_SOURCE, "TEST DATA", DataSourceType.SIMULATOR, false)
    override val status = MutableStateFlow(DataSourceStatus(TEST_SOURCE))
    private var elapsed = 0L
    val clock = TrackingClock { TrackingTime(start.plusSeconds(elapsed), seconds(elapsed)) }
    private val projection = AzimuthalEquidistantProjection(UUEE_REFERENCE)

    override fun observeAircraft(query: AircraftQuery) = flow {
        val records = when (scenario) {
            "states" -> (0..5).map { index ->
                aircraft(index, AircraftSymbol.AIRPLANE, (index % 3 - 1) * 0.62,
                    if (index < 3) 0.32 else -0.32, 0)
            }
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

    private fun categories(): List<Aircraft> = AircraftSymbol.entries.mapIndexed { index, symbol ->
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
