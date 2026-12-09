package com.yenot.atm01.ui.main

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import com.yenot.atm01.R
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.designsystem.theme.AtmDimensions
import com.yenot.atm01.core.designsystem.theme.AtmTheme
import com.yenot.atm01.core.designsystem.theme.AtmTypography
import com.yenot.atm01.core.domain.control.METERS_PER_NAUTICAL_MILE
import java.text.NumberFormat

private const val RING_COUNT = 4
private const val OUTER_RADIUS_FRACTION = 0.40f
private const val CARDINAL_OFFSET_FRACTION = 0.46f
private const val DIAGONAL_COMPONENT = 0.7071068f

@Composable
fun RadarDisplay(
    state: RadarUiState,
    modifier: Modifier = Modifier,
    onZoom: ((Int) -> Unit)? = null
) {
    val locale = LocalConfiguration.current.locales[0]
    val ranges = remember(state.rangeMeters, locale) {
        val formatter = NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = 2
            isGroupingUsed = false
        }
        val radiusNm = state.rangeMeters / METERS_PER_NAUTICAL_MILE
        (1..RING_COUNT).map { ring -> formatter.format(radiusNm * ring / RING_COUNT) }
    }

    Column(
        modifier = modifier
            .padding(AtmDimensions.SpaceMd)
            .background(AtmColors.RadarBackground)
            .border(AtmDimensions.BorderWidth, AtmColors.Border)
            .padding(AtmDimensions.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(AtmDimensions.SpaceXs)
    ) {
        Column {
            Text(
                text = stringResource(R.string.radar_range),
                color = AtmColors.TextSecondary,
                style = AtmTypography.InstrumentLabel
            )
            Text(
                text = stringResource(R.string.radar_range_nm, ranges.last()),
                color = AtmColors.Primary,
                style = AtmTypography.InstrumentValue
            )
            Row {
                RadarZoomButton(
                    symbol = "+",
                    description = stringResource(R.string.radar_zoom_in),
                    enabled = onZoom != null && state.canZoomIn,
                    onClick = { onZoom?.invoke(1) }
                )
                RadarZoomButton(
                    symbol = "−",
                    description = stringResource(R.string.radar_zoom_out),
                    enabled = onZoom != null && state.canZoomOut,
                    onClick = { onZoom?.invoke(-1) }
                )
            }
        }

        RadarScope(ranges, Modifier.weight(1f).fillMaxWidth())
    }
}

@Composable
private fun RadarZoomButton(symbol: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(AtmDimensions.MinimumTouchTarget)
            .semantics { contentDescription = description }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(AtmDimensions.SpaceXs)
            .background(AtmColors.Panel)
            .border(AtmDimensions.BorderWidth, AtmColors.Border),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = symbol,
            modifier = Modifier.clearAndSetSemantics {},
            color = if (enabled) AtmColors.Primary else AtmColors.TextInactive,
            style = AtmTypography.InstrumentValue
        )
    }
}

@Composable
private fun RadarScope(ranges: List<String>, modifier: Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val side = minOf(maxWidth, maxHeight)
        val cardinalOffset = side * CARDINAL_OFFSET_FRACTION

        Box(Modifier.size(side), contentAlignment = Alignment.Center) {
            RadarGrid(Modifier.fillMaxSize())

            CardinalLabel("N", Modifier.absoluteOffset(y = -cardinalOffset))
            CardinalLabel("E", Modifier.absoluteOffset(x = cardinalOffset))
            CardinalLabel("S", Modifier.absoluteOffset(y = cardinalOffset))
            CardinalLabel("W", Modifier.absoluteOffset(x = -cardinalOffset))

            ranges.forEachIndexed { index, range ->
                val radius = side * (OUTER_RADIUS_FRACTION * (index + 1) / RING_COUNT)
                // Place labels on the upper-right arc, between the east and diagonal axes.
                Text(
                    text = stringResource(R.string.radar_range_nm, range),
                    modifier = Modifier
                        .absoluteOffset(x = radius * 0.8660254f, y = radius * -0.5f)
                        .background(AtmColors.RadarBackground)
                        .padding(horizontal = AtmDimensions.SpaceXs),
                    color = AtmColors.TextPrimary,
                    style = AtmTypography.InstrumentLabel,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun CardinalLabel(text: String, modifier: Modifier) {
    Text(
        text = text,
        modifier = modifier,
        color = AtmColors.Primary,
        style = AtmTypography.InstrumentTitle
    )
}

@Composable
private fun RadarGrid(modifier: Modifier) {
    Canvas(modifier) {
        val radius = size.minDimension * OUTER_RADIUS_FRACTION
        val strokeWidth = AtmDimensions.BorderWidth.toPx()
        val diagonal = radius * DIAGONAL_COMPONENT

        val axes = listOf(
            Offset(radius, 0f),
            Offset(0f, radius),
            Offset(diagonal, diagonal),
            Offset(diagonal, -diagonal)
        )
        for (axis in axes) {
            drawLine(AtmColors.RadarGrid, center - axis, center + axis, strokeWidth)
        }
        for (ring in 1..RING_COUNT) {
            drawCircle(
                color = AtmColors.RadarGrid,
                radius = radius * ring / RING_COUNT,
                style = Stroke(strokeWidth)
            )
        }
        drawCircle(AtmColors.Primary, radius = AtmDimensions.SpaceXs.toPx())
    }
}

@Preview(name = "Radar grid", widthDp = 960, heightDp = 540)
@Composable
private fun RadarDisplayPreview() {
    AtmTheme {
        Box(Modifier.fillMaxSize().background(AtmColors.Background)) {
            RadarDisplay(RadarUiState(), Modifier.fillMaxSize())
        }
    }
}
