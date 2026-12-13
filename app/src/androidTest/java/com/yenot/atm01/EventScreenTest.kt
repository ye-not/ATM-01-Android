package com.yenot.atm01

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class EventScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun click(label: String) {
        ui.waitUntil(10000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(label).performClick()
    }

    @Test fun simulatorToCardAndHistory() {
        click("DIAG")
        click("SCENARIO · NORMAL")
        click("EMERGENCY")
        click("START SIMULATOR")
        click("BACK")
        ui.waitUntil(20000) { ui.onAllNodesWithText("EVENTS · 7500",substring=true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("EVENTS · 7500",substring=true).performClick()
        ui.onNodeWithText("GLOBAL EMERGENCY · UNAVAILABLE",substring=true).assertExists()
        click("· EMERGENCY")
        ui.waitUntil(10000) { ui.onAllNodesWithText("EMERGENCY   7500",substring=true).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText("EMERGENCY   7500",substring=true)[0].performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("HISTORY ·",substring=true).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(5000) { ui.onAllNodesWithText("BARO ",substring=true).fetchSemanticsNodes().size >= 2 }
        click("WATCHLIST")
        ui.onNodeWithText("SAVE RULE").assertExists()
        click("SPECIAL")
        ui.onNodeWithText("Ил-76",substring=true).assertExists()
        click("CLOSE")
        click("DIAG")
        click("STOP")
        click("BACK")
    }
}
