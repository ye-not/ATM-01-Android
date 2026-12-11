package com.yenot.atm01

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SourceControlsIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun switchesSourcesReturnsToRadarAndRetainsSessionAcrossBackground() {
        waitFor("STANDBY")
        openDiagnostics()
        click("TARGETS · 6")
        click("25")
        click("START SIMULATOR")
        waitFor("SIMULATOR · PLAYING")
        backToRadar()
        waitFor("SRC ACTIVE · SIMULATOR · SYNTHETIC")
        waitFor("24")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor("SRC ACTIVE · SIMULATOR · SYNTHETIC")

        openDiagnostics()
        waitFor("TARGETS · 25")
        selectReplay()
        waitFor("REPLAY · PLAYING")
        backToRadar()
        waitFor("SRC ACTIVE · REPLAY · SYNTHETIC RECORDING")
        waitFor("3")
        compose.onNodeWithText("SIMULATOR · SYNTHETIC", substring = true).assertDoesNotExist()
        compose.onNodeWithText("24").assertDoesNotExist()
        openDiagnostics()
        click("STOP")
        backToRadar()
        waitFor("STANDBY")
        compose.onNodeWithText("REPLAY · SYNTHETIC RECORDING", substring = true).assertDoesNotExist()
        compose.onNodeWithText("3").assertDoesNotExist()
    }

    @Test
    fun pausesSpeedsResetsAndSeeksThroughDiagnostics() {
        openDiagnostics()
        click("START SIMULATOR")
        waitFor("SIMULATOR · PLAYING")
        click("PAUSE")
        waitFor("SIMULATOR · PAUSED")
        val frozen = position("simulator-position")
        click("SPEED · 1×")
        click("4×")
        waitFor("SPEED · 4×")
        assertEquals(frozen, position("simulator-position"))
        click("RESUME")
        compose.waitUntil(5_000) { position("simulator-position") >= frozen + 2_000 }
        click("PAUSE")
        waitFor("SIMULATOR · PAUSED")
        val beforeReset = position("simulator-position")
        click("RESET")
        waitFor("SIMULATOR · PLAYING")
        assertTrue(position("simulator-position") < beforeReset)

        click("SPEED · 4×")
        click("1×")
        selectReplay()
        click("PAUSE")
        waitFor("REPLAY · PAUSED")
        seekTo(18_000f, "SEEK 00:18.0")
        compose.waitUntil(5_000) { position("replay-position") == 18_000L }
        seekTo(3_000f, "SEEK 00:03.0")
        compose.waitUntil(5_000) { position("replay-position") == 3_000L }
        click("SPEED · 1×")
        click("8×")
        click("RESUME")
        waitFor("REPLAY · COMPLETED")
        assertEquals(24_000L, position("replay-position"))
        click("RESTART")
        waitFor("REPLAY · PLAYING")
        click("STOP")
        waitFor("STANDBY")
    }

    private fun selectReplay() {
        click("MODE · SIMULATOR")
        click("REPLAY")
        waitFor("RECORDING · Synthetic demo · 3 aircraft")
        click("START REPLAY")
    }

    private fun seekTo(offset: Float, label: String) {
        compose.onNodeWithTag("replay-seek").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) {
            it(offset)
        }
        click(label)
    }

    private fun openDiagnostics() {
        click("DIAG")
        waitFor("SOURCE CONTROL")
    }

    private fun backToRadar() {
        click("BACK")
        waitFor("RANGE")
    }

    private fun position(tag: String): Long {
        val text = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.Text]
            .first().text.substringBefore(" / ")
        val (minutes, seconds) = text.split(':')
        return minutes.toLong() * 60_000 + seconds.replace(".", "").toLong() * 100
    }

    private fun click(text: String) {
        waitFor(text)
        compose.onNodeWithText(text).performClick()
    }

    private fun waitFor(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
