package com.yenot.atm01.data.live

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.designsystem.theme.AtmTheme
import com.yenot.atm01.core.domain.datasource.*
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.core.domain.simulator.SimulatorScenario
import com.yenot.atm01.data.diagnostics.NetworkDiagnostics
import com.yenot.atm01.data.diagnostics.readDeviceDiagnostics
import com.yenot.atm01.ui.diagnostics.DiagnosticsScreen
import com.yenot.atm01.ui.diagnostics.SettingsReadHealth
import com.yenot.atm01.ui.main.SystemUiState
import com.yenot.atm01.ui.sources.*
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.single
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LiveDiagnosticsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun retryHeaderSupportsSecondsDateAndInvalidValues() = runBlocking {
        val at = Instant.parse("2026-12-12T10:00:00Z")
        assertEquals(at.plusSeconds(60), retryDeadline("Sat, 12 Dec 2026 10:01:00 GMT", at))
        assertNull(retryDeadline("invalid", at))
        val adapter = LiveAdapter(Provider.AdsbLol, http = AircraftHttp { _, _ ->
            HttpReply(429, retryAfter = "30")
        }, now = { at })
        val result = adapter.observeAircraft(AircraftQuery(0.0, 0.0, 1000.0)).single() as DataSourceEvent.Failure
        assertEquals(at.plusSeconds(30), result.error.retryAfter)
    }

    @Test
    fun threeSyntheticProviders() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val owner = InstrumentSources(scope, { error("unused") }, { GeoPoint(55.0, 37.0) }) {}
        val cancel = CompletableDeferred<Unit>()
        fun testSource(provider: Provider, name: String, radius: Int, reply: suspend () -> HttpReply): PollingSource {
            val adapter = LiveAdapter(provider, { UUID.randomUUID().toString() }, AircraftHttp { _, _ -> reply() })
            val source = object : AircraftDataSource by adapter {
                override val info = adapter.info.copy(displayName = name)
            }
            return PollingSource(source, PollPolicy(true, 5000, 1000, radius * 1852.0, 1852.0))
        }
        val fast = testSource(Provider.AdsbFi, "TEST / FAST", 250) {
            val rows = (1..12).joinToString(",") {
                """{"hex":"abc${it.toString().padStart(3, '0')}","lat":55,"lon":37,"seen_pos":1}"""
            }
            HttpReply(200, """{"now":${System.currentTimeMillis()},"ac":[$rows]}""")
        }
        val slow = testSource(Provider.AdsbLol, "TEST / SLOW", 120) {
            try { awaitCancellation() } finally { cancel.complete(Unit) }
        }
        val down = testSource(Provider.FlyItaly(), "TEST / OFFLINE", 100) { HttpReply(503, retryAfter = "30") }
        val session = LivePolling(listOf(fast, slow, down))
        val query = MutableStateFlow(AircraftQuery(55.0, 37.0, 180 * 1852.0))
        try {
            owner.execute(SourceAction.StartLive(session, query))
            val activity = compose.activity
            val read = { readDeviceDiagnostics(activity) }
            compose.setContent {
                AtmTheme {
                    DiagnosticsScreen("test", 4, NetworkDiagnostics(), SettingsReadHealth.LOADING,
                        SystemUiState(sourceName = "LIVE"), read, {}, Modifier.safeDrawingPadding(),
                        sourceControls = owner.controls.collectAsState().value)
                }
            }
            compose.waitUntil(5000) { owner.controls.value.live.targets == 12 && down.stats.value.streak == 1 }
            for (text in listOf("TEST / FAST", "REQUESTING", "HTTP 503")) {
                compose.onNodeWithText(text).assertIsDisplayed()
            }
            val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            if (directory != null) {
                val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                File(directory, "live-diagnostics.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            owner.execute(SourceAction.StartSimulator(SimulatorScenario.NORMAL, 1))
            assertTrue(cancel.isCompleted)
            assertEquals(DataSourceType.SIMULATOR, owner.controls.value.type)
            owner.execute(SourceAction.Stop)
            assertEquals(0, owner.controls.value.live.enabled)
        } finally {
            scope.cancel()
        }
    }
}
