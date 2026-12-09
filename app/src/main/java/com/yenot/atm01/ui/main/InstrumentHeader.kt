package com.yenot.atm01.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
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
internal fun InstrumentHeader(source: IndicatorStatus, modifier: Modifier = Modifier) {
    FlowRow(
        modifier = modifier.fillMaxWidth().instrumentBar(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceXs)
    ) {
        Text(stringResource(R.string.app_name), color = AtmColors.Primary, style = AtmTypography.InstrumentTitle)
        Text(stringResource(source.label), color = source.tone.color, style = AtmTypography.InstrumentTitle)
        UtcClock()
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
