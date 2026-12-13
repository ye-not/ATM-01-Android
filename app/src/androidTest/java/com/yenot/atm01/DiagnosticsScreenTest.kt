package com.yenot.atm01

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.pm.PackageInfoCompat
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yenot.atm01.data.diagnostics.observeDefaultNetwork
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagnosticsScreenTest {
    @get:Rule val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun opensDiagnosticsAndShowsActualAppAndDeviceDataAndUnavailableSubsystems() {
        open()
        val activity = composeRule.activity
        @Suppress("DEPRECATION")
        val pkg = activity.packageManager.getPackageInfo(activity.packageName, 0)
        val versionCode = PackageInfoCompat.getLongVersionCode(pkg).toString()
        val version = requireNotNull(pkg.versionName)
        for (text in listOf(
            version, versionCode, Build.MODEL, "${Build.VERSION.RELEASE} / ${Build.VERSION.SDK_INT}",
            "Screen resolution", "Available / total RAM", "Free internal storage", "AVAILABLE",
            "Last successful retrieval", "NOT IMPLEMENTED",
            "Disk cache", "OurAirports", "Fix age", "DISABLED · provider policy pending", "Active requests"
        )) {
            waitForText(text)
            composeRule.onNodeWithText(text).performScrollTo().assertIsDisplayed()
        }
        composeRule.onAllNodesWithText("NOT CONFIGURED")[0].performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("BACK").performClick()
        waitForText("RANGE")
        open()
        pressBack()
        waitForText("RANGE")
    }

    @Test
    fun passiveNetworkObserverMatchesAndroidDefaultNetworkAndCanBeCollectedAgain() {
        val manager = composeRule.activity.getSystemService(ConnectivityManager::class.java)
        repeat(2) {
            val active = manager.activeNetwork
            val expectedValidation = if (active == null) false else manager.getNetworkCapabilities(active)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val snapshot = runBlocking {
                withTimeout(5_000) {
                    observeDefaultNetwork(manager).first { it.connected == (active != null) && it.validated == expectedValidation }
                }
            }
            assertEquals(expectedValidation, snapshot.validated)
        }
    }

    private fun open() {
        waitForText("DIAG")
        composeRule.onNodeWithText("DIAG").performClick()
        waitForText("ATM-01 / DIAGNOSTICS")
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
