package com.yenot.atm01.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.remember
import com.yenot.atm01.data.live.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.designsystem.theme.AtmDimensions
import com.yenot.atm01.core.designsystem.theme.AtmTypography
import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.radar.AlertRadius
import com.yenot.atm01.core.domain.radar.RadarTrailMode
import com.yenot.atm01.core.domain.radar.RadarVectorMode
import com.yenot.atm01.core.domain.settings.RadarPreferences
import com.yenot.atm01.core.domain.settings.AltitudeUnit
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.SpeedUnit
import com.yenot.atm01.core.domain.settings.VerticalSpeedUnit
import com.yenot.atm01.ui.main.formatRadarDistance
import java.util.Locale

@Composable
internal fun SettingsScreen(
    editor: SettingsEditorState,
    available: Boolean,
    onEdit: ((SettingsDraft) -> SettingsDraft) -> Unit,
    onApply: (ProviderEdit?) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    provider: ProviderSetting? = null,
    radar: com.yenot.atm01.ui.main.RadarUiState? = null
) {
    var edit by remember { mutableStateOf<ProviderEdit?>(null) }
    val draft = editor.draft
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var section by rememberSaveable { mutableStateOf("RADAR") }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { onApply(edit) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var confirmReset by rememberSaveable { mutableStateOf(false) }

    BackHandler { if (!editor.saving) onClose() }

    Column(
        modifier = modifier.fillMaxSize().background(AtmColors.Background).imePadding()
            .padding(AtmDimensions.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceMd)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("ATM-01 / SETTINGS", Modifier.weight(1f), color = AtmColors.Primary, style = AtmTypography.InstrumentTitle)
            Text(section, color = AtmColors.Primary, style = AtmTypography.InstrumentTitle)
        }
        if (!available) {
            Text(
                "Settings storage is unavailable. Waiting to reconnect.",
                color = AtmColors.Caution, style = AtmTypography.Status
            )
        }
        Row(Modifier.weight(1f).fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.width(180.dp).verticalScroll(rememberScrollState())) {
                for (name in listOf("RADAR","MAPS","LOCATION","DATA SOURCES","EVENTS","SPECIAL",
                    "WATCHLIST","HISTORY","SOUND","UNITS","SYSTEM")) {
                    TextButton(onClick = {
                        focus.clearFocus()
                        keyboard?.hide()
                        section = name
                    },enabled = !editor.saving, modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
                        .testTag("settings-$name").background(if (name == section) AtmColors.Primary else AtmColors.Panel)) {
                        Text(name, color = if (section == name) AtmColors.Background else AtmColors.TextSecondary)
                    }
                }
            }
            if (draft != null) androidx.compose.runtime.key(section) {
                val enabled = !editor.saving
                if (section in listOf("SPECIAL","WATCHLIST","SOUND")) {
                    val options = draft.rulesDraft ?: com.yenot.atm01.ui.main.LocalEventDesk.current?.options?.collectAsState()?.value
                    if (options == null) Text("Event settings unavailable")
                    else Column(Modifier.weight(1f)) {
                        Text("Edit draft · APPLY saves changes · CANCEL discards", color = AtmColors.Caution)
                        com.yenot.atm01.ui.main.Rules(section,options,null,{ command ->
                            if (enabled && command is com.yenot.atm01.core.domain.control.ControlCommand.Radar.EventPreferences)
                                onEdit { it.copy(rulesDraft = command.value) }
                        }, draft = true)
                    }
                } else Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (section) {
                        "RADAR" -> { RadarConfiguration(draft,enabled,onEdit); RadarPresentation(draft,enabled,onEdit) }
                        "UNITS" -> DisplayUnits(draft,enabled,onEdit)
                        "MAPS" -> MapSettings(draft,enabled,onEdit)
                        "LOCATION" -> if (radar != null) LocationSettings(radar,draft,enabled,onEdit)
                        "SYSTEM" -> SystemSettings(draft,enabled,onEdit)
                        "DATA SOURCES" -> {
                            SettingSwitch("AUTO START LIVE", draft.values.autoLive, enabled) { on ->
                                onEdit { it.copy(values = it.values.copy(autoLive = on)) }
                            }
                            if (provider != null) DataSources(provider,edit,enabled) { edit = it }
                        }
                        "HISTORY" -> DataStorage(draft,enabled,onEdit)
                        "EVENTS" -> Section("LOCAL EMERGENCY") {
                            SettingChoice("Local alerts",draft.values.radar.alertRadius,AlertRadius.entries,enabled,{ it.label }) { radius ->
                                onEdit { it.copy(values = it.values.copy(radar = it.values.radar.copy(alertRadius = radius))) }
                            }
                            Text("Radius from REFERENCE · OFF mutes local alerts, markings and journal stay active.")
                            Text("GLOBAL EMERGENCY · UNAVAILABLE — no approved feed")
                            Text("SIM / REPLAY · 90 days · SYSTEM 7 days · LIVE memory only")
                        }
                    }
                }
            }
        }
        editor.saveError?.let { Text(it, color = AtmColors.Warning, style = AtmTypography.Status) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceSm)) {
            Button(
                onClick = {
                    focus.clearFocus()
                    keyboard?.hide()
                    if (draft?.homeAuto == true && context.checkSelfPermission(
                            android.Manifest.permission.ACCESS_COARSE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        permission.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION,
                            android.Manifest.permission.ACCESS_COARSE_LOCATION))
                    } else onApply(edit)
                },
                enabled = available && draft != null && !editor.saving &&
                    (draft.homeAuto != false || draft.manualHome != null) &&
                    draft.coordinateError == null && draft.historyError == null && draft.altitudeError == null
            ) {
                Text(if (editor.saving) "SAVING…" else "APPLY", style = AtmTypography.InstrumentLabel)
            }
            OutlinedButton(onClick = onClose, enabled = !editor.saving) {
                Text("CANCEL", style = AtmTypography.InstrumentLabel)
            }
            OutlinedButton(onClick = { confirmReset = true }, enabled = draft != null && !editor.saving) {
                Text("RESET DEFAULTS", style = AtmTypography.InstrumentLabel)
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset to defaults?") },
            text = { Text("This changes the draft. Select APPLY to save the defaults.") },
            confirmButton = {
                TextButton(onClick = {
                    if (provider != null) edit = ProviderEdit(false, 15, public = PublicOptions())
                    onEdit { SettingsDraft(InstrumentSettings(), resetRange = true) }
                    confirmReset = false
                }) { Text("RESET") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("KEEP EDITING") } }
        )
    }
}

