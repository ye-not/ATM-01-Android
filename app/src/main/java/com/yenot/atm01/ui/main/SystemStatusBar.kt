package com.yenot.atm01.ui.main

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.yenot.atm01.R
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.designsystem.theme.AtmDimensions
import com.yenot.atm01.core.designsystem.theme.AtmTypography

@Composable
internal fun SystemStatusBar(
    indicators: SystemIndicators,
    versionName: String?,
    modifier: Modifier = Modifier
) {
    FlowRow(
        modifier = modifier.fillMaxWidth().instrumentBar(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceXs)
    ) {
        StatusItem(R.string.status_net, indicators.net)
        StatusItem(R.string.status_hw, indicators.hardware)
        StatusItem(R.string.status_src, indicators.source, indicators.sourceName)
        Text(
            text = stringResource(R.string.status_version, versionName ?: stringResource(R.string.status_unknown)),
            color = AtmColors.TextSecondary,
            style = AtmTypography.Status
        )
    }
}

@Composable
private fun StatusItem(@StringRes label: Int, status: IndicatorStatus, sourceName: String? = null) {
    val prefix = stringResource(label)
    val value = stringResource(status.label)
    Text(
        text = buildAnnotatedString {
            append(prefix)
            append(" ")
            withStyle(SpanStyle(color = status.tone.color)) { append(value) }
            if (sourceName != null) {
                append(" · ")
                append(sourceName)
            }
        },
        color = AtmColors.TextSecondary,
        style = AtmTypography.Status
    )
}

internal fun Modifier.instrumentBar(): Modifier = this
    .background(AtmColors.Panel)
    .border(AtmDimensions.BorderWidth, AtmColors.Border)
    .padding(horizontal = AtmDimensions.SpaceMd, vertical = AtmDimensions.SpaceSm)

internal val IndicatorTone.color
    get() = when (this) {
        IndicatorTone.ACTIVE -> AtmColors.Active
        IndicatorTone.CAUTION -> AtmColors.Caution
        IndicatorTone.WARNING -> AtmColors.Warning
        IndicatorTone.INACTIVE -> AtmColors.TextInactive
    }
