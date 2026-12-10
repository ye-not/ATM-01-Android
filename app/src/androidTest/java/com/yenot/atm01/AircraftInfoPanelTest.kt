package com.yenot.atm01

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yenot.atm01.core.designsystem.theme.AtmTheme
import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.AircraftSnapshot
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.control.CommandRequest
import com.yenot.atm01.core.domain.control.ControlCommand
import com.yenot.atm01.core.domain.control.InputOrigin
import com.yenot.atm01.core.domain.radar.RadarGesture
import com.yenot.atm01.core.domain.radar.ScreenPoint
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.TrackingClock
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import com.yenot.atm01.core.domain.tracking.TrackingTime
import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackKeyKind
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackedAircraft
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftFlight
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.ui.main.AircraftInfoPanel
import com.yenot.atm01.ui.main.MainScreen
import com.yenot.atm01.ui.main.MainScreenState
import com.yenot.atm01.ui.main.MainScreenViewModel
import com.yenot.atm01.ui.main.RadarUiState
import com.yenot.atm01.ui.main.SystemUiState
import java.time.Instant
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AircraftInfoPanelTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val activeSource = SystemUiState(sourceStatus = DataSourceStatus("test", DataSourceState.ACTIVE))

    @Test
    fun trackerSnapshotsReachTheRadarAndSurviveCenterAndRangeChanges() = runBlocking {
        val now = Instant.parse("2026-01-01T00:00:00Z")
        val tracker = AircraftTracker(
            "test",
            TrackingPolicy(Duration.ofSeconds(10), Duration.ofSeconds(20), Duration.ofSeconds(30), 10),
            TrackingClock { TrackingTime(now, Duration.ZERO) }
        )
        val model = withContext(Dispatchers.Main) {
            MainScreenViewModel(MainScreenState(), airspace = tracker.snapshots)
        }
        try {
            composeRule.setContent {
                val state by model.state.collectAsState()
                MainScreen(state, Modifier.fillMaxSize())
            }
            assertField("TRACKED", "---")
            val query = AircraftQuery(55.0, 37.0, 100_000.0)
            tracker.accept(DataSourceEvent.Snapshot(AircraftSnapshot("test", query, emptyList(), now)))
            composeRule.waitUntil(5_000) { model.state.value.radar.airspace.reportedCount == 0 }
            assertField("TRACKED", "0")

            val target = Aircraft(
                AircraftIdentity("test-navigation"), AircraftPosition(55.0, 37.0, updatedAt = now),
                sourceId = "test", receivedAt = now
            )
            tracker.accept(DataSourceEvent.Snapshot(AircraftSnapshot("test", query, listOf(target), now)))
            val published = tracker.snapshots.value
            composeRule.waitUntil(5_000) { model.state.value.radar.airspace === published }
            val before = model.state.value.radar
            val gesture = RadarGesture(800.0, 400.0, ScreenPoint(400.0, 200.0), ScreenPoint(480.0, 220.0), 1)
            model.dispatch(CommandRequest(ControlCommand.Radar.Transform(gesture), InputOrigin.TOUCHSCREEN, now))
            val after = model.state.value.radar
            assertNotEquals(before.navigation.center, after.navigation.center)
            assertNotEquals(before.rangeMeters, after.rangeMeters)
            assertSame(published, after.airspace)
            assertField("TRACKED", "1")
        } finally {
            withContext(Dispatchers.Main) { model.viewModelScope.cancel() }
        }
    }

    @Test
    fun standbyShowsAnUnknownCountAndUnknownSelection() {
        showScreen(MainScreenState())

        composeRule.onNodeWithText("STANDBY").assertIsDisplayed()
        assertField("TRACKED", "---")
        assertField("CALLSIGN", "---")
    }

    @Test
    fun activeSourceWithNoAircraftShowsZero() {
        showScreen(MainScreenState(radar = RadarUiState(airspace = AirspaceSnapshot(reportedCount = 0)), system = activeSource))

        composeRule.onNodeWithText("STANDBY").assertDoesNotExist()
        assertField("TRACKED", "0")
    }

    @Test
    fun showsSelectedAircraftAndPreservesUnknownAndZeroValues() {
        val selected = Aircraft(
            identity = AircraftIdentity(id = "test", icao24 = "a1b2c3", registration = "N123AB", aircraftType = "B738"),
            position = AircraftPosition(0.0, 0.0, barometricAltitudeMeters = -30.48),
            motion = AircraftMotion(groundSpeedMetersPerSecond = 0.0, headingDegrees = 90.0, verticalRateMetersPerSecond = -2.54),
            flight = AircraftFlight("TEST123", "KSEA", "KSFO"),
            squawk = "0042",
            sourceId = "test",
            receivedAt = Instant.EPOCH
        )
        val key = TrackKey(selected.sourceId, TrackKeyKind.ICAO24, "a1b2c3")
        val track = TrackedAircraft(selected, selected, null, Instant.EPOCH, TrackState.STALE)
        showScreen(
            MainScreenState(
                radar = RadarUiState(
                    airspace = AirspaceSnapshot(reportedCount = 1, targets = mapOf(key to track)),
                    selectedTrackKey = key
                ),
                system = activeSource
            )
        )

        assertField("TRACKED", "1")
        assertField("CALLSIGN", "TEST123")
        assertField("REGISTRATION", "N123AB")
        assertField("TYPE", "B738")
        assertField("ICAO24", "A1B2C3")
        assertField("BARO ALTITUDE", "-100 FT")
        assertField("GROUND SPEED", "0 KT")
        assertField("TRACK", "---")
        assertField("VERTICAL SPEED", "-500 FPM")
        assertField("SQUAWK", "0042")
        assertField("DEPARTURE", "KSEA")
        assertField("DESTINATION", "KSFO")
        assertField("POSITION AGE", "---")
    }

    @Test
    fun positionAgeTicksWhileStartedStopsInBackgroundAndRefreshesOnResume() {
        val selected = mutableStateOf<Aircraft?>(positionedAircraft("FIRST", Instant.ofEpochSecond(90)))
        showPanel(selected)
        assertField("POSITION AGE", "10 s")

        testTime.set(Instant.ofEpochSecond(105))
        composeRule.waitUntil(timeoutMillis = 3_000) {
            composeRule.onAllNodes(hasText("POSITION AGE") and hasText("15 s"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        val readsAtStop = clockReads.get()
        testTime.set(Instant.ofEpochSecond(150))
        SystemClock.sleep(1_200)
        assertEquals(readsAtStop, clockReads.get())

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertField("POSITION AGE", "60 s")
    }

    @Test
    fun positionAgeResetsForNewAircraftOrPositionAndStopsWithoutTimestamp() {
        val selected = mutableStateOf<Aircraft?>(null)
        showPanel(selected)
        assertField("POSITION AGE", "---")
        assertClockIdle()
        assertEquals(0, clockReads.get())

        composeRule.runOnIdle { selected.value = positionedAircraft("FIRST", Instant.ofEpochSecond(90)) }
        assertField("POSITION AGE", "10 s")

        composeRule.runOnIdle { selected.value = positionedAircraft("SECOND", Instant.ofEpochSecond(70)) }
        assertField("CALLSIGN", "SECOND")
        assertField("POSITION AGE", "30 s")

        composeRule.runOnIdle { selected.value = positionedAircraft("SECOND", Instant.ofEpochSecond(97)) }
        assertField("POSITION AGE", "3 s")

        composeRule.runOnIdle { selected.value = positionedAircraft("SECOND", null) }
        assertField("POSITION AGE", "---")
        assertClockIdle()

        composeRule.runOnIdle { selected.value = positionedAircraft("SECOND", Instant.ofEpochSecond(97)) }
        assertField("POSITION AGE", "3 s")
        composeRule.runOnIdle { selected.value = null }
        assertField("CALLSIGN", "---")
        assertField("POSITION AGE", "---")
        assertClockIdle()
    }

    private val testTime = AtomicReference(Instant.ofEpochSecond(100))
    private val clockReads = AtomicInteger()
    private val currentTime: () -> Instant = {
        clockReads.incrementAndGet()
        testTime.get()
    }

    private fun showPanel(selected: State<Aircraft?>) {
        composeRule.setContent {
            AtmTheme { AircraftInfoPanel(2, selected.value, Modifier.fillMaxSize(), currentTime) }
        }
    }

    private fun positionedAircraft(callsign: String, updatedAt: Instant?) = Aircraft(
        identity = AircraftIdentity(id = callsign),
        flight = AircraftFlight(callsign = callsign),
        position = AircraftPosition(0.0, 0.0, updatedAt = updatedAt),
        sourceId = "test",
        receivedAt = Instant.EPOCH
    )

    private fun assertClockIdle() {
        val reads = clockReads.get()
        SystemClock.sleep(1_200)
        assertEquals(reads, clockReads.get())
    }

    private fun showScreen(state: MainScreenState) {
        composeRule.setContent { AtmTheme { MainScreen(state, Modifier.fillMaxSize()) } }
    }

    private fun assertField(label: String, value: String) {
        composeRule.onNode(hasText(label) and hasText(value)).performScrollTo().assertIsDisplayed()
    }
}
