package com.yenot.atm01

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RadarDisplayTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun showsStandbyWithCardinalAndRangeLabels() {
        composeRule.onAllNodesWithText("STANDBY").assertCountEquals(1)
        composeRule.onNodeWithText("STANDBY").assertIsDisplayed()
        composeRule.onNodeWithText("RANGE").assertIsDisplayed()
        val activity = composeRule.activity
        @Suppress("DEPRECATION")
        val versionName = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
        composeRule.onNodeWithText("VER ${requireNotNull(versionName)}").assertIsDisplayed()

        for (direction in listOf("N", "E", "S", "W")) {
            composeRule.onNodeWithText(direction).assertIsDisplayed()
        }
        assertRanges("40", "10", "20", "30")
    }

    @Test
    fun zoomButtonsUpdateTheRangeReadoutAndRingLabels() {
        zoomIn().assertIsEnabled().performClick()

        assertRanges("20", "5", "10", "15")
        composeRule.onNodeWithText("40 NM").assertDoesNotExist()
        composeRule.onNodeWithText("30 NM").assertDoesNotExist()

        zoomOut().assertIsEnabled().performClick()

        assertRanges("40", "10", "20", "30")
        composeRule.onNodeWithText("15 NM").assertDoesNotExist()
    }

    @Test
    fun disablesOnlyTheButtonForTheReachedLimit() {
        repeat(3) { zoomIn().performClick() }

        assertRanges("5", "1.25", "2.5", "3.75")
        zoomIn().assertIsNotEnabled()
        zoomOut().assertIsEnabled()

        repeat(6) { zoomOut().performClick() }

        assertRanges("320", "80", "160", "240")
        zoomOut().assertIsNotEnabled()
        zoomIn().assertIsEnabled()
    }

    @Test
    fun rapidTouchTapsAreAppliedInSequence() {
        zoomIn().performTouchInput {
            repeat(2) { click() }
        }

        assertRanges("10", "2.5", "5", "7.5")
        zoomIn().assertIsEnabled()

        zoomOut().performTouchInput {
            repeat(4) { click() }
        }

        assertRanges("160", "40", "80", "120")
        zoomOut().assertIsEnabled()
    }

    private fun zoomIn() = composeRule.onNodeWithContentDescription("Zoom radar in")

    private fun zoomOut() = composeRule.onNodeWithContentDescription("Zoom radar out")

    private fun assertRanges(current: String, vararg innerRings: String) {
        for (range in innerRings) {
            composeRule.onNodeWithText("$range NM").assertIsDisplayed()
        }
        val outerRange = composeRule.onAllNodesWithText("$current NM").assertCountEquals(2)
        outerRange[0].assertIsDisplayed()
        outerRange[1].assertIsDisplayed()
    }
}
