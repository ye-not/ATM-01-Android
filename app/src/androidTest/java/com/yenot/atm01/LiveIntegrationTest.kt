package com.yenot.atm01

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.data.live.SyntheticLive
import com.yenot.atm01.data.live.standbyProviders
import com.yenot.atm01.ui.main.MainScreenViewModel
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LiveIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var model: MainScreenViewModel
    private val radar get() = model.state.value.radar
    private val live get() = model.sourceControls.value.live

    private fun until(condition: () -> Boolean) = compose.waitUntil(20000, condition)
    private fun click(label: String) {
        until { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        val node = compose.onNodeWithText(label)
        if (label.startsWith("START ") || label == "STOP" || label.startsWith("MODE")) node.performScrollTo()
        node.performClick()
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val directory = instrument.targetContext.getExternalFilesDir(null)!!
        val bitmap = instrument.uiAutomation.takeScreenshot()
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun liveThroughRadarFailuresAndModeChanges() {
        compose.runOnIdle { model = ViewModelProvider(compose.activity)[MainScreenViewModel::class.java] }
        try {
            click("DIAG")
            click("START LIVE TEST")
            until { live.working == 3 && live.targets == 10 }
            assertTrue(live.providers.all { it.count == 4 })
            assertTrue(live.providers.last().partial)
            val emergency = radar.airspace.emergencies.values.single()
            val key = emergency.trackKey
            val first = radar.airspace.targets.getValue(key).positionObservation!!
            until { live.providers.all { it.successes >= 2 && !it.busy } }
            capture("healthy")
            click("BACK")
            for (tag in listOf("aircraftSymbols", "aircraftVectors", "aircraftTags", "aircraftTrails")) {
                until { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            }
            until { radar.airspace.history.tracks.getValue(key).size >= 3 }
            val scope = compose.onNodeWithTag("radarViewport")
            val point = radar.airspace.targets.getValue(key).positionObservation!!.position!!
            assertNotEquals(first.position!!.coordinates, point.coordinates)
            scope.performTouchInput {
                val geometry = RadarGeometry(radar.navigation.center, width.toDouble(), height.toDouble(), radar.rangeMeters)
                val screen = geometry.toScreen(point.coordinates)!!
                click(Offset(screen.xPixels.toFloat(), screen.yPixels.toFloat()))
            }
            until { radar.selectedTrackKey == key && !radar.followEnabled }
            compose.onNodeWithContentDescription("Enable FOLLOW").performClick()
            until { radar.selectedTrackKey == key && radar.followEnabled }
            val provider = radar.airspace.targets.getValue(key).positionObservation!!.providerId
            until { radar.airspace.targets.getValue(key).positionObservation!!.providerId != provider }
            assertTrue(radar.followEnabled)
            assertEquals(key, radar.selectedTrackKey)
            assertEquals(emergency.id, radar.airspace.emergencies.getValue(key).id)
            until { radar.navigation.center != radar.navigation.reference }
            capture("radar")
            val range = radar.rangeMeters
            compose.onNodeWithContentDescription("Zoom radar in").performClick()
            val viewport = scope.fetchSemanticsNode().size
            until {
                val radius = RadarGeometry(radar.navigation.center,viewport.width.toDouble(),
                    viewport.height.toDouble(),radar.rangeMeters).viewport.maxCornerDistanceMeters
                val expected = kotlin.math.ceil(radius * 1.05 / 1852.0) * 1852.0
                radar.rangeMeters < range && live.providers.first().requested?.radiusMeters == expected
            }
            compose.onNodeWithContentDescription("Zoom radar out").performClick()
            compose.onNodeWithContentDescription("Recenter radar").performClick()
            until { !radar.followEnabled && radar.navigation.center == radar.navigation.reference }
            click("DIAG")
            until { live.responses.size == 3 }
            val retained = compose.onNodeWithText("RETAINED AIRCRAFT",substring=true)
            retained.performScrollTo().performClick()
            compose.onAllNodesWithText("SELECT + FOLLOW")[0].performScrollTo()
            compose.onNodeWithText("VISIBLE TAGS",substring=true).assertExists()
            capture("retained")
            compose.onAllNodesWithText("SELECT + FOLLOW")[0].performClick()
            until { radar.followEnabled && radar.selectedTrackKey != null }
            compose.onNodeWithContentDescription("Recenter radar").performClick()
            until { !radar.followEnabled && radar.navigation.center == radar.navigation.reference }
            click("DIAG")
            compose.onNodeWithText("LIVE · TEST DATA /",substring=true).performScrollTo()
            SyntheticLive.unavailable = setOf("flyitalyadsb")
            until { live.working == 2 && live.state == DataSourceState.DEGRADED && live.providers.none { it.busy } }
            compose.onNodeWithText("HTTP 503").assertIsDisplayed()
            capture("partial")
            SyntheticLive.unavailable = standbyProviders.map { it.provider.id }.toSet()
            until { model.state.value.system.sourceStatus?.state == DataSourceState.UNAVAILABLE }
            assertEquals(10, radar.airspace.targets.size)
            SyntheticLive.unavailable = emptySet()
            until { live.working == 3 && model.state.value.system.sourceStatus?.state == DataSourceState.ACTIVE }
            assertEquals(emergency.id, radar.airspace.emergencies.getValue(key).id)
            click("START SIMULATOR")
            until { model.sourceControls.value.type == DataSourceType.SIMULATOR && radar.airspace.targets.isNotEmpty() }
            assertTrue(radar.airspace.targets.keys.none { it.sourceId == key.sourceId })
            assertNull(radar.selectedTrackKey)
            click("MODE · SIMULATOR")
            click("REPLAY")
            click("START REPLAY")
            until { model.sourceControls.value.type == DataSourceType.REPLAY && radar.airspace.targets.size == 3 }
            assertTrue(radar.airspace.targets.keys.none { it.sourceId == key.sourceId })
            click("START LIVE TEST")
            until { live.working == 3 && radar.airspace.targets.size == 10 }
            assertTrue(radar.airspace.targets.keys.all { it.sourceId == key.sourceId })
            assertNotEquals(emergency.id, radar.airspace.emergencies.getValue(key).id)
            click("STOP")
            until { live.enabled == 0 && radar.airspace.targets.isEmpty() }
            click("BACK")
            compose.onNodeWithText("STANDBY").assertExists()
        } finally {
            SyntheticLive.unavailable = emptySet()
        }
    }
}
