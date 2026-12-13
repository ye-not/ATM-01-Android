package com.yenot.atm01

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yenot.atm01.core.domain.settings.ObservationCenter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RadarDisplayTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<RadarDefaultsActivity>()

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
        repeat(5) { zoomIn().performClick() }

        assertRanges("1", "0.25", "0.5", "0.75")
        zoomIn().assertIsNotEnabled()
        zoomOut().assertIsEnabled()

        repeat(8) { zoomOut().performClick() }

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

    @Test
    fun allNauticalStepsAppearInSequence() {
        repeat(5) { zoomIn().performClick() }
        assertSteps(listOf(1, 2, 5, 10, 20, 40, 80, 160, 320), "NM")
    }

    @Test
    fun touchPanPinchAndRecenterKeepReferenceAndIgnoreRotation() {
        val scope = composeRule.onNodeWithTag("radarViewport")
        val repository = composeRule.activity.instrumentRepository
        val saved = runBlocking { repository.settings.first().observationCenter }
        val reference = saved?.let {
            java.lang.String.format(java.util.Locale.US, "%.5f, %.5f", it.latitudeDegrees, it.longitudeDegrees)
        } ?: "55.59150, 37.26150"
        composeRule.onNodeWithText("CENTER $reference").assertExists()
        scope.performTouchInput { swipe(center, center + Offset(width * 0.22f, -height * 0.10f)) }
        composeRule.onNodeWithText("CENTER $reference").assertDoesNotExist()
        composeRule.onNodeWithText("REFERENCE $reference").assertExists()

        scope.performTouchInput {
            val span = height * 0.15f
            down(0, center - Offset(span, 0f))
            down(1, center + Offset(span, 0f))
            updatePointerTo(0, center - Offset(0f, span))
            updatePointerTo(1, center + Offset(0f, span))
            move()
            up(1)
            up(0)
        }
        assertRanges("40", "10", "20", "30")
        scope.performTouchInput {
            val pivot = center + Offset(width * 0.12f, 0f)
            val span = height * 0.10f
            down(0, pivot - Offset(span, 0f))
            down(1, pivot + Offset(span, 0f))
            for (step in 1..8) {
                val distance = span * (1f + 0.04f * step)
                updatePointerTo(0, pivot - Offset(distance, 0f))
                updatePointerTo(1, pivot + Offset(distance, 0f))
                move()
            }
            up(1)
            up(0)
        }
        assertRanges("20", "5", "10", "15")
        composeRule.onNodeWithContentDescription("Recenter radar").assertIsEnabled().performClick()
        composeRule.onNodeWithText("CENTER $reference").assertExists()
        composeRule.onNodeWithContentDescription("Recenter radar").assertIsNotEnabled()
        assertRanges("20", "5", "10", "15")
    }

    @Test
    fun polarPanAndPinchKeepReferenceAndCancellationDoesNotCarryMovementIntoNextGesture() {
        val repository = composeRule.activity.instrumentRepository
        val original = runBlocking { repository.settings.first() }
        val reference = "89.95000, 179.99000"
        try {
            runBlocking { repository.update { it.copy(observationCenter = ObservationCenter(89.95, 179.99)) } }
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodesWithText("CENTER $reference").fetchSemanticsNodes().isNotEmpty()
            }
            repeat(3) { zoomOut().performClick() }
            assertRanges("320", "80", "160", "240")

            val surface = composeRule.onNodeWithTag("radarViewport")
            surface.performTouchInput {
                down(center)
                moveTo(center + Offset(2f, 0f))
                cancel()
            }
            composeRule.onNodeWithText("CENTER $reference").assertExists()
            surface.performTouchInput { swipe(center, center + Offset(24f, 0f)) }
            composeRule.onNodeWithText("CENTER $reference").assertDoesNotExist()
            composeRule.onNodeWithText("REFERENCE $reference").assertExists()

            surface.performTouchInput {
                val pivot = center + Offset(width * 0.12f, 0f)
                val span = height * 0.12f
                down(0, pivot - Offset(span, 0f))
                down(1, pivot + Offset(span, 0f))
                for (step in 1..8) {
                    val distance = span * (1f + 0.04f * step)
                    updatePointerTo(0, pivot - Offset(distance, 0f))
                    updatePointerTo(1, pivot + Offset(distance, 0f))
                    move()
                }
                up(1)
                up(0)
            }
            assertRanges("160", "40", "80", "120")
            composeRule.onNodeWithText("REFERENCE $reference").assertExists()
            composeRule.onNodeWithContentDescription("Recenter radar").assertIsEnabled().performClick()
            composeRule.onNodeWithText("CENTER $reference").assertExists()
        } finally {
            runBlocking { repository.update { original } }
        }
    }

    private fun assertSteps(ranges: List<Int>, unit: String) {
        for ((index, range) in ranges.withIndex()) {
            composeRule.onAllNodesWithText("$range $unit").assertCountEquals(2)
            if (index < ranges.lastIndex) zoomOut().performClick()
        }
        zoomOut().assertIsNotEnabled()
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
