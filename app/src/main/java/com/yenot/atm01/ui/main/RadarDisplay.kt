package com.yenot.atm01.ui.main

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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
import com.yenot.atm01.core.domain.control.InputAction
import com.yenot.atm01.core.domain.control.RadarInputMapper
import com.yenot.atm01.core.domain.radar.RadarViewport
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.radar.PreparedRadarTargets
import com.yenot.atm01.core.domain.radar.prepareTargets
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.model.GeoPoint
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val RING_COUNT = 4

@Composable
fun RadarDisplay(
    state: RadarUiState,
    modifier: Modifier = Modifier,
    onRadarInput: ((String, InputAction) -> Unit)? = null,
    confirmedEmergencies: Set<TrackKey> = emptySet(),
    testData: Boolean = false
) {
    val locale = LocalConfiguration.current.locales[0]
    val ranges = remember(state.rangeMeters, state.distanceUnit, locale) {
        (1..RING_COUNT).map { ring ->
            formatRadarDistance(state.rangeMeters * ring / RING_COUNT, state.distanceUnit, locale)
        }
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
                text = ranges.last(),
                color = AtmColors.Primary,
                style = AtmTypography.InstrumentValue
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadarZoomButton(
                    symbol = "+",
                    description = stringResource(R.string.radar_zoom_in),
                    enabled = onRadarInput != null && state.canZoomIn,
                    onClick = { onRadarInput?.invoke(RadarInputMapper.ZOOM, InputAction.Rotate(1)) }
                )
                RadarZoomButton(
                    symbol = "−",
                    description = stringResource(R.string.radar_zoom_out),
                    enabled = onRadarInput != null && state.canZoomOut,
                    onClick = { onRadarInput?.invoke(RadarInputMapper.ZOOM, InputAction.Rotate(-1)) }
                )
                RadarZoomButton(
                    symbol = "RECENTER",
                    description = "Recenter radar",
                    enabled = onRadarInput != null && state.navigation.center != state.navigation.reference,
                    onClick = { onRadarInput?.invoke(RadarInputMapper.RECENTER, InputAction.Tap) }
                )
                Column(Modifier.padding(start = AtmDimensions.SpaceXs)) {
                    RadarCoordinate("CENTER", state.navigation.center)
                    RadarCoordinate("REFERENCE", state.navigation.reference)
                }
            }
        }

        RadarScope(ranges, state, onRadarInput, confirmedEmergencies, testData, Modifier.weight(1f).fillMaxWidth())
    }
}

@Composable
private fun RadarZoomButton(symbol: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .then(
                if (symbol.length == 1) Modifier.size(AtmDimensions.MinimumTouchTarget)
                else Modifier.height(AtmDimensions.MinimumTouchTarget)
            )
            .padding(vertical = AtmDimensions.SpaceXs)
            .semantics { contentDescription = description }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(AtmDimensions.SpaceXs)
            .background(AtmColors.Panel)
            .border(AtmDimensions.BorderWidth, AtmColors.Border),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = symbol,
            modifier = Modifier.clearAndSetSemantics {}.padding(horizontal = AtmDimensions.SpaceXs),
            color = if (enabled) AtmColors.Primary else AtmColors.TextInactive,
            style = if (symbol.length == 1) AtmTypography.InstrumentValue else AtmTypography.InstrumentLabel
        )
    }
}

@Composable
private fun RadarCoordinate(label: String, point: GeoPoint) {
    Text(
        String.format(Locale.US, "%s %.5f, %.5f", label, point.latitudeDegrees, point.longitudeDegrees),
        color = AtmColors.TextSecondary,
        style = AtmTypography.Status,
        maxLines = 1
    )
}

