package com.yenot.atm01.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.data.DeviceLocation
import com.yenot.atm01.data.maps.MapCacheSize
import com.yenot.atm01.data.maps.MapProvider
import com.yenot.atm01.ui.main.RadarUiState
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun MapSettings(draft: SettingsDraft, enabled: Boolean, edit: ((SettingsDraft) -> SettingsDraft) -> Unit) {
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    val usage by produceState("CHECKING…", draft.values.cacheMiB) {
        value = withContext(Dispatchers.IO) {
            try { "${MapProvider.cache(context).physical()} bytes" }
            catch (_: java.io.IOException) { "UNAVAILABLE" }
        }
    }
    Section("MAPS  /  ONLINE") {
        Text("OpenFreeMap  ·  © OpenMapTiles  ·  Visible tiles only", color = AtmColors.Primary)
        Text("DISK CACHE · ${MapProvider.planet.version}")
        Text("© OpenStreetMap contributors   ·   ODbL 1.0   ·   openstreetmap.org/copyright")
        Text("Global aviation catalog   ·   OurAirports   ·   Public Domain   ·   2026-12-13")
        HorizontalDivider(color = AtmColors.Border)
        SettingSwitch("NAV airports", draft.values.navAirports, enabled) { on ->
            edit { it.copy(values = it.values.copy(navAirports = on)) }
        }
        SettingSwitch("GEO airports", draft.values.geoAirports, enabled) { on ->
            edit { it.copy(values = it.values.copy(geoAirports = on)) }
        }
        SettingChoice("Tile cache", draft.values.cacheMiB, MapCacheSize.entries.map { it.mib }, enabled,
            { if (it < 1024) "$it MiB" else "${it/1024} GiB" }) { size ->
            edit { it.copy(values = it.values.copy(cacheMiB = size)) }
        }
        Text("Physical size · $usage")
        OutlinedButton(onClick = { confirm = true }, enabled = enabled && !draft.clearCache) {
            Text(if (draft.clearCache) "CLEAR ON APPLY" else "CLEAR CACHE")
        }
        Text("The offline airport catalog is stored separately.", color = AtmColors.TextSecondary)
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Clear ordinary map cache?") },
        text = { Text("APPLY removes cached tiles. CANCEL discards this request.") },
        confirmButton = { TextButton(onClick = {
            edit { it.copy(clearCache = true) }
            confirm = false
        }) { Text("CONFIRM CLEAR") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("KEEP") } })
}

@Composable
internal fun LocationSettings(radar: RadarUiState, draft: SettingsDraft, enabled: Boolean,
                             edit: ((SettingsDraft) -> SettingsDraft) -> Unit) {
    val book = radar.places
    val home = book?.home
    val point = home?.point
    val auto = draft.homeAuto ?: (book?.auto == true)
    val context = LocalContext.current
    val problem = if (auto) DeviceLocation(context).problem() else null
    Section("LOCATION  /  HOME") {
        Text("HOME   ·   ${home?.kind ?: "UNKNOWN"}    " + (point?.let {
            String.format(Locale.US, "%.6f   %.6f", it.latitudeDegrees, it.longitudeDegrees)
        } ?: ""), color = AtmColors.Primary)
        Text(problem ?: radar.homeStatus.ifBlank { "No pending request" }, color =
            if (problem == null) AtmColors.TextSecondary else AtmColors.Caution)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (mode in listOf(true,false)) OutlinedButton(enabled = enabled && book != null, onClick = {
                edit { it.copy(homeAuto = mode,
                    homeLat = if (it.homeAuto == null) point?.latitudeDegrees?.editCoordinate().orEmpty() else it.homeLat,
                    homeLon = if (it.homeAuto == null) point?.longitudeDegrees?.editCoordinate().orEmpty() else it.homeLon) }
            }) { Text(if (mode) "AUTO" else "MANUAL", color = if (auto == mode) AtmColors.Primary else AtmColors.TextSecondary) }
            if (auto) OutlinedButton(enabled = enabled && book != null,
                onClick = { edit { it.copy(homeAuto = true) } }) { Text("REFRESH HOME") }
        }
        if (!auto) {
            fun update(lat: String, lon: String) = edit { it.copy(homeAuto = false, homeLat = lat, homeLon = lon) }
            val lat = if (draft.homeAuto == null) point?.latitudeDegrees?.editCoordinate().orEmpty() else draft.homeLat
            val lon = if (draft.homeAuto == null) point?.longitudeDegrees?.editCoordinate().orEmpty() else draft.homeLon
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    SignedDecimalField("HOME latitude",lat,enabled && book != null,false) { update(it,lon) }
                }
                Column(Modifier.weight(1f)) {
                    SignedDecimalField("HOME longitude",lon,enabled && book != null,false) { update(lat,it) }
                }
            }
            if (draft.homeAuto == false && draft.manualHome == null)
                Text("Enter latitude ±90 and longitude ±180.",color = AtmColors.Caution)
        }
        Text(if (draft.homeAuto == true) "APPLY requests one fix now and at each launch."
            else "HOME is independent of REFERENCE. RESET keeps saved places.", color = AtmColors.TextSecondary)
    }
}
