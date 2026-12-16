package com.yenot.atm01.data.live

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.runtime.mutableStateOf
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import android.widget.EditText
import android.view.WindowManager
import com.yenot.atm01.ui.settings.DataSources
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

    @Test fun orphanRecoveryRequiresExplicitProviderWait() = runBlocking {
        val activity = compose.activity
        val directory = File(activity.noBackupFilesDir, UUID.randomUUID().toString()).apply { mkdirs() }
        val spec = standbyProviders.single { it.provider == Provider.AdsbLol }
        val file = android.util.AtomicFile(File(directory, spec.provider.id + ".attempts"))
        val marker = android.util.AtomicFile(File(file.baseFile.path + ".hold"))
        val time = System.currentTimeMillis()
        val clock = RetryClock(7) { 123L }
        val providers = LiveProviders(directory, AircraftHttp { _,_ -> error("No network") }, clock = clock) { time }
        try {
            file.replace(LiveBudget(1,500).apply { reserve(time,180000) }::write)
            marker.replace({ it.writeLong(-1L) })
            providers.load()
            val action = CompletableDeferred<Pair<String,Int>>()
            compose.setContent {
                AtmTheme {
                    DiagnosticsScreen("TEST", 7, NetworkDiagnostics(), SettingsReadHealth.LOADING,
                        SystemUiState(sourceName = "STANDBY"), { readDeviceDiagnostics(activity) }, {},
                        sourceControls = SourceControlsState(provider = providers.state.collectAsState().value),
                        onRetryConfirmed = { name, seconds -> action.complete(name to seconds) })
                }
            }
            val button = compose.onNodeWithText("PROVIDER CONFIRMED EXPIRY · START WAIT")
            button.assertIsNotEnabled()
            compose.onNodeWithText("Provider-confirmed wait (seconds)").performScrollTo().performTextInput("600")
            button.performScrollTo().performClick()
            val (name,seconds) = withTimeout(3000) { action.await() }
            assertEquals(spec.provider.name, name)
            providers.confirmRetry(name,seconds)
            button.assertDoesNotExist()
            assertEquals(600000L, ProviderAdmission(spec,file,500,{ time },clock = clock) { _,_ -> }.reserve())
        } finally { directory.deleteRecursively() }
        Unit
    }

    @Test
    fun keyEntryIsSecureAndOnlyChangesTheDraft() {
        val token = UUID.randomUUID().toString()
        val draft = mutableStateOf<ProviderEdit?>(null)
        val saved = ProviderSetting("FlyItalyADSB", available = true)
        compose.setContent {
            AtmTheme { DataSources(saved, draft.value, true) { draft.value = it } }
        }
        compose.onNodeWithText("ENTER KEY").performClick()
        onView(isAssignableFrom(EditText::class.java)).check { view, _ ->
            val field = view as EditText
            val flags = (field.rootView.layoutParams as WindowManager.LayoutParams).flags
            assertTrue(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertFalse(field.isSaveEnabled)
            assertNotNull(field.transformationMethod)
            field.setText(token)
        }
        compose.onNodeWithText("USE KEY").performClick()
        compose.runOnIdle {
            assertTrue(draft.value?.replacement == token)
            assertFalse(saved.hasKey)
        }
        compose.onNodeWithText("DELETE KEY").performClick()
        compose.runOnIdle { assertTrue(draft.value?.remove == true && draft.value?.replacement == null) }
    }

    @Test
    fun localLimitShownWithTransportStopped() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val directory = File(compose.activity.noBackupFilesDir, UUID.randomUUID().toString()).apply { mkdirs() }
        // 270k attempts at 10 s span 31.25 days. Keep them inside 32 UTC buckets.
        val time = Instant.parse("2026-07-01T12:00:00Z").toEpochMilli()
        val budget = LiveBudget()
        repeat(LOCAL_LIMIT - 1) { budget.reserve(time - (LOCAL_LIMIT - it) * 10000L, 10000) }
        android.util.AtomicFile(File(directory, "flyitalyadsb.attempts")).replace(budget::write)
        val key = UUID.randomUUID().toString()
        val config = ProviderConfig(Provider.FlyItaly(), PollPolicy(false, 20000, 10000, 500000.0))
        var calls = 0
        val providers = LiveProviders(directory, AircraftHttp { _, _ ->
            calls++
            HttpReply(429, retryAfter = "120")
        }, config) { time }
        val owner = InstrumentSources(scope, { error("unused") }, { GeoPoint(55.0, 37.0) },
            queries = MutableStateFlow(AircraftQuery(55.0, 37.0, 75000.0)), providers = providers) {}
        try {
            owner.configure(ProviderEdit(true, 20, key))
            owner.execute(SourceAction.LaunchLive)
            val activity = compose.activity
            compose.setContent {
                AtmTheme {
                    DiagnosticsScreen("TEST · LOCAL TRANSPORT", 4, NetworkDiagnostics(), SettingsReadHealth.LOADING,
                        SystemUiState(sourceName = "LIVE"), { readDeviceDiagnostics(activity) }, {}, Modifier.safeDrawingPadding(),
                        sourceControls = owner.controls.collectAsState().value.copy(provider = providers.state.collectAsState().value))
                }
            }
            compose.waitUntil(5000) { owner.controls.value.live.providers.last().httpCode == 429 }
            compose.onNodeWithText("LOCAL LIMIT REACHED").assertIsDisplayed()
            compose.onNodeWithText("HTTP 429").assertIsDisplayed()
            compose.onNodeWithText(key, substring = true).assertDoesNotExist()
            assertEquals(1, calls)
            if (InstrumentationRegistry.getArguments().getString("captureLimit") == "true") {
                val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                File(activity.filesDir, "local-limit.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            assertTrue(providers.reserve() > 0)
            assertNull(providers.session())
        } finally {
            owner.execute(SourceAction.Stop)
            scope.cancel()
            ProviderVault(directory, config.provider.id).save(ProviderEdit(false, 20, remove = true))
            directory.deleteRecursively()
        }
        Unit
    }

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