@Composable
private fun RadarScope(
    ranges: List<String>,
    state: RadarUiState,
    onRadarInput: ((String, InputAction) -> Unit)?,
    confirmedEmergencies: Set<TrackKey>,
    testData: Boolean,
    modifier: Modifier
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val sendInput by rememberUpdatedState(onRadarInput)
    val gestures = if (onRadarInput == null) Modifier else Modifier.radarGestures { gesture ->
        sendInput?.invoke(RadarInputMapper.SURFACE, InputAction.MoveRadar(gesture))
    }
    val geometry = remember(size, state.rangeMeters, state.navigation.center) {
        if (size.width > 0 && size.height > 0) {
            RadarGeometry(state.navigation.center, size.width.toDouble(), size.height.toDouble(), state.rangeMeters)
        }
        else null
    }
    val airspace = state.airspace
    val sourceId = airspace.status?.sourceId
    var prepared by remember { mutableStateOf<PreparedRadarTargets?>(null) }
    LaunchedEffect(geometry, airspace, confirmedEmergencies) {
        val previous = prepared
        val next = if (geometry == null || airspace.targets.isEmpty()) null else withContext(Dispatchers.Default) {
            geometry.prepareTargets(airspace, confirmedEmergencies, previous)
        }
        ensureActive()
        prepared = next
    }
    val marks = if (airspace.targets.isEmpty()) emptyList() else prepared?.marksFor(geometry, sourceId).orEmpty()
    val viewport = geometry?.viewport
    Box(modifier.clipToBounds().onSizeChanged { size = it }.testTag("radarViewport").then(gestures),
        contentAlignment = Alignment.Center) {
        if (viewport != null) {
            RadarGrid(viewport, Modifier.matchParentSize())
            val radius = viewport.outerRadiusPixels
            val cardinal = radius * 0.88
            RadarLabel("N", 0.0, -cardinal, cardinal = true)
            RadarLabel("E", cardinal, 0.0, cardinal = true)
            RadarLabel("S", 0.0, cardinal, cardinal = true)
            RadarLabel("W", -cardinal, 0.0, cardinal = true)
            ranges.forEachIndexed { index, range ->
                val ring = radius * (index + 1) / RING_COUNT
                RadarLabel(range, ring * 0.8660254, -ring * 0.5)
            }
            if (marks.isNotEmpty()) AircraftSymbols(marks, Modifier.matchParentSize().testTag("aircraftSymbols"))
        }
        if (testData) {
            Text(
                "TEST DATA · ${marks.size}/${state.airspace.targets.size} VISIBLE",
                Modifier.align(Alignment.TopEnd).background(AtmColors.RadarBackground).padding(AtmDimensions.SpaceXs),
                color = AtmColors.Caution,
                style = AtmTypography.InstrumentLabel
            )
        }
    }
}

@Composable
private fun RadarLabel(text: String, x: Double, y: Double, cardinal: Boolean = false) {
    Text(
        text = text,
        modifier = Modifier.absoluteOffset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .background(AtmColors.RadarBackground).padding(horizontal = AtmDimensions.SpaceXs),
        color = if (cardinal) AtmColors.Primary else AtmColors.TextPrimary,
        style = if (cardinal) AtmTypography.InstrumentTitle else AtmTypography.InstrumentLabel,
        maxLines = 1,
        softWrap = false
    )
}

@Composable
private fun RadarGrid(viewport: RadarViewport, modifier: Modifier) {
    Canvas(modifier) {
        val center = Offset(viewport.center.xPixels.toFloat(), viewport.center.yPixels.toFloat())
        val radius = viewport.outerRadiusPixels.toFloat()
        val strokeWidth = AtmDimensions.BorderWidth.toPx()
        val axes = listOf(
            Offset(center.x, 0f), Offset(0f, center.y), Offset(radius, radius), Offset(radius, -radius)
        )
        for (axis in axes) drawLine(AtmColors.RadarGrid, center - axis, center + axis, strokeWidth)
        for (ring in 1..RING_COUNT) {
            drawCircle(AtmColors.RadarGrid, radius * ring / RING_COUNT, center, style = Stroke(strokeWidth))
        }
        drawCircle(AtmColors.Primary, radius = AtmDimensions.SpaceXs.toPx(), center = center)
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
