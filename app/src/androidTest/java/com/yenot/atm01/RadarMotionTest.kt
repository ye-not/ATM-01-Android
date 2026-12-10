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

class RadarMotionTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun vectorButtonCyclesAllHorizonsAndLeavesSymbolsAndTags() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(ctx, RadarTestActivity::class.java).putExtra("scenario", "tags")
        ActivityScenario.launch<RadarTestActivity>(intent).use {
            waitForLayer("aircraftVectors")
            waitForLayer("aircraftTags")
            for ((before, after) in listOf("1 MIN" to "2 MIN", "2 MIN" to "5 MIN", "5 MIN" to "OFF",
                "OFF" to "30 SEC", "30 SEC" to "1 MIN")) {
                compose.onNodeWithContentDescription("Aircraft vectors: $before").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithContentDescription("Aircraft vectors: $after").fetchSemanticsNodes().isNotEmpty()
                }
                if (after == "OFF") compose.onNodeWithTag("aircraftVectors").assertDoesNotExist()
                else waitForLayer("aircraftVectors")
                waitForLayer("aircraftTags")
                compose.onNodeWithTag("aircraftSymbols").assertExists()
            }
        }
    }

    @Test
    fun normalStartHasNoVectorsOrTestTraffic() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("STANDBY").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("aircraftVectors").assertDoesNotExist()
            compose.onNodeWithTag("aircraftSymbols").assertDoesNotExist()
        }
    }

    private fun waitForLayer(tag: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }
}
