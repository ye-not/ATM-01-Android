package com.yenot.atm01

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.settings.AltitudeUnit
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.ObservationCenter
import com.yenot.atm01.core.domain.settings.SpeedUnit
import com.yenot.atm01.core.domain.settings.VerticalSpeedUnit
import com.yenot.atm01.data.settings.DataStoreSettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
    @get:Rule val composeRule = createEmptyComposeRule()

    @Test
    fun validatesAndSavesCoordinatesAndDiscardsDraftsOnCancelAndBack() = withSettings { repository ->
        ActivityScenario.launch(MainActivity::class.java).use {
            open()
            field("Latitude").performTextReplacement("-33.45")
            composeRule.onNodeWithText("Enter both coordinates or leave both blank.").assertExists()
            composeRule.onNodeWithText("APPLY").assertIsNotEnabled()
            field("Longitude").performTextReplacement("70.5")
            composeRule.onNodeWithText("APPLY").performClick()
            waitForText("SETTINGS")
            assertEquals(ObservationCenter(-33.45, 70.5), runBlocking { repository.settings.first() }.observationCenter)
            composeRule.onNodeWithText("REFERENCE -33.45000, 70.50000").assertDoesNotExist()
            waitForText("CENTER -33.45000, 70.50000")

            open()
            field("Longitude").performTextReplacement("90")
            composeRule.onNodeWithText("CANCEL").performClick()
            waitForText("SETTINGS")
            open()
            section("UNITS")
            choose("Distance: NM", "KM")
            pressBack()
            waitForText("SETTINGS")
            assertEquals(DistanceUnit.NM, runBlocking { repository.settings.first() }.distanceUnit)
            assertEquals(ObservationCenter(-33.45, 70.5), runBlocking { repository.settings.first() }.observationCenter)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("CENTER 55.97250, 37.41306")
            composeRule.onNodeWithText("REFERENCE 55.97250, 37.41306").assertDoesNotExist()
            assertEquals(ObservationCenter(-33.45,70.5),runBlocking { repository.settings.first() }.observationCenter)
        }
    }

    @Test
    fun metricRangeStepsAndBoundariesUseTheSavedMetricScale() = withSettings {
        ActivityScenario.launch(MainActivity::class.java).use {
            open()
            section("UNITS")
            choose("Distance: NM", "KM")
            composeRule.onNodeWithText("APPLY").performClick()
            waitForText("80 KM")
            val zoomIn = composeRule.onNodeWithContentDescription("Zoom radar in")
            val zoomOut = composeRule.onNodeWithContentDescription("Zoom radar out")
            repeat(5) { zoomIn.performClick() }
            zoomIn.assertIsNotEnabled()
            for (range in listOf(2, 4, 10, 20, 40, 80, 160, 320, 640)) {
                composeRule.onAllNodesWithText("$range KM").assertCountEquals(2)
                if (range != 640) zoomOut.performClick()
            }
            zoomOut.assertIsNotEnabled()
        }
    }

    @Test
    fun appliesAllUnitsAndWindowChoiceAndPersistsUntilConfirmedReset() = withSettings { repository ->
        ActivityScenario.launch(MainActivity::class.java).use {
            open()
            section("UNITS")
            choose("Distance: NM", "KM")
            choose("Altitude: AUTO", "M")
            choose("Speed: KT", "KMH")
            choose("Vertical speed: FPM", "MPS")
            section("RADAR")
            composeRule.onNodeWithText("Startup range · last radar range").performScrollTo()
            section("SYSTEM")
            composeRule.onNodeWithText("Fullscreen").performScrollTo().performClick()
            composeRule.onNodeWithText("APPLY").performClick()
            waitForText("80 KM")
            composeRule.onAllNodesWithText("80 KM").assertCountEquals(2)
            val saved = runBlocking { repository.settings.first() }
            assertEquals(AltitudeUnit.M, saved.altitudeUnit)
            assertEquals(SpeedUnit.KMH, saved.speedUnit)
            assertEquals(VerticalSpeedUnit.MPS, saved.verticalSpeedUnit)
            assertEquals(false, saved.immersiveMode)
            composeRule.onNodeWithContentDescription("Zoom radar in").performClick()
            composeRule.waitUntil(5000) { runBlocking { repository.settings.first() }.initialRangeMeters == 40000.0 }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("40 KM")
            composeRule.onAllNodesWithText("40 KM").assertCountEquals(2)
            open()
            composeRule.onNodeWithText("RESET DEFAULTS").performClick()
            composeRule.onNodeWithText("Reset to defaults?").assertExists()
            composeRule.onNodeWithText("RESET").performClick()
            assertEquals(DistanceUnit.KM, runBlocking { repository.settings.first() }.distanceUnit)
            composeRule.onNodeWithText("APPLY").performClick()
            waitForText("40 NM")
            assertEquals(InstrumentSettings(), runBlocking { repository.settings.first() })
        }
    }

    @Test
    fun persistsRadarEditorAndMainScreenCommandsAcrossRelaunchAndReset() = withSettings { repository ->
        ActivityScenario.launch(MainActivity::class.java).use {
            open()
            choose("Aircraft tags: BASIC", "FULL")
            choose("Aircraft vectors: 1 MIN", "2 MIN")
            choose("Aircraft trails: 5 MIN", "10 MIN")
            choose("Alert radius: 200 NM", "50 NM")
            composeRule.onNodeWithText("APPLY").performClick()
            waitControl("Show ground targets")
            clickControl("Radar filters")
            composeRule.onNodeWithText("AIRBORNE  ON").performClick()
            field("Minimum altitude (FT)").performScrollTo().performTextReplacement("-100")
            field("Maximum altitude (FT)").performScrollTo().performTextReplacement("1000")
            composeRule.onNodeWithText("APPLY").performClick()
            waitControl("Show ground targets")
            waitControl("Clear minimum altitude")
            waitControl("Clear maximum altitude")
            waitControl("Show airborne targets")
            clickControl("Aircraft tags: FULL")
            clickControl("Aircraft vectors: 2 MIN")
            clickControl("Aircraft trails: 10 MIN")
            clickControl("Alert radius: 50 NM")
            clickControl("Zoom radar in")
            composeRule.waitUntil(5000) { runBlocking { repository.settings.first() }.initialRangeMeters == 37040.0 }
            composeRule.onAllNodesWithText("20 NM").assertCountEquals(2)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitControl("Show ground targets")
            waitControl("Clear minimum altitude")
            waitControl("Clear maximum altitude")
            waitControl("Show airborne targets")
            composeRule.onAllNodesWithText("20 NM").assertCountEquals(2)
            composeRule.onNodeWithContentDescription("Aircraft tags: OFF").assertExists()
            composeRule.onNodeWithContentDescription("Aircraft vectors: 5 MIN").assertExists()
            composeRule.onNodeWithContentDescription("Aircraft trails: 15 MIN").assertExists()
            composeRule.onNodeWithContentDescription("Alert radius: 100 NM").assertExists()
            clickControl("Clear minimum altitude")
            composeRule.waitUntil(5000) { runBlocking { repository.settings.first() }.radar.filters.minimumAltitudeMeters == null }
            clickControl("Radar filters")
            composeRule.onNodeWithText("CLEAR ALL").performClick()
            composeRule.waitUntil(5000) { !runBlocking { repository.settings.first() }.radar.filters.isActive }
            open()
            composeRule.onNodeWithText("RESET DEFAULTS").performClick()
            composeRule.onNodeWithText("RESET").performClick()
            composeRule.onNodeWithText("APPLY").performClick()
            waitForText("SETTINGS")
            assertEquals(InstrumentSettings(), runBlocking { repository.settings.first() })
        }
    }

    @Test fun profileSwitchesPersistIndependently() = withSettings { repository ->
        fun toggle(label: String) {
            open()
            section("MAPS")
            composeRule.onNodeWithText(label).performScrollTo().performClick()
            composeRule.onNodeWithText("APPLY").performClick()
            waitForText("SETTINGS")
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            toggle("GEO airports")
            val both = runBlocking { repository.settings.first() }
            assertEquals(true, both.navAirports && both.geoAirports)
            toggle("NAV airports")
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("SETTINGS")
            val saved = runBlocking { repository.settings.first() }
            assertEquals(false, saved.navAirports)
            assertEquals(true, saved.geoAirports)
            toggle("GEO airports")
            val neither = runBlocking { repository.settings.first() }
            assertEquals(false, neither.navAirports || neither.geoAirports)
        }
    }

    private fun clickControl(description: String) {
        composeRule.onNodeWithContentDescription(description).performClick()
    }

    private fun section(name: String) { composeRule.onNodeWithTag("settings-$name").performScrollTo().performClick() }

    private fun open() {
        waitForText("SETTINGS")
        composeRule.onNodeWithText("SETTINGS").performClick()
        waitForText("RADAR CONFIGURATION")
    }

    private fun field(label: String) = composeRule.onNode(hasText(label) and hasSetTextAction())

    private fun choose(description: String, option: String) {
        composeRule.onNodeWithContentDescription(description).performScrollTo().performClick()
        composeRule.onNodeWithText(option).performClick()
    }

    private fun waitControl(label: String) {
        composeRule.waitUntil(5000) { composeRule.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun withSettings(test: (DataStoreSettingsRepository) -> Unit) {
        val repository = DataStoreSettingsRepository(InstrumentationRegistry.getInstrumentation().targetContext)
        val original = runBlocking { repository.settings.first() }
        try {
            runBlocking { repository.resetToDefaults() }
            test(repository)
        } finally {
            runBlocking { repository.update { original } }
        }
    }
}
