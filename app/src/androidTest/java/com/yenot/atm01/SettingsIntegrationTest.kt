package com.yenot.atm01

import android.view.WindowManager
import androidx.lifecycle.ViewModelProvider
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.maps.MapProfile
import com.yenot.atm01.ui.main.MainScreenViewModel
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.data.settings.DataStoreSettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsIntegrationTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test fun restoresSavedMapAndMetricRange() {
        val repo = DataStoreSettingsRepository(InstrumentationRegistry.getInstrumentation().targetContext)
        val original = runBlocking { repo.settings.first() }
        val saved = InstrumentSettings(mapProfile = MapProfile.NAV, distanceUnit = DistanceUnit.KM,
            initialRangeMeters = 160000.0)
        try {
            runBlocking { repo.update { saved } }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: MainScreenViewModel
                scenario.onActivity { model = ViewModelProvider(it)[MainScreenViewModel::class.java] }
                composeRule.waitUntil(10000) {
                    val radar = model.state.value.radar
                    radar.mapProfile == MapProfile.NAV && radar.rangeMeters == 160000.0 &&
                        model.settings.value?.distanceUnit == DistanceUnit.KM
                }
            }
        } finally {
            runBlocking { repo.update { original } }
        }
    }

    @Test
    fun usesStoredStartupRangeAndAppliesWindowSettingsWithoutResettingLiveRange() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = DataStoreSettingsRepository(context)
        val original = runBlocking { repository.settings.first() }
        try {
            runBlocking {
                repository.update { it.copy(distanceUnit = DistanceUnit.NM, initialRangeMeters = 37_040.0, immersiveMode = false, keepScreenOn = false) }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                composeRule.onAllNodesWithText("20 NM").assertCountEquals(2)
                awaitWindow(scenario, immersive = false, keepOn = false)

                runBlocking {
                    repository.update { it.copy(initialRangeMeters = 18_520.0, immersiveMode = true, keepScreenOn = true) }
                }
                awaitWindow(scenario, immersive = true, keepOn = true)
                composeRule.onAllNodesWithText("20 NM").assertCountEquals(2)
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                composeRule.onAllNodesWithText("10 NM").assertCountEquals(2)
            }
        } finally {
            runBlocking { repository.update { original } }
        }
    }

    private fun awaitWindow(scenario: ActivityScenario<MainActivity>, immersive: Boolean, keepOn: Boolean) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            var matches = false
            scenario.onActivity { activity ->
                val window = activity.window
                val insets = ViewCompat.getRootWindowInsets(window.decorView)
                val keepingOn = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
                matches = insets != null && keepingOn == keepOn &&
                    insets.isVisible(WindowInsetsCompat.Type.statusBars()) == !immersive &&
                    insets.isVisible(WindowInsetsCompat.Type.navigationBars()) == !immersive
            }
            matches
        }
    }
}