@Composable
private fun RadarConfiguration(draft: SettingsDraft, enabled: Boolean, onEdit: ((SettingsDraft) -> SettingsDraft) -> Unit) {
    Section("RADAR CONFIGURATION") {
        SignedDecimalField("Latitude", draft.latitude, enabled, draft.coordinateError != null) { value ->
            onEdit { it.copy(latitude = value) }
        }
        SignedDecimalField("Longitude", draft.longitude, enabled, draft.coordinateError != null) { value ->
            onEdit { it.copy(longitude = value) }
        }
        draft.coordinateError?.let { Text(it, color = AtmColors.Warning, style = AtmTypography.Status) }
        Text("Startup range · last radar range")
    }
}

@Composable
private fun RadarPresentation(draft: SettingsDraft, enabled: Boolean, onEdit: ((SettingsDraft) -> SettingsDraft) -> Unit) {
    val radar = draft.values.radar
    val unit = draft.values.altitudeUnit.filterUnit
    fun editRadar(change: RadarPreferences.() -> RadarPreferences) {
        onEdit { it.copy(values = it.values.copy(radar = it.values.radar.change())) }
    }
    Section("RADAR DISPLAY") {
        SettingChoice("Aircraft tags", radar.dataTagMode, DataTagMode.entries, enabled, { it.name }) { mode ->
            editRadar { copy(dataTagMode = mode) }
        }
        SettingChoice("Aircraft vectors", radar.vectorMode, RadarVectorMode.entries, enabled, { it.label }) { mode ->
            editRadar { copy(vectorMode = mode) }
        }
        SettingChoice("Aircraft trails", radar.trailMode, RadarTrailMode.entries, enabled, { it.label }) { mode ->
            editRadar { copy(trailMode = mode) }
        }
        SettingChoice("Alert radius", radar.alertRadius, AlertRadius.entries, enabled, { it.label }) { radius ->
            editRadar { copy(alertRadius = radius) }
        }
        SettingSwitch("Show ground targets", radar.filters.showGround, enabled) { show ->
            editRadar { copy(filters = filters.copy(showGround = show)) }
        }
        SignedDecimalField("Minimum altitude (${unit.name})", draft.minimumAltitude, enabled, draft.altitudeError != null) { value ->
            onEdit { it.copy(minimumAltitude = value) }
        }
        SignedDecimalField("Maximum altitude (${unit.name})", draft.maximumAltitude, enabled, draft.altitudeError != null) { value ->
            onEdit { it.copy(maximumAltitude = value) }
        }
        Text(draft.altitudeError ?: "Leave either limit blank to disable it.",
            color = if (draft.altitudeError == null) AtmColors.TextSecondary else AtmColors.Warning,
            style = AtmTypography.Status)
    }
}

