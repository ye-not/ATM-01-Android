package com.yenot.atm01

import android.graphics.Color
import android.net.ConnectivityManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yenot.atm01.core.designsystem.theme.AtmTheme
import android.widget.Toast
import com.yenot.atm01.core.domain.control.CommandResult
import com.yenot.atm01.core.domain.control.InputAction
import com.yenot.atm01.core.domain.control.InputEvent
import com.yenot.atm01.core.domain.control.InputMappingResult
import com.yenot.atm01.core.domain.control.InputOrigin
import com.yenot.atm01.core.domain.control.RadarInputMapper
import com.yenot.atm01.core.domain.maps.MapTiles
import com.yenot.atm01.data.diagnostics.NetworkDiagnostics
import com.yenot.atm01.data.diagnostics.observeDefaultNetwork
import com.yenot.atm01.data.diagnostics.readDeviceDiagnostics
import com.yenot.atm01.data.settings.DataStoreSettingsRepository
import com.yenot.atm01.ui.main.MainScreenState
import com.yenot.atm01.ui.main.MainScreen
import com.yenot.atm01.ui.main.MainScreenViewModel
import com.yenot.atm01.ui.main.withNetwork
import com.yenot.atm01.ui.diagnostics.DiagnosticsScreen
import com.yenot.atm01.core.domain.replay.ReplayRecording
import com.yenot.atm01.ui.settings.SettingsScreen
import java.time.Instant
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest

open class MainActivity : ComponentActivity() {
    private val viewModel: MainScreenViewModel by viewModels {
        viewModelFactory {
            initializer { createMainScreenModel() }
        }
    }

    internal open val instrumentRepository: com.yenot.atm01.core.domain.settings.SettingsRepository by lazy {
        DataStoreSettingsRepository(applicationContext)
    }

    protected open fun createMainScreenModel(): MainScreenViewModel {
        val recordings = applicationContext.assets
        return MainScreenViewModel(MainScreenState(), instrumentRepository,
            eventContext = applicationContext,
            book = com.yenot.atm01.data.PlaceBook.at(noBackupFilesDir.resolve("places.preferences_pb")),
            locator = com.yenot.atm01.data.DeviceLocation(applicationContext),
            liveEntry = com.yenot.atm01.data.live.liveEntry(),
            providers = com.yenot.atm01.data.live.LiveProviders(applicationContext.noBackupFilesDir,
                clock = com.yenot.atm01.data.live.RetryClock.android(applicationContext)),
            readRecording = { entry ->
                withContext(Dispatchers.IO) {
                    recordings.open(entry.asset).bufferedReader(Charsets.UTF_8).use(ReplayRecording::read)
                }
            }
        )
    }

