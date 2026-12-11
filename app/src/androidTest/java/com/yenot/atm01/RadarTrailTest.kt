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

class RadarTrailTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun switchesTrailWindowWithoutChangingSymbolsAndCanRevealHistoryAfterOff() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(ctx, RadarTestActivity::class.java).putExtra("scenario", "trails").putExtra("trailMode", "OFF")
        ActivityScenario.launch<RadarTestActivity>(intent).use {
            waitForSymbols()
            compose.onNodeWithTag("aircraftTrails").assertDoesNotExist()
            for ((before, after) in listOf("OFF" to "1 MIN", "1 MIN" to "5 MIN", "5 MIN" to "10 MIN",
                "10 MIN" to "15 MIN", "15 MIN" to "OFF")) {
                compose.onNodeWithContentDescription("Aircraft trails: $before").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithContentDescription("Aircraft trails: $after").fetchSemanticsNodes().isNotEmpty()
                }
                if (after == "OFF") compose.onNodeWithTag("aircraftTrails").assertDoesNotExist()
                else compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("aircraftTrails").fetchSemanticsNodes().isNotEmpty()
                }
                waitForSymbols()
            }
        }
    }

    @Test
    fun normalStartHasNoTrailLayer() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("STANDBY").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("aircraftTrails").assertDoesNotExist()
        }
    }

    private fun waitForSymbols() = compose.waitUntil(10_000) {
        compose.onAllNodesWithTag("aircraftSymbols").fetchSemanticsNodes().isNotEmpty()
    }
}
