package com.yenot.atm01

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yenot.atm01.core.designsystem.theme.AtmTheme
import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.ui.main.ConnectionState
import com.yenot.atm01.ui.main.MainScreen
import com.yenot.atm01.ui.main.MainScreenState
import com.yenot.atm01.ui.main.SystemUiState
import java.time.Instant
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SystemIndicatorsUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun showsDefaultStatusLabelsAndStandbyClock() {
        showScreen(SystemUiState())

        composeRule.onNodeWithText("ATM-01").assertIsDisplayed()
        composeRule.onNodeWithText("STANDBY").assertIsDisplayed()
        composeRule.onNodeWithText("NET UNKNOWN").assertIsDisplayed()
        composeRule.onNodeWithText("HW UNKNOWN").assertIsDisplayed()
        composeRule.onNodeWithText("SRC UNKNOWN").assertIsDisplayed()
        composeRule.onNodeWithText("VER test-version").assertIsDisplayed()
        composeRule.onNode(utcClock).assertIsDisplayed()
    }

    @Test
    fun displaysReportedDegradationAndOptionalControllerDisconnection() {
        showScreen(
            SystemUiState(
                internet = ConnectionState.CONNECTING,
                hardware = ConnectionState.DISCONNECTED,
                sourceName = "Receiver One",
                sourceStatus = DataSourceStatus("receiver", DataSourceState.DEGRADED)
            )
        )

        composeRule.onNodeWithText("DEGRADED").assertIsDisplayed()
        composeRule.onNodeWithText("NET CONNECTING").assertIsDisplayed()
        composeRule.onNodeWithText("HW DISCONNECTED").assertIsDisplayed()
        composeRule.onNodeWithText("SRC DEGRADED · Receiver One").assertIsDisplayed()
        composeRule.onNodeWithText("ACTIVE").assertDoesNotExist()
    }

    @Test
    fun utcClockTicksAndRefreshesWhenTheActivityReturns() {
        showScreen(SystemUiState())
        val before = clockText()
        composeRule.waitUntil(timeoutMillis = 3_000) { clockText() != before }

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)

        val currentUtc = Instant.now().toString().substring(11, 19)
        composeRule.waitUntil(timeoutMillis = 3_000) {
            val displayed = clockText()
            displayed.startsWith(currentUtc) ||
                displayed.startsWith(Instant.now().toString().substring(11, 19))
        }
        assertTrue(clockText().endsWith(" UTC"))
    }

    private fun showScreen(system: SystemUiState) {
        composeRule.setContent {
            AtmTheme { MainScreen(MainScreenState(system = system), Modifier.fillMaxSize(), "test-version") }
        }
    }

    private fun clockText(): String =
        composeRule.onNode(utcClock).fetchSemanticsNode().config[SemanticsProperties.Text].single().text

    private val utcClock = SemanticsMatcher("24-hour UTC clock") { node ->
        node.config.getOrElse(SemanticsProperties.Text) { emptyList() }
            .any { it.text.matches(Regex("[0-9]{2}:[0-9]{2}:[0-9]{2} UTC")) }
    }
}