    protected open val testData: Boolean get() = false
    protected open val mapTiles: MapTiles? by lazy { applicationMaps() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        @Suppress("DEPRECATION")
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val cache = com.yenot.atm01.data.maps.MapProvider.cache(applicationContext)
        viewModel.clearTiles = cache::clear
        viewModel.resizeTiles = cache::resize
        val cacheChecked = mutableStateOf(false)
        lifecycleScope.launch {
            try { viewModel.applyStartupCacheSize() }
            catch (_: java.io.IOException) { Toast.makeText(this@MainActivity, "Map cache unavailable", Toast.LENGTH_SHORT).show() }
            cacheChecked.value = true
        }
        val networkUpdates = observeDefaultNetwork(getSystemService(ConnectivityManager::class.java))
        val readDevice = { readDeviceDiagnostics(this) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.settings.filterNotNull()
                    .map { it.immersiveMode to it.keepScreenOn }
                    .distinctUntilChanged()
                    .collect { (immersive, keepOn) -> applyWindowSettings(immersive, keepOn) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.map { it.radar.followEnabled }.distinctUntilChanged().collectLatest { following ->
                    if (following) while (true) {
                        delay(500)
                        viewModel.updateFollowCenter()
                    }
                }
            }
        }
        setContent {
            AtmTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                val settings = viewModel.settings.collectAsStateWithLifecycle().value
                val editor by viewModel.editor.collectAsStateWithLifecycle()
                val settingsAvailable by viewModel.settingsAvailable.collectAsStateWithLifecycle()
                val settingsHealth by viewModel.settingsHealth.collectAsStateWithLifecycle()
                val provider = viewModel.providers?.state?.collectAsStateWithLifecycle()?.value
                val sourceControls = viewModel.sourceControls.collectAsStateWithLifecycle().value.copy(provider = provider, startup = viewModel.startup.collectAsStateWithLifecycle().value)
                val network by networkUpdates.collectAsStateWithLifecycle(initialValue = NetworkDiagnostics())
                androidx.compose.runtime.LaunchedEffect(network) { viewModel.networkAvailable(network.validated == true) }
                var diagnosticsOpen by rememberSaveable { mutableStateOf(false) }
                com.yenot.atm01.ui.main.EventHost(viewModel) {
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    contentWindowInsets = if (settings?.immersiveMode == false) {
                        WindowInsets.safeDrawing
                    } else {
                        WindowInsets.displayCutout
                    }
                ) { innerPadding ->
                    val contentModifier = Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding)
                    val openEditor = editor
                    val desk = viewModel.events
                    val panel = desk?.panel?.collectAsStateWithLifecycle()?.value
                    if (desk != null && panel != null && settings != null) {
                        com.yenot.atm01.ui.main.EventScreen(desk, panel, state.radar, settings, contentModifier)
                    } else if (openEditor != null) {
                        SettingsScreen(
                            openEditor, settingsAvailable, viewModel::editSettings,
                            viewModel::applySettings, viewModel::closeSettings, contentModifier, provider, state.radar
                        )
                    } else if (diagnosticsOpen) {
                        DiagnosticsScreen(
                            versionName = packageInfo.versionName,
                            versionCode = PackageInfoCompat.getLongVersionCode(packageInfo),
                            network = network,
                            settingsHealth = settingsHealth,
                            system = state.system,
                            readDevice = readDevice,
                            onBack = { diagnosticsOpen = false },
                            modifier = contentModifier,
                            sourceControls = sourceControls.takeIf { viewModel.sourceControlsAvailable },
                            onSourceAction = viewModel::controlSource,
                            onRetryConfirmed = viewModel::confirmRetry,
                            radar = state.radar, readTiles = { mapTiles?.status }
                        )
                    } else if (settings != null) {
                        androidx.compose.runtime.CompositionLocalProvider(
                            com.yenot.atm01.ui.main.LocalMapConnected provides (network.connected == true)
                        ) {
                            MainScreen(
                                state = state.copy(system = state.system.withNetwork(network)),
                                modifier = contentModifier,
                                versionName = packageInfo.versionName,
                                onRadarInput = ::requestRadarInput,
                                onViewport = viewModel::viewport,
                                settings = settings,
                                onSettings = viewModel::openSettings,
                                onDiagnostics = { diagnosticsOpen = true },
                                testData = testData || sourceControls.syntheticLive,
                                motionTime = state.sourceMotionTime ?: viewModel.motionTime,
                                mapTiles = mapTiles.takeIf { settingsAvailable && cacheChecked.value }
                            )
                        }
                    }
                }
                }
            }
        }
    }

    private fun applyWindowSettings(immersive: Boolean, keepOn: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (keepOn) window.addFlags(flag) else window.clearFlags(flag)

        val bars = WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars()
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (immersive) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(bars)
        } else {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller.show(bars)
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.events?.foreground = true
        viewModel.foreground()
    }

    override fun onStop() {
        viewModel.events?.foreground = false
        viewModel.stopLocation()
        super.onStop()
    }

    override fun onPause() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }

    private fun requestRadarInput(controlId: String, action: InputAction) {
        val mapping = RadarInputMapper.map(InputEvent(controlId, InputOrigin.TOUCHSCREEN, action, Instant.now()))
        if (mapping is InputMappingResult.Mapped) {
            lifecycleScope.launch {
                val result = viewModel.dispatch(mapping.request)
                if (result is CommandResult.Rejected && controlId in radarPreferenceControls) {
                    Toast.makeText(this@MainActivity, result.reason, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}


internal val radarPreferenceControls = setOf(
    RadarInputMapper.PLACES, RadarInputMapper.DATA_TAGS, RadarInputMapper.VECTORS, RadarInputMapper.TRAILS,
    RadarInputMapper.FILTERS, RadarInputMapper.ALERTS, RadarInputMapper.MAP
)
