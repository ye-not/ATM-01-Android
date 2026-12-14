package com.yenot.atm01.ui.sources

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.designsystem.theme.AtmDimensions
import com.yenot.atm01.core.designsystem.theme.AtmTypography
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.replay.ReplayState
import com.yenot.atm01.core.domain.simulator.SimulatorScenario
import java.util.Locale
import kotlin.math.roundToLong

private val counts = listOf(1, 6, 25, 50, 100, 250, 500, 1000)
private val speeds = listOf(0.25, 0.5, 1.0, 2.0, 4.0, 8.0)

@Composable
internal fun SourceControls(state: SourceControlsState, onAction: (SourceAction) -> Unit) {
    var replaySelected by rememberSaveable { mutableStateOf(state.type == DataSourceType.REPLAY) }
    var scenario by rememberSaveable { mutableStateOf(state.scenario) }
    var count by rememberSaveable { mutableStateOf(state.targetCount) }
    var recording by rememberSaveable { mutableStateOf(BuiltInRecording.SYNTHETIC_DEMO) }
    Column(
        Modifier.fillMaxWidth().background(AtmColors.Panel).border(AtmDimensions.BorderWidth, AtmColors.Border)
            .padding(AtmDimensions.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceSm)
    ) {
        Text("SOURCE CONTROL", color = AtmColors.Primary, style = AtmTypography.InstrumentTitle)
        Text(
            if (state.syntheticLive) "LIVE · TEST DATA" else if (state.type == DataSourceType.LIVE) "LIVE"
            else state.type?.let { "${it.name} · ${state.playback.name}" } ?: "STANDBY",
            color = if (state.type == null) AtmColors.TextSecondary else AtmColors.Caution,
            style = AtmTypography.InstrumentLabel
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceSm)) {
            SourceChoice("MODE", if (replaySelected) "REPLAY" else "SIMULATOR", listOf(false, true),
                { if (it) "REPLAY" else "SIMULATOR" }) { replaySelected = it }
            if (replaySelected) {
                SourceChoice("RECORDING", recording.label, BuiltInRecording.entries, { it.label }) { recording = it }
            } else {
                SourceChoice("SCENARIO", scenario.label, SimulatorScenario.entries, { it.label }) {
                    scenario = it
                    count = if (it == SimulatorScenario.DENSE_TRAFFIC) 100 else 6
                }
                SourceChoice("TARGETS", count.toString(), counts, Int::toString) { count = it }
            }
            SourceChoice("SPEED", speedLabel(state.speed), speeds, ::speedLabel) { onAction(SourceAction.Speed(it)) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceSm)) {
            if (replaySelected) {
                SourceButton("START REPLAY") { onAction(SourceAction.StartReplay(recording)) }
            } else {
                SourceButton("START SIMULATOR") { onAction(SourceAction.StartSimulator(scenario, count)) }
            }
            SourceButton("START LIVE", enabled = state.provider != null && state.provider.reason == null && state.type != DataSourceType.LIVE) {
                onAction(SourceAction.LaunchLive)
            }
            state.liveButton?.let { label ->
                SourceButton(label, enabled = state.type != DataSourceType.LIVE) { onAction(SourceAction.Auxiliary) }
            }
            if (state.type != null || state.startup.startsWith("WAIT")) {
                SourceButton("STOP") { onAction(SourceAction.Stop) }
            }
            if (state.type != null && state.type != DataSourceType.LIVE) {
                if (state.playback == ReplayState.PAUSED || state.playback == ReplayState.STOPPED) {
                    SourceButton("RESUME") { onAction(SourceAction.Resume) }
                } else if (state.playback == ReplayState.PLAYING) {
                    SourceButton("PAUSE") { onAction(SourceAction.Pause) }
                }
                SourceButton(if (state.type == DataSourceType.REPLAY) "RESTART" else "RESET") {
                    onAction(SourceAction.Reset)
                }
            }
        }
        val duration = state.durationMillis
        if (state.type == DataSourceType.REPLAY && duration != null) {
            ReplayPosition(state.positionMillis, duration) { onAction(SourceAction.Seek(it)) }
        } else if (state.type == DataSourceType.SIMULATOR) {
            Text(
                positionLabel(state.positionMillis), Modifier.testTag("simulator-position"),
                color = AtmColors.TextPrimary, style = AtmTypography.InstrumentData
            )
        }
        if (state.type != DataSourceType.LIVE) state.provider?.reason?.let {
            Text("LIVE OFF · $it   /   SETTINGS → DATA SOURCES", color = AtmColors.Caution, style = AtmTypography.InstrumentLabel)
        }
        if (state.type == null) Text("AUTO LIVE · " + state.startup, color = AtmColors.TextSecondary)
        state.error?.let { Text(it, color = AtmColors.Warning, style = AtmTypography.InstrumentLabel) }
    }
}

@Composable
private fun ReplayPosition(position: Long, duration: Long, seek: (Long) -> Unit) {
    var chosen by remember(duration) { mutableStateOf<Long?>(null) }
    Text(
        "${positionLabel(position)} / ${positionLabel(duration)}",
        Modifier.testTag("replay-position"),
        color = AtmColors.TextPrimary,
        style = AtmTypography.InstrumentData
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceSm)) {
        Slider(
            value = (chosen ?: position).toFloat(),
            valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
            enabled = duration > 0,
            onValueChange = { chosen = it.roundToLong() },
            modifier = Modifier.fillMaxWidth(0.65f).testTag("replay-seek")
        )
        val preview = chosen
        SourceButton(if (preview == null) "SEEK" else "SEEK ${positionLabel(preview)}", enabled = preview != null) {
            preview?.let(seek)
            chosen = null
        }
    }
}

@Composable
private fun <T> SourceChoice(
    label: String, current: String, options: List<T>, format: (T) -> String, choose: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SourceButton("$label · $current") { expanded = true }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(format(option), style = AtmTypography.InstrumentLabel) },
                    onClick = {
                        expanded = false
                        choose(option)
                    })
            }
        }
    }
}

@Composable
private fun SourceButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled) {
        Text(label, style = AtmTypography.InstrumentLabel)
    }
}

private val SimulatorScenario.label: String get() = name.replace('_', ' ')
private fun speedLabel(speed: Double) = "${speed.toString().removeSuffix(".0")}×"
private fun positionLabel(millis: Long) =
    String.format(Locale.ROOT, "%02d:%02d.%01d", millis / 60_000, millis / 1_000 % 60, millis / 100 % 10)
