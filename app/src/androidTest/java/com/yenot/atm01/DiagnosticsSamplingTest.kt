package com.yenot.atm01

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yenot.atm01.core.designsystem.theme.AtmTheme
import com.yenot.atm01.data.diagnostics.DeviceDiagnostics
import com.yenot.atm01.data.diagnostics.NetworkDiagnostics
import com.yenot.atm01.ui.diagnostics.DiagnosticsScreen
import com.yenot.atm01.ui.diagnostics.SettingsReadHealth
import com.yenot.atm01.ui.main.SystemUiState
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagnosticsSamplingTest {
    @get:Rule val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun periodicallySamplesOnlyWhileStarted() {
        val reads = AtomicInteger()
        val readDevice = {
            val seconds = reads.incrementAndGet()
            DeviceDiagnostics(
                manufacturer = "Test",
                model = "Tablet",
                androidVersion = "16",
                apiLevel = 36,
                screenWidth = 1340,
                screenHeight = 800,
                availableRamBytes = 1L,
                totalRamBytes = 2L,
                freeStorageBytes = 3L,
                processElapsedMillis = seconds * 1_000L
            )
        }
        composeRule.setContent {
            AtmTheme {
                DiagnosticsScreen(
                    versionName = "test",
                    versionCode = 1,
                    network = NetworkDiagnostics(),
                    settingsHealth = SettingsReadHealth.LOADING,
                    system = SystemUiState(),
                    readDevice = readDevice,
                    onBack = {}
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { reads.get() >= 2 }
        val scenario = composeRule.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        val before = reads.get()
        SystemClock.sleep(1_200)
        assertEquals(before, reads.get())
        scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitUntil(timeoutMillis = 5_000) { reads.get() > before }
    }
}
