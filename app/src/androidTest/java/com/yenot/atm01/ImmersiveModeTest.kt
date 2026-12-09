package com.yenot.atm01

import android.view.Window
import android.view.WindowManager
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImmersiveModeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun hidesBothBarsAndAllowsTransientSystemGestures() {
        val window = composeRule.activity.window
        awaitHiddenBars(window)
        composeRule.runOnUiThread {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            assertEquals(
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                controller.systemBarsBehavior
            )
        }
    }

    @Test
    fun keepsScreenOnOnlyWhileResumedAndRestoresImmersiveMode() {
        val window = composeRule.activity.window
        val scenario = composeRule.activityRule.scenario
        composeRule.runOnUiThread { assertTrue(keepsScreenOn(window)) }

        scenario.moveToState(Lifecycle.State.CREATED)
        composeRule.runOnUiThread { assertFalse(keepsScreenOn(window)) }

        scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.runOnUiThread { assertTrue(keepsScreenOn(window)) }
        awaitHiddenBars(window)
    }

    private fun awaitHiddenBars(window: Window) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.runOnUiThread {
                val insets = ViewCompat.getRootWindowInsets(window.decorView)
                insets != null &&
                    !insets.isVisible(WindowInsetsCompat.Type.statusBars()) &&
                    !insets.isVisible(WindowInsetsCompat.Type.navigationBars())
            }
        }
    }

    private fun keepsScreenOn(window: Window): Boolean =
        window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
}
