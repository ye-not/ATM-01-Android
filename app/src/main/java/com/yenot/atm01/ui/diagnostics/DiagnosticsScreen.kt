package com.yenot.atm01.ui.diagnostics

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.designsystem.theme.AtmDimensions
import com.yenot.atm01.core.designsystem.theme.AtmTypography
import com.yenot.atm01.data.diagnostics.DeviceDiagnostics
import com.yenot.atm01.data.diagnostics.NetworkDiagnostics
import com.yenot.atm01.ui.main.ConnectionState
import com.yenot.atm01.ui.main.SystemUiState
import com.yenot.atm01.ui.sources.SourceAction
import com.yenot.atm01.ui.sources.SourceControls
import com.yenot.atm01.ui.sources.SourceControlsState
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val UNKNOWN = "—"

@Composable
internal fun DiagnosticsScreen(
    versionName: String?,
    versionCode: Long,
    network: NetworkDiagnostics,
    settingsHealth: SettingsReadHealth,
    system: SystemUiState,
    readDevice: () -> DeviceDiagnostics,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    sourceControls: SourceControlsState? = null,
    onSourceAction: (SourceAction) -> Unit = {},
    onRetryConfirmed: (String, Int) -> Unit = { _, _ -> },
    radar: com.yenot.atm01.ui.main.RadarUiState? = null,
    readTiles: () -> com.yenot.atm01.core.domain.maps.TileStatus? = { null }
) {
    BackHandler(onBack = onBack)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val device by produceState<DeviceDiagnostics?>(null, lifecycle, readDevice) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = withContext(Dispatchers.IO) { readDevice() }
                delay(1_000)
            }
        }
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val storage by produceState<List<String>?>(null, radar != null) {
        if (radar != null) value = withContext(Dispatchers.IO) {
            val maps = com.yenot.atm01.data.maps.MapProvider
            listOf(
                runCatching { "${if (maps.cache(context).ready) "READY" else "DISABLED"} · ${maps.cache(context).physical()} bytes / ${maps.cache(context).capacity / 1048576} MiB" }.getOrDefault("UNAVAILABLE"),
                runCatching {
                    val counts = com.yenot.atm01.data.AirCatalog(context).counts()
                    "${counts[0]} sites · ${counts[1]} aids"
                }.getOrDefault("UNAVAILABLE")
            )
        }
    }
    val tileStatus = readTiles()
    val localGroups = if (radar == null) emptyList() else {
        val off = radar.mapProfile.name == "OFF"
        val home = radar.places?.home
        val age = home?.measuredAt?.let { ((System.currentTimeMillis() - it)/1000).takeIf { age -> age >= 0 } }
        listOf(
            "MAPS" to listOf(
                "Profile / source" to "${radar.mapProfile} · OpenFreeMap",
                "Disk cache" to "VISIBLE TILES ONLY",
                "Version" to com.yenot.atm01.data.maps.MapProvider.planet.let { it.version + if (it.degraded) " · DEGRADED" else "" },
                "Active requests" to (tileStatus?.requests ?: 0).toString(),
                "Last frame / tiles / errors" to if (off) "OFF · 0 · 0" else if (network.connected != true && tileStatus?.used == 0) "OFFLINE" else
                    (tileStatus?.let { "${it.state} · ${it.used} · ${it.errors}" } ?: UNKNOWN)
            ),
            "OFFLINE DATA" to listOf(
                "Map cache" to (storage?.get(0) ?: "CHECKING"),
                "OurAirports" to (storage?.get(1) ?: "CHECKING")
            ),
            "LOCATION" to listOf(
                "HOME" to (home?.kind?.name ?: UNKNOWN),
                "Provider" to (radar.homeStatus.ifBlank { if (radar.places?.auto == true) "AUTO" else "IDLE" }),
                "Fix age" to (age?.let { "$it s" } ?: "—")
            )
        )
    }
    val groups = localGroups + listOf(
        "APPLICATION" to listOf(
            "Version" to (versionName ?: UNKNOWN),
            "Version code" to versionCode.toString(),
            "Process uptime" to (device?.processElapsedMillis?.let(::formatUptime) ?: UNKNOWN)
        ),
        "DEVICE" to listOf(
            "Manufacturer" to (device?.manufacturer ?: UNKNOWN),
            "Model" to (device?.model ?: UNKNOWN),
            "Android / API" to (device?.let { "${it.androidVersion} / ${it.apiLevel}" } ?: UNKNOWN),
            "Screen resolution" to (device?.let { "${it.screenWidth} × ${it.screenHeight} px" } ?: UNKNOWN),
            "Available / total RAM" to (device?.let { "${formatBytes(it.availableRamBytes)} / ${formatBytes(it.totalRamBytes)}" } ?: UNKNOWN),
            "Free internal storage" to (device?.freeStorageBytes?.let(::formatBytes) ?: UNKNOWN)
        ),
        "NETWORK" to listOf(
            "Default network" to when (network.connected) {
                true -> "CONNECTED"
                false -> "DISCONNECTED"
                null -> "UNKNOWN"
            },
            "Connection type" to (network.transport ?: UNKNOWN),
            "Android internet validation" to when (network.validated) {
                true -> "VALIDATED"
                false -> "NOT VALIDATED"
                null -> "UNKNOWN"
            }
        ),
        "SETTINGS" to settingsDiagnostics(settingsHealth),
        "DATA SOURCE" to sourceDiagnostics(system),
        "HARDWARE" to listOf(
            "ESP32" to if (system.hardware == ConnectionState.UNKNOWN) "NOT IMPLEMENTED" else system.hardware.name
        )
    )
    Column(
        modifier.fillMaxSize().background(AtmColors.Background).padding(AtmDimensions.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceMd)
    ) {
        Text("ATM-01 / DIAGNOSTICS", color = AtmColors.Primary, style = AtmTypography.InstrumentTitle)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val columns = when {
                maxWidth >= 1_080.dp -> 3
                maxWidth >= 720.dp -> 2
                else -> 1
            }
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceMd)
            ) {
                if (sourceControls != null) {
                    if (sourceControls.live.enabled > 0) LivePanel(sourceControls.live, sourceControls.syntheticLive, sourceControls.provider)
                    if (sourceControls.type == com.yenot.atm01.core.domain.datasource.DataSourceType.LIVE && radar != null)
                        com.yenot.atm01.ui.main.TrafficReport(sourceControls.live,radar,onBack)
                    for (channel in listOfNotNull(sourceControls.provider) + sourceControls.provider?.channels.orEmpty()) {
                        if (channel.needsRetryConfirmation) {
                            Text("${channel.name} · Interrupted request. Retry-After unknown. Stop LIVE. " +
                                "Ask the provider to confirm the restriction has expired and the full wait in seconds. " +
                                "Without confirmation leave blocked. The full wait will start again.",
                                color = AtmColors.Caution, style = AtmTypography.Status)
                            if (sourceControls.type == null) androidx.compose.runtime.key(channel.name) {
                                val input = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
                                val seconds = input.value.toIntOrNull()?.takeIf { it > 0 }
                                androidx.compose.material3.OutlinedTextField(
                                    value = input.value,
                                    onValueChange = { if (it.length <= 10 && it.all(Char::isDigit)) input.value = it },
                                    label = { Text("Provider-confirmed wait (seconds)") }, singleLine = true)
                                OutlinedButton(enabled = seconds != null, onClick = {
                                    if (seconds != null) onRetryConfirmed(channel.name, seconds)
                                }) { Text("PROVIDER CONFIRMED EXPIRY · START WAIT") }
                            }
                        }
                    }
                    SourceControls(sourceControls, onSourceAction)
                    if (sourceControls.live.enabled == 0) LivePanel(sourceControls.live, sourceControls.syntheticLive, sourceControls.provider)
                }
                for (row in groups.chunked(columns)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceMd)) {
                        for ((title, values) in row) {
                            DiagnosticsGroup(title, values, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        OutlinedButton(onClick = onBack) { Text("BACK", style = AtmTypography.InstrumentLabel) }
    }
}

@Composable
private fun DiagnosticsGroup(title: String, values: List<Pair<String, String>>, modifier: Modifier) {
    Column(
        modifier.background(AtmColors.Panel).border(AtmDimensions.BorderWidth, AtmColors.Border)
            .padding(AtmDimensions.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceSm)
    ) {
        Text(title, color = AtmColors.Primary, style = AtmTypography.InstrumentTitle)
        for ((label, value) in values) {
            Column {
                Text(label, color = AtmColors.TextSecondary, style = AtmTypography.InstrumentLabel)
                Text(value, color = AtmColors.TextPrimary, style = AtmTypography.InstrumentData)
            }
        }
    }
}

internal fun settingsDiagnostics(health: SettingsReadHealth): List<Pair<String, String>> {
    val available = health == SettingsReadHealth.READY || health == SettingsReadHealth.RECOVERED
    val temporary = health == SettingsReadHealth.RETRYING_WITH_DEFAULTS
    return listOf(
        "Persistent storage (read)" to when {
            available -> "AVAILABLE"
            health == SettingsReadHealth.LOADING -> "LOADING"
            else -> "UNAVAILABLE"
        },
        "Temporary configuration" to when {
            temporary -> "DEFAULTS IN USE"
            health == SettingsReadHealth.LOADING -> UNKNOWN
            else -> "NO"
        },
        "Read recovery" to when (health) {
            SettingsReadHealth.LOADING -> "WAITING FOR FIRST READ"
            SettingsReadHealth.RETRYING_WITH_DEFAULTS -> "RETRYING"
            SettingsReadHealth.RETRYING_WITH_LAST_KNOWN -> "RETRYING · LAST KNOWN SETTINGS"
            SettingsReadHealth.RECOVERED -> "RECOVERED"
            SettingsReadHealth.READY -> "NOT REQUIRED"
        }
    )
}

internal fun sourceDiagnostics(system: SystemUiState): List<Pair<String, String>> {
    val status = system.sourceStatus
    return listOf(
        "Current source" to (system.sourceName ?: if (status == null) "NOT CONFIGURED" else UNKNOWN),
        "Source state" to (status?.state?.name ?: "NOT CONFIGURED"),
        "Last successful retrieval" to (status?.lastSuccessAt?.toString() ?: UNKNOWN),
        "Last error" to (status?.lastError?.let { "${it.type.name} · ${it.occurredAt}" } ?: UNKNOWN),
        "Consecutive errors" to (status?.consecutiveFailures?.toString() ?: UNKNOWN),
        "Response time" to (status?.lastResponseTimeMillis?.let { "$it ms" } ?: UNKNOWN)
    )
}

internal fun formatUptime(milliseconds: Long): String {
    val seconds = milliseconds / 1_000
    return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
}

private fun formatBytes(bytes: Long): String = String.format(Locale.ROOT, "%.2f GiB", bytes / 1_073_741_824.0)
