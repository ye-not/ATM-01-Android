package com.yenot.atm01

import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

class RadarFollowUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun tappingSymbolFollowsAndPanKeepsSelection() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(ctx, RadarTestActivity::class.java).putExtra("scenario", "tags").putExtra("tagMode", "OFF")
        ActivityScenario.launch<RadarTestActivity>(intent).use {
            waitForLayer("aircraftSymbols")
            val scope = compose.onNodeWithTag("radarViewport")
            scope.performTouchInput { click(center + Offset(-height * .35f, -height * .20f)) }
            waitForLayer("selectedAircraft")
            waitForLayer("aircraftTags")
            waitForControl("Enable FOLLOW")
            compose.onNodeWithContentDescription("Enable FOLLOW").performClick()
            waitForControl("Disable FOLLOW")
            scope.performTouchInput { swipe(center, center + Offset(width * .18f, 0f)) }
            waitForControl("Enable FOLLOW")
            waitForLayer("selectedAircraft")
            compose.onNodeWithContentDescription("Enable FOLLOW").performClick()
            waitForControl("Disable FOLLOW")
            compose.onNodeWithContentDescription("Clear aircraft selection").performClick()
            compose.onNodeWithTag("selectedAircraft").assertDoesNotExist()
        }
    }

    private fun waitForLayer(tag: String) = compose.waitUntil(20_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForControl(description: String) = compose.waitUntil(20_000) {
        compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
    }
}
