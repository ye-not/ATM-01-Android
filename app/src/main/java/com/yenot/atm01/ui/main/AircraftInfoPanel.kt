package com.yenot.atm01.ui.main

import androidx.annotation.StringRes
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.yenot.atm01.R
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.designsystem.theme.AtmDimensions
import com.yenot.atm01.core.designsystem.theme.AtmTypography
import com.yenot.atm01.core.domain.events.EmergencyCategory
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.model.Aircraft
import java.time.Instant
import kotlinx.coroutines.delay

@Composable
fun AircraftInfoPanel(
    trackedCount: Int?,
    selectedAircraft: Aircraft?,
    modifier: Modifier = Modifier,
    settings: InstrumentSettings = InstrumentSettings(),
    targetLost: Boolean = false,
    emergency: EmergencyCategory? = null
) {
    AircraftInfoPanel(trackedCount, selectedAircraft, modifier, Instant::now, settings, targetLost, emergency)
}

@Composable
internal fun AircraftInfoPanel(
    trackedCount: Int?,
    selectedAircraft: Aircraft?,
    modifier: Modifier,
    currentTime: () -> Instant,
    settings: InstrumentSettings = InstrumentSettings(),
    targetLost: Boolean = false,
    emergency: EmergencyCategory? = null,
    following: Boolean = false,
    onCloseAircraft: (() -> Unit)? = null,
    onFollow: (() -> Unit)? = null
) {
    val locale = LocalConfiguration.current.locales[0]
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val updatedAt = selectedAircraft?.position?.updatedAt
    val now = if (updatedAt == null) {
        Instant.EPOCH
    } else {
        key(selectedAircraft.identity.id, updatedAt, lifecycle, currentTime) {
            val tick by produceState(remember { currentTime() }) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (true) {
                        value = currentTime()
                        delay(1_000)
                    }
                }
            }
            tick
        }
    }
    val values = remember(trackedCount, selectedAircraft, now, locale, settings) {
        formatAircraftInfo(trackedCount, selectedAircraft, now, locale, settings)
    }

    Column(
        modifier = modifier
            .background(AtmColors.Panel)
            .border(AtmDimensions.BorderWidth, AtmColors.Border)
            .verticalScroll(rememberScrollState())
            .padding(AtmDimensions.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceSm)
    ) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(stringResource(R.string.aircraft_panel_title), color = AtmColors.Primary, style = AtmTypography.InstrumentTitle)
            if ((selectedAircraft != null || targetLost) && onCloseAircraft != null)
                androidx.compose.material3.IconButton(onClick = onCloseAircraft,
                    modifier = Modifier.semantics { contentDescription = "Clear aircraft selection" }) {
                    Text("×", color = AtmColors.Primary, style = AtmTypography.InstrumentTitle)
                }
        }
        if (selectedAircraft != null && onFollow != null) {
            androidx.compose.material3.Button(onClick = onFollow, modifier = Modifier.fillMaxWidth(),
                enabled = following || (!targetLost && selectedAircraft.position != null)) {
                Text(if (following) "STOP FOLLOW" else "FOLLOW")
            }
        }
        if (selectedAircraft != null) androidx.compose.foundation.layout.Row {
            EventButton("HISTORY")
            EventButton("WATCHLIST")
            EventButton("SPECIAL")
        }
        if (emergency != null) {
            Text("${emergency.squawk} · ${emergency.label}", color = AtmColors.Warning, style = AtmTypography.InstrumentLabel)
        }
        if (targetLost) Text("TARGET LOST", color = AtmColors.Caution, style = AtmTypography.InstrumentLabel)
        AircraftInfoField(R.string.aircraft_tracked, values.trackedCount)
        HorizontalDivider(color = AtmColors.Border)
        AircraftInfoField(R.string.aircraft_callsign, values.callsign)
        AircraftInfoField(R.string.aircraft_registration, values.registration)
        AircraftInfoField(R.string.aircraft_type, values.aircraftType)
        AircraftInfoField(R.string.aircraft_icao24, values.icao24)
        AircraftInfoField(R.string.aircraft_squawk, values.squawk)
        HorizontalDivider(color = AtmColors.Border)
        val position = selectedAircraft?.position
        if (selectedAircraft?.motion?.onGround == true) AircraftInfoField(R.string.aircraft_baro_altitude,"GND")
        else if (position?.barometricAltitudeMeters == null && position?.geometricAltitudeMeters != null) {
            AircraftInfoField(R.string.aircraft_geo_altitude, com.yenot.atm01.core.domain.units.height(
                null,position.geometricAltitudeMeters,settings.altitudeUnit)?.text() ?: "---")
        } else AircraftInfoField(R.string.aircraft_baro_altitude, values.barometricAltitude)
        AircraftInfoField(R.string.aircraft_ground_speed, values.groundSpeed)
        AircraftInfoField(R.string.aircraft_track, values.track)
        AircraftInfoField(R.string.aircraft_vertical_speed, values.verticalSpeed)
        HorizontalDivider(color = AtmColors.Border)
        AircraftInfoField(R.string.aircraft_departure, values.departure)
        AircraftInfoField(R.string.aircraft_destination, values.destination)
        AircraftInfoField(R.string.aircraft_position_age, selectedAircraft?.providerId?.let { "$it · ${values.positionAge}" } ?: values.positionAge)
    }
}

@Composable
private fun AircraftInfoField(@StringRes label: Int, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceSm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(label),
            modifier = Modifier.weight(1f),
            color = AtmColors.TextSecondary,
            style = AtmTypography.InstrumentLabel
        )
        Text(
            text = value,
            modifier = Modifier.weight(1f),
            color = AtmColors.TextPrimary,
            style = AtmTypography.InstrumentData,
            textAlign = TextAlign.End
        )
    }
}
