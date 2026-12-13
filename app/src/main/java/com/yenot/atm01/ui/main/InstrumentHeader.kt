package com.yenot.atm01.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.yenot.atm01.R
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.designsystem.theme.AtmDimensions
import com.yenot.atm01.core.designsystem.theme.AtmTypography
import java.time.Instant
import kotlinx.coroutines.delay

@Composable
internal fun InstrumentHeader(
    source: IndicatorStatus,
    modifier: Modifier = Modifier,
    onSettings: (() -> Unit)? = null,
    onDiagnostics: (() -> Unit)? = null,
    credit: Boolean = false
) {
    FlowRow(
        modifier = modifier.fillMaxWidth().instrumentBar(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceXs),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        Text(stringResource(R.string.app_name), color = AtmColors.Primary, style = AtmTypography.InstrumentTitle)
        Text(stringResource(source.label), color = source.tone.color, style = AtmTypography.InstrumentTitle)
        UtcClock()
        EventButton("EVENTS")
        if (credit) com.yenot.atm01.ui.settings.FlightCredit()
        if (onSettings != null || onDiagnostics != null) {
            Row {
                if (onSettings != null) {
                    TextButton(onClick = onSettings) { Text("SETTINGS", style = AtmTypography.InstrumentLabel) }
                }
                if (onDiagnostics != null) {
                    TextButton(onClick = onDiagnostics) { Text("DIAG", style = AtmTypography.InstrumentLabel) }
                }
            }
        }
    }
}

@Composable
private fun UtcClock() {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(Instant.now(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val tick = Instant.now()
                value = tick
                delay(1_000 - tick.nano / 1_000_000L)
            }
        }
    }
    Text(formatUtcClock(now), color = AtmColors.TextPrimary, style = AtmTypography.InstrumentTitle)
}
