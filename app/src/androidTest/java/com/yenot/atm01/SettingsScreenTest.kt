package com.yenot.atm01

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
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

            open()
            field("Longitude").performTextReplacement("90")
            composeRule.onNodeWithText("CANCEL").performClick()
            waitForText("SETTINGS")
            open()
            choose("Distance: NM", "KM")
            pressBack()
            waitForText("SETTINGS")
            assertEquals(DistanceUnit.NM, runBlocking { repository.settings.first() }.distanceUnit)
            assertEquals(ObservationCenter(-33.45, 70.5), runBlocking { repository.settings.first() }.observationCenter)
        }
    }

    @Test
    fun appliesAllUnitsAndWindowChoiceAndPersistsUntilConfirmedReset() = withSettings { repository ->
        ActivityScenario.launch(MainActivity::class.java).use {
            open()
            choose("Distance: NM", "KM")
            choose("Altitude: FT", "M")
            choose("Speed: KT", "KMH")
            choose("Vertical speed: FPM", "MPS")
            choose("Initial range: 74.08 KM", "37.04 KM")
            composeRule.onNodeWithText("Fullscreen").performScrollTo().performClick()
            composeRule.onNodeWithText("APPLY").performClick()
            waitForText("74.08 KM")
            composeRule.onAllNodesWithText("74.08 KM").assertCountEquals(2)
            val saved = runBlocking { repository.settings.first() }
            assertEquals(AltitudeUnit.M, saved.altitudeUnit)
            assertEquals(SpeedUnit.KMH, saved.speedUnit)
            assertEquals(VerticalSpeedUnit.MPS, saved.verticalSpeedUnit)
            assertEquals(false, saved.immersiveMode)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("37.04 KM")
            composeRule.onAllNodesWithText("37.04 KM").assertCountEquals(2)
            open()
            composeRule.onNodeWithText("RESET DEFAULTS").performClick()
            composeRule.onNodeWithText("Reset to defaults?").assertExists()
            composeRule.onNodeWithText("RESET").performClick()
            assertEquals(DistanceUnit.KM, runBlocking { repository.settings.first() }.distanceUnit)
            composeRule.onNodeWithText("APPLY").performClick()
            waitForText("20 NM")
            assertEquals(InstrumentSettings(), runBlocking { repository.settings.first() })
        }
    }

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
