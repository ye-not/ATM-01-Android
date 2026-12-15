package com.yenot.atm01

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

class RadarSymbolsTest {
    @get:Rule val composeRule = createEmptyComposeRule()

    @Test
    fun normalLaunchContainsNoTestDataOrSymbolLayer() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("STANDBY")
            composeRule.onNodeWithTag("aircraftSymbols").assertDoesNotExist()
            composeRule.onNodeWithText("TEST DATA", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun debugSourceRendersTheRectangularVisibleSubsetAndMarksTestData() {
        launch("categories").use {
            waitFor("TEST DATA · 7/9 VISIBLE")
            composeRule.onNodeWithTag("aircraftSymbols").assertExists()
        }
    }

    @Test
    fun debugSourceRetainsLostAndStaleSymbolsAcrossSnapshots() {
        launch("states").use {
            waitFor("TEST DATA · 6/6 VISIBLE")
            composeRule.onNodeWithTag("aircraftSymbols").assertExists()
        }
    }

    @Test fun groundFilterUpdatesVisibleMarksWithoutRestart() {
        launch("dense").use {
            waitFor("TEST DATA · 36/36 VISIBLE")
            composeRule.onNodeWithContentDescription("Radar filters").performClick()
            composeRule.onNodeWithText("AIRBORNE  ON").performClick()
            composeRule.onNodeWithText("APPLY").performClick()
            waitFor("TEST DATA · 4/36 VISIBLE")
            composeRule.onNodeWithContentDescription("Show airborne targets").performClick()
            waitFor("TEST DATA · 36/36 VISIBLE")
            composeRule.onNodeWithContentDescription("Radar filters").performClick()
            composeRule.onNodeWithText("GROUND  ON").performClick()
            composeRule.onNodeWithText("APPLY").performClick()
            waitFor("TEST DATA · 32/36 VISIBLE")
            composeRule.onNodeWithContentDescription("Show ground targets").performClick()
            waitFor("TEST DATA · 36/36 VISIBLE")
        }
    }

    private fun launch(scenario: String): ActivityScenario<RadarTestActivity> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, RadarTestActivity::class.java).putExtra("scenario", scenario)
        return ActivityScenario.launch(intent)
    }

    private fun waitFor(text: String) {
        composeRule.waitUntil(10_000) { composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