@Composable
private fun DisplayUnits(draft: SettingsDraft, enabled: Boolean, onEdit: ((SettingsDraft) -> SettingsDraft) -> Unit) {
    Section("DISPLAY UNITS") {
        SettingChoice("Distance", draft.values.distanceUnit, DistanceUnit.entries, enabled, { it.name }) { value ->
            onEdit {
                it.copy(values = it.values.copy(
                    distanceUnit = value,
                    initialRangeMeters = RadarRanges.closestMeters(it.values.initialRangeMeters, value)
                ))
            }
        }
        SettingChoice("Altitude", draft.values.altitudeUnit, AltitudeUnit.entries, enabled, { it.name }) { value ->
            onEdit { it.withAltitudeUnit(value) }
        }
        SettingChoice("Speed", draft.values.speedUnit, SpeedUnit.entries, enabled, { it.name }) { value ->
            onEdit { it.copy(values = it.values.copy(speedUnit = value)) }
        }
        SettingChoice("Vertical speed", draft.values.verticalSpeedUnit, VerticalSpeedUnit.entries, enabled, { it.name }) { value ->
            onEdit { it.copy(values = it.values.copy(verticalSpeedUnit = value)) }
        }
    }
}

@Composable
private fun SystemSettings(draft: SettingsDraft, enabled: Boolean, onEdit: ((SettingsDraft) -> SettingsDraft) -> Unit) {
    Section("SYSTEM") {
        SettingSwitch("Fullscreen", draft.values.immersiveMode, enabled) { value ->
            onEdit { it.copy(values = it.values.copy(immersiveMode = value)) }
        }
        SettingSwitch("Vector animation", draft.values.vectorAnimation, enabled) { value ->
            onEdit { it.copy(values = it.values.copy(vectorAnimation = value)) }
        }
        SettingSwitch("Keep screen on", draft.values.keepScreenOn, enabled) { value ->
            onEdit { it.copy(values = it.values.copy(keepScreenOn = value)) }
        }
    }
}

@Composable
private fun DataStorage(draft: SettingsDraft, enabled: Boolean, onEdit: ((SettingsDraft) -> SettingsDraft) -> Unit) {
    Section("DATA STORAGE") {
        Row {
            for (days in listOf("1","3","7","14","30")) TextButton(enabled = enabled,
                onClick = { onEdit { it.copy(historyDays = days) } }) { Text("$days d") }
        }
        OutlinedTextField(
            value = draft.historyDays,
            onValueChange = { value -> onEdit { it.copy(historyDays = value) } },
            label = { Text("History retention (days)") },
            supportingText = draft.historyError?.let { message -> { Text(message) } },
            isError = draft.historyError != null,
            enabled = enabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Text("SIM / REPLAY · 256 MiB maximum · oldest samples expire first", color = AtmColors.TextSecondary, style = AtmTypography.Status)
    }
}

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(AtmColors.Panel)
            .border(AtmDimensions.BorderWidth, AtmColors.Border).padding(AtmDimensions.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceXs)
    ) {
        Text(title, color = AtmColors.Primary, style = AtmTypography.InstrumentTitle)
        content()
    }
}

@Composable
internal fun SignedDecimalField(name: String, value: String, enabled: Boolean, invalid: Boolean, onChange: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = value, onValueChange = onChange, label = { Text(name) },
            enabled = enabled, isError = invalid, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f)
        )
        OutlinedButton(
            onClick = {
                val input = value.trim()
                onChange(if (input.startsWith("-")) input.drop(1) else "-" + input.removePrefix("+"))
            },
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = "Change $name sign" }
        ) { Text("±") }
    }
}

@Composable
internal fun <T> SettingChoice(
    name: String, value: T, options: List<T>, enabled: Boolean, label: (T) -> String, onChange: (T) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), style = AtmTypography.InstrumentData)
        Box {
            OutlinedButton(
                onClick = { expanded = true }, enabled = enabled,
                modifier = Modifier.semantics { contentDescription = "$name: ${label(value)}" }
            ) { Text(label(value), style = AtmTypography.InstrumentLabel) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                for (option in options) {
                    DropdownMenuItem(
                        text = { Text(label(option), style = AtmTypography.InstrumentData) },
                        onClick = { onChange(option); expanded = false }
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingSwitch(name: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(name, Modifier.weight(1f), style = AtmTypography.InstrumentData)
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
