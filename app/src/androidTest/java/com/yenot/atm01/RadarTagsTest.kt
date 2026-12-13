package com.yenot.atm01

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

class RadarTagsTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun cyclesBasicFullOffThroughRadarCommandsAndKeepsSymbols() {
        launch("tags").use {
            waitForLayer()
            compose.onNodeWithContentDescription("Aircraft tags: BASIC").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription("Tags: 6 full", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("Aircraft tags: FULL").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription("Aircraft tags: OFF").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("aircraftTags").assertDoesNotExist()
            compose.onNodeWithTag("aircraftSymbols").assertExists()
            compose.onNodeWithContentDescription("Aircraft tags: OFF").performClick()
            waitForLayer()
        }
    }

    @Test
    fun denseTargetsKeepTheirSymbolsWhenLabelsDoNotFit() {
        launch("dense").use {
            waitForLayer()
            compose.onNodeWithContentDescription("Aircraft tags: BASIC").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription("Aircraft tags: FULL").fetchSemanticsNodes().isNotEmpty()
            }
            waitForLayer()
            compose.onNodeWithTag("aircraftSymbols").assertExists()
        }
    }

    @Test
    fun normalStartHasNoTagLayerOrTestData() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("STANDBY").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("aircraftTags").assertDoesNotExist()
        }
    }

    private fun waitForLayer() = compose.waitUntil(10_000) {
        compose.onAllNodesWithTag("aircraftTags").fetchSemanticsNodes().isNotEmpty()
    }

    private fun launch(scenario: String): ActivityScenario<RadarTestActivity> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        return ActivityScenario.launch(Intent(ctx, RadarTestActivity::class.java)
            .putExtra("scenario", scenario)
            .putExtra("tagMode", "BASIC"))
    }
}
