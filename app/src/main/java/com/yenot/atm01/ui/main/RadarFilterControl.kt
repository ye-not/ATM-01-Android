package com.yenot.atm01.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import com.yenot.atm01.core.domain.control.ControlCommand.Radar.ClearFilter
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.designsystem.theme.AtmDimensions
import com.yenot.atm01.core.designsystem.theme.AtmTypography
import com.yenot.atm01.core.domain.control.InputAction
import com.yenot.atm01.core.domain.control.RadarInputMapper
import com.yenot.atm01.core.domain.radar.RadarFilters
import com.yenot.atm01.core.domain.settings.AltitudeUnit
import java.math.BigDecimal
import java.math.MathContext

@Composable
internal fun RadarFilterControl(
    filters: RadarFilters,
    unit: AltitudeUnit,
    sendInput: ((String, InputAction) -> Unit)?
) {
    var open by rememberSaveable { mutableStateOf(false) }
    RadarZoomButton("FILTER", "Radar filters", sendInput != null) { open = true }
    fun clear(filter: ClearFilter) {
        sendInput?.invoke(RadarInputMapper.FILTERS, InputAction.ClearFilter(filter))
    }
    if (!filters.showAirborne) RadarZoomButton("AIRBORNE HIDDEN ×", "Show airborne targets", sendInput != null) {
        clear(ClearFilter.AIRBORNE)
    }
    if (!filters.showGround) RadarZoomButton("GND HIDDEN ×","Show ground targets",sendInput != null) {
        clear(ClearFilter.GROUND)
    }
    filters.minimumAltitudeMeters?.let { min ->
        RadarZoomButton("MIN ${altitudeText(min,unit)} ${unit.name} ×","Clear minimum altitude",sendInput != null) {
            clear(ClearFilter.MINIMUM)
        }
    }
    filters.maximumAltitudeMeters?.let { max ->
        RadarZoomButton("MAX ${altitudeText(max,unit)} ${unit.name} ×","Clear maximum altitude",sendInput != null) {
            clear(ClearFilter.MAXIMUM)
        }
    }
    if (open && sendInput != null) {
        RadarFilterDialog(filters, unit, onDismiss = { open = false }) {
            sendInput(RadarInputMapper.FILTERS, InputAction.SetFilters(it))
            open = false
        }
    }
}

@Composable
private fun CategoryButton(name: String, on: Boolean, modifier: Modifier, change: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(5.dp)
    Box(
        modifier.heightIn(min = AtmDimensions.MinimumTouchTarget)
            .clip(shape)
            .background(if (on) AtmColors.Primary else AtmColors.Panel)
            .border(1.dp, if (on) AtmColors.Primary else AtmColors.TextSecondary, shape)
            .toggleable(on, role = Role.Switch, onValueChange = change),
        contentAlignment = Alignment.Center
    ) {
        Text("$name  ${if (on) "ON" else "OFF"}",
            color = if (on) AtmColors.RadarBackground else AtmColors.TextPrimary,
            style = AtmTypography.InstrumentLabel)
    }
}

@Composable
private fun RadarFilterDialog(
    filters: RadarFilters,
    unit: AltitudeUnit,
    onDismiss: () -> Unit,
    onApply: (RadarFilters) -> Unit
) {
    val initialMin = filters.minimumAltitudeMeters?.let { altitudeText(it, unit) }.orEmpty()
    val initialMax = filters.maximumAltitudeMeters?.let { altitudeText(it, unit) }.orEmpty()
    var showAirborne by rememberSaveable { mutableStateOf(filters.showAirborne) }
    var showGround by rememberSaveable { mutableStateOf(filters.showGround) }
    var minimum by rememberSaveable(unit) { mutableStateOf(initialMin) }
    var maximum by rememberSaveable(unit) { mutableStateOf(initialMax) }
    val minMeters = readAltitude(minimum, filters.minimumAltitudeMeters, unit)
    val maxMeters = readAltitude(maximum, filters.maximumAltitudeMeters, unit)
    val draft = RadarFilters(showGround, minMeters, maxMeters, showAirborne)
    val invalidMin = minimum.isNotBlank() && minMeters == null
    val invalidMax = maximum.isNotBlank() && maxMeters == null

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AtmColors.Panel,
        title = { Text("RADAR FILTERS", style = AtmTypography.InstrumentValue) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceXs)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceSm)) {
                    CategoryButton("AIRBORNE", showAirborne, Modifier.weight(1f)) { showAirborne = it }
                    CategoryButton("GROUND", showGround, Modifier.weight(1f)) { showGround = it }
                }
                OutlinedTextField(
                    value = minimum,
                    onValueChange = { minimum = it },
                    label = { Text("Minimum altitude (${unit.name})") },
                    isError = invalidMin || !draft.isValid,
                    singleLine = true
                )
                OutlinedTextField(
                    value = maximum,
                    onValueChange = { maximum = it },
                    label = { Text("Maximum altitude (${unit.name})") },
                    isError = invalidMax || !draft.isValid,
                    singleLine = true
                )
                Text(
                    when {
                        invalidMin || invalidMax -> "Enter a finite altitude."
                        !draft.isValid -> "Minimum must not exceed maximum."
                        else -> "Leave either limit blank to disable it."
                    },
                    color = if (invalidMin || invalidMax || !draft.isValid) AtmColors.Warning else AtmColors.TextSecondary,
                    style = AtmTypography.Status
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(draft) }, enabled = !invalidMin && !invalidMax && draft.isValid) {
                Text("APPLY")
            }
        },
        dismissButton = {
            TextButton(onClick = { onApply(RadarFilters()) }) { Text("CLEAR ALL") }
            TextButton(onClick = onDismiss) { Text("CANCEL") }
        }
    )
}

internal fun readAltitude(text: String, savedMeters: Double?, unit: AltitudeUnit): Double? =
    if (text == savedMeters?.let { altitudeText(it, unit) }.orEmpty()) savedMeters else parseAltitude(text, unit)

internal fun parseAltitude(text: String, unit: AltitudeUnit): Double? =
    text.trim().replace(',', '.').toDoubleOrNull()
        ?.let { altitudeMeters(it, unit) }?.takeIf { it.isFinite() }

internal fun altitudeText(meters: Double, unit: AltitudeUnit): String {
    val value = BigDecimal.valueOf(meters)
    val display = if (unit.filterUnit == AltitudeUnit.FT) {
        value.divide(BigDecimal.valueOf(altitudeMeters(1.0, unit)), MathContext.DECIMAL128)
    } else value
    val rounded = display.round(MathContext(12)).stripTrailingZeros()
    return if (rounded.abs() in BigDecimal("0.001")..BigDecimal("999999999") || rounded.signum() == 0) {
        rounded.toPlainString()
    } else rounded.toString()
}

internal fun filterStatus(filters: RadarFilters, unit: AltitudeUnit): String = buildString {
    append("FILTER ACTIVE")
    if (!filters.showAirborne) append(" · AIRBORNE HIDDEN")
    if (!filters.showGround) append(" · GROUND HIDDEN")
    filters.minimumAltitudeMeters?.let { append(" · MIN ${altitudeText(it, unit)} ${unit.name}") }
    filters.maximumAltitudeMeters?.let { append(" · MAX ${altitudeText(it, unit)} ${unit.name}") }
}
