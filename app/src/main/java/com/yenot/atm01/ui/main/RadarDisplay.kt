package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.tracking.TrackState

import androidx.compose.ui.graphics.Color

import androidx.compose.ui.draw.alpha

import androidx.compose.runtime.collectAsState

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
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
import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.control.InputAction
import com.yenot.atm01.core.domain.control.RadarInputMapper
import com.yenot.atm01.core.domain.radar.RadarVectorMode
import com.yenot.atm01.core.domain.radar.RadarTrailMode
import com.yenot.atm01.core.domain.radar.RadarViewport
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.radar.PreparedRadarTargets
import com.yenot.atm01.core.domain.radar.RadarTargetMark
import androidx.compose.ui.graphics.PathEffect
import com.yenot.atm01.core.domain.radar.prepareTargets
import com.yenot.atm01.core.domain.events.AviationEventState
import com.yenot.atm01.core.domain.events.EmergencyCategory
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.maps.MapTiles
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackingPredictionTime
import com.yenot.atm01.core.model.GeoPoint
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val RING_COUNT = 4

@Composable
fun RadarDisplay(
    state: RadarUiState,
    modifier: Modifier = Modifier,
    onRadarInput: ((String, InputAction) -> Unit)? = null,
    testData: Boolean = false,
    settings: InstrumentSettings = InstrumentSettings(),
    motionTime: (() -> TrackingPredictionTime)? = null,
    mapTiles: MapTiles? = null,
    onViewport: (IntSize) -> Unit = {}
) {
    if (state.openSite == 0L) PlacesDialog(state) {
        onRadarInput?.invoke(RadarInputMapper.PLACES, InputAction.Place(it))
    }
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
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = ranges.last(),
                    color = AtmColors.Primary,
                    style = AtmTypography.InstrumentValue
                )
                RadarZoomButton(
                    symbol = "ALERTS ${state.alertRadius.radarLabel(state.distanceUnit)}",
                    description = "Alert radius: ${state.alertRadius.radarLabel(state.distanceUnit)}",
                    enabled = onRadarInput != null,
                    onClick = { onRadarInput?.invoke(RadarInputMapper.ALERTS, InputAction.Tap) }
                )
                RadarFilterControl(state.filters, settings.altitudeUnit.filterUnit, onRadarInput)
                if (mapTiles != null) {
                    RadarZoomButton(
                        symbol = "MAP ${state.mapProfile}",
                        description = "Cycle map profile",
                        enabled = true,
                        onClick = { onRadarInput?.invoke(RadarInputMapper.MAP, InputAction.Tap) }
                    )
                    RadarZoomButton(if (state.needsReference) "PLACES · SET REF" else "PLACES", "Open places", true) {
                        onRadarInput?.invoke(RadarInputMapper.PLACES, InputAction.Tap)
                    }
                }
            }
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
                    enabled = onRadarInput != null &&
                        (state.followEnabled || state.navigation.center != state.navigation.reference),
                    onClick = { onRadarInput?.invoke(RadarInputMapper.RECENTER, InputAction.Tap) }
                )
                Column(Modifier.padding(start = AtmDimensions.SpaceXs)) {
                    RadarCoordinate("CENTER", state.navigation.center)
                    if (state.navigation.center != state.navigation.reference)
                        RadarCoordinate("REFERENCE", state.navigation.reference)
                }
                RadarZoomButton(
                    symbol = "TAG ${state.dataTagMode.name}",
                    description = "Aircraft tags: ${state.dataTagMode.name}",
                    enabled = onRadarInput != null,
                    onClick = { onRadarInput?.invoke(RadarInputMapper.DATA_TAGS, InputAction.Tap) }
                )
                RadarZoomButton(
                    symbol = "VEC ${state.vectorMode.label}",
                    description = "Aircraft vectors: ${state.vectorMode.label}",
                    enabled = onRadarInput != null,
                    onClick = { onRadarInput?.invoke(RadarInputMapper.VECTORS, InputAction.Tap) }
                )
                RadarZoomButton(
                    symbol = "TRAIL ${state.trailMode.label}",
                    description = "Aircraft trails: ${state.trailMode.label}",
                    enabled = onRadarInput != null,
                    onClick = { onRadarInput?.invoke(RadarInputMapper.TRAILS, InputAction.Tap) }
                )
                RadarZoomButton(
                    symbol = if (state.followEnabled) "FOLLOW ON" else "FOLLOW OFF",
                    description = if (state.followEnabled) "Disable FOLLOW" else "Enable FOLLOW",
                    enabled = onRadarInput != null && (state.canFollow || state.followEnabled),
                    onClick = { onRadarInput?.invoke(RadarInputMapper.FOLLOW, InputAction.Tap) }
                )
            }
        }

        RadarScope(ranges, state, onRadarInput, testData, TagUnits(settings), motionTime, mapTiles, settings.vectorAnimation,
            if (state.mapProfile == com.yenot.atm01.core.domain.maps.MapProfile.GEO) settings.geoAirports else settings.navAirports,
            Modifier.onSizeChanged(onViewport).weight(1f).fillMaxWidth())
    }
}

@Composable
internal fun RadarZoomButton(symbol: String, description: String, enabled: Boolean, onClick: () -> Unit) {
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

private class PublishedRadarTargets(
    val geometry: RadarGeometry,
    val airspace: AirspaceSnapshot,
    val targets: PreparedRadarTargets,
    val presentation: TagPresentation,
    val tags: PreparedAircraftTags?,
    val vectorMode: RadarVectorMode,
    val selection: TrackKey?,
    val hiddenTracks: Set<TrackKey>,
    val sequence: Long
)

@Composable
private fun RadarScope(
    ranges: List<String>,
    state: RadarUiState,
    onRadarInput: ((String, InputAction) -> Unit)?,
    testData: Boolean,
    units: TagUnits,
    motionTime: (() -> TrackingPredictionTime)?,
    mapTiles: MapTiles?,
    animate: Boolean,
    airports: Boolean,
    modifier: Modifier
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val sendInput by rememberUpdatedState(onRadarInput)
    val geometry = remember(size, state.rangeMeters, state.navigation.center) {
        if (size.width > 0 && size.height > 0) {
            RadarGeometry(state.navigation.center, size.width.toDouble(), size.height.toDouble(), state.rangeMeters)
        }
        else null
    }
    val airspace = state.airspace
    val sourceId = airspace.status?.sourceId
    val confirmedEmergencies = airspace.emergencies.keys
    val reference = state.navigation.reference
    val alertText = remember(reference, state.alertRadius, airspace.emergencies) {
        val alerts = state.alertRadius.matching(reference, airspace.emergencies.values)
        if (alerts.isEmpty()) null else {
            val counts = alerts.groupingBy { it.category }.eachCount()
            val summary = EmergencyCategory.entries.mapNotNull { category ->
                counts[category]?.let { "${category.label} $it" }
            }.joinToString(" · ")
            val lost = alerts.count { it.state == AviationEventState.DATA_LOST }
            "ALERT ACTIVE · $summary" + if (lost > 0) " · DATA LOST $lost" else ""
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val style = aircraftTagStyle()
    val tagMode = state.dataTagMode
    val vectorMode = state.vectorMode
    val selection = state.selectedTrackKey
    val hiddenTracks = remember(state.filters, airspace, selection, confirmedEmergencies) {
        state.filters.hiddenTracks(airspace.targets, selection, confirmedEmergencies)
    }
    var prepared by remember(motionTime, sourceId) { mutableStateOf<PublishedRadarTargets?>(null) }
    var creditHeight by remember(mapTiles,state.mapProfile) { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(creditHeight,lifecycle, geometry, airspace, motionTime, confirmedEmergencies, tagMode, vectorMode, selection, units, style, testData, hiddenTracks) {
        if (geometry == null || airspace.targets.isEmpty()) {
            prepared = null
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var lastSample: TrackingPredictionTime? = null
            do {
                val started = System.nanoTime()
                val previous = prepared
                val sampled = motionTime?.invoke()
                if (sampled == null || sampled != lastSample) {
                    val next = withContext(Dispatchers.Default) {
                        val targets = geometry.prepareTargets(airspace, confirmedEmergencies, previous?.targets,
                            sampled, vectorMode)
                        val marks = targets.marksFor(geometry, sourceId)
                        val visibleMarks = if (hiddenTracks.isEmpty()) marks else marks.filterNot { it.key in hiddenTracks }
                        val view = TagPresentation(visibleMarks, airspace, geometry.viewport)
                        val tags = if (tagMode == DataTagMode.OFF && selection == null) null else
                            PreparedAircraftTags.prepare(view, tagMode, units, style, previous?.tags, testData, selection,creditHeight.toDouble())
                        PublishedRadarTargets(geometry, airspace, targets, view, tags, vectorMode, selection, hiddenTracks, (previous?.sequence ?: 0L) + 1L)
                    }
                    ensureActive()
                    prepared = next
                    lastSample = sampled
                    if (!next.targets.motionActive) break
                }
                val processingMillis = (System.nanoTime() - started) / 1_000_000L
                // Give at least as much time back as the last cycle used, with a 100 ms minimum period.
                delay(maxOf(100L - processingMillis, processingMillis))
            } while (true)
        }
    }
    val viewport = geometry?.viewport
    val published = prepared?.takeIf { airspace.targets.isNotEmpty() && it.geometry === geometry &&
        it.airspace.status?.sourceId == sourceId && it.hiddenTracks == hiddenTracks &&
        it.airspace.emergencies.keys == confirmedEmergencies }
    val marks = published?.presentation?.marks.orEmpty()
    val tags = published?.takeIf { it.selection == selection }?.tags?.takeIf { it.mode == tagMode && it.units == units && it.style == style }
    val desk = LocalEventDesk.current
    LaunchedEffect(published, tags) {
        val owner = desk?.current?.value
        if (owner != null && !owner.persistent && published != null && owner.source == sourceId) {
            val visible = marks.mapTo(hashSetOf()) { it.key }
            val tagged = tags?.placements.orEmpty().mapTo(hashSetOf()) { it.input.key }
            desk.frame.value = FrameReport(java.time.Instant.now(),published.airspace.targets.mapValues { (key,track) ->
                when {
                    key in hiddenTracks -> "FILTERED"
                    track.positionObservation == null -> "MISSING POSITION"
                    key !in visible -> "OUTSIDE VIEW"
                    key in tagged -> "VISIBLE TAG"
                    else -> "VISIBLE · NO TAG"
                }
            })
        }
    }
    val vectorsVisible = published?.vectorMode == vectorMode && vectorMode != RadarVectorMode.OFF
    val tapRadius = with(androidx.compose.ui.platform.LocalDensity.current) { 18.dp.toPx() }
    val chart = rememberChart(geometry, state.mapProfile, airports)
    val tapTarget by rememberUpdatedState<(Offset) -> Unit>({ point ->
        val hit = hitRadarTarget(point, tags?.placements.orEmpty(), marks, tapRadius, selection)
        val site = if (hit == null && (published != null || airspace.targets.isEmpty()))
            chart.minByOrNull { (it.at - point).getDistance() }?.takeIf { (it.at - point).getDistance() <= tapRadius }
        else null
        if (site != null) sendInput?.invoke(RadarInputMapper.PLACES,
            InputAction.Place(com.yenot.atm01.core.domain.control.ControlCommand.Radar.Place.Open(site.site.id)))
        else if (published != null) sendInput?.invoke(RadarInputMapper.SURFACE, InputAction.SelectTrack(hit))
    })
    val gestures = if (onRadarInput == null) Modifier else Modifier.radarGestures(onTap = { tapTarget(it) }) { gesture ->
        sendInput?.invoke(RadarInputMapper.SURFACE, InputAction.MoveRadar(gesture))
    }
    Box(modifier.clipToBounds().onSizeChanged { size = it }.testTag("radarViewport").then(gestures),
        contentAlignment = Alignment.Center) {
        if (viewport != null) {
            if (mapTiles != null) {
                RadarMapLayer(geometry, mapTiles, state.mapProfile, Modifier.matchParentSize().alpha(0.68f))
            }
            if (mapTiles?.openFreeMap == true && state.mapProfile != com.yenot.atm01.core.domain.maps.MapProfile.OFF) {
                val progress = mapTiles.updates.collectAsState().value
                val message = if (!LocalMapConnected.current && progress.used == 0) "OFFLINE" else progress.state
                Text(androidx.compose.ui.text.buildAnnotatedString {
                    append("MAP $message · ")
                    fun link(label: String, url: String) {
                        pushLink(androidx.compose.ui.text.LinkAnnotation.Url(url))
                        append(label)
                        pop()
                    }
                    link("OpenFreeMap", "https://openfreemap.org/")
                    link(" © OpenMapTiles", "https://www.openmaptiles.org/")
                    append(" Data from ")
                    link("OpenStreetMap", "https://www.openstreetmap.org/copyright")
                },
                    Modifier.align(Alignment.BottomStart).onSizeChanged { creditHeight = it.height }.background(AtmColors.RadarBackground).padding(2.dp),
                    color = AtmColors.TextSecondary, style = AtmTypography.InstrumentLabel)
            }
            RadarGrid(viewport, Modifier.matchParentSize())
            AirChart(chart, Modifier.matchParentSize())
            if (state.mapProfile != com.yenot.atm01.core.domain.maps.MapProfile.OFF)
                HomeMark(state.places?.home, geometry, chart, Modifier.matchParentSize())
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
            if (state.trailMode != RadarTrailMode.OFF) {
                RadarTrails(geometry, airspace.history, published?.airspace?.history, state.trailMode, motionTime, Modifier.matchParentSize(), testData, hiddenTracks)
            }
            if (vectorsVisible && marks.any { it.vectorEnd != null }) {
                RadarVectors(marks, animate, Modifier.matchParentSize().testTag("aircraftVectors"))
            }
            if (marks.isNotEmpty()) AircraftSymbols(marks, Modifier.matchParentSize().testTag("aircraftSymbols"))
            marks.firstOrNull { selection != null && it.key == selection }?.let { selected ->
                Canvas(Modifier.matchParentSize().testTag("selectedAircraft")) {
                    drawCircle(AtmColors.TextPrimary, 13.dp.toPx(),
                        Offset(selected.point.xPixels.toFloat(), selected.point.yPixels.toFloat()),
                        style = Stroke(1.dp.toPx()))
                }
            }
            if (tags != null && tags.placements.isNotEmpty()) AircraftTags(tags, Modifier.matchParentSize())
        }
        if (alertText != null) {
            Text(
                alertText,
                Modifier.align(Alignment.TopStart).background(AtmColors.RadarBackground).padding(AtmDimensions.SpaceXs),
                color = AtmColors.Warning,
                style = AtmTypography.Status
            )
        }
        if (testData) {
            Text(
                "TEST DATA · ${marks.size}/${state.airspace.targets.size} VISIBLE",
                Modifier.align(Alignment.TopEnd).background(AtmColors.RadarBackground).padding(AtmDimensions.SpaceXs)
                    .semantics {
                        val full = tags?.fullCount ?: 0
                        val basic = (tags?.placements?.size ?: 0) - full
                        val ready = tags != null || state.dataTagMode == DataTagMode.OFF || marks.isEmpty()
                        contentDescription = "Tags: $full full, $basic basic, ${marks.size - full - basic} hidden" +
                            (if (ready) " · READY" else " · PREPARING") +
                            " · Vectors: ${if (vectorsVisible) marks.count { it.vectorEnd != null } else 0}" +
                            " · Sample: ${published?.sequence ?: 0}"
                    },
                color = AtmColors.Caution,
                style = AtmTypography.InstrumentLabel
            )
        }
    }
}

@Composable
private fun RadarVectors(marks: List<RadarTargetMark>, animate: Boolean, modifier: Modifier) {
    val pulse = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val enabled = animate && marks.any { it.vectorEnd != null && it.state == TrackState.CURRENT }
    LaunchedEffect(enabled) {
        if (enabled) while (true) {
            pulse.floatValue = (android.os.SystemClock.elapsedRealtime() % 2_000L) / 2_000f
            kotlinx.coroutines.delay(32)
        }
    }
    Canvas(modifier) {
        val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx()))
        for (mark in marks) {
            val end = mark.vectorEnd ?: continue
            val start = Offset(mark.point.xPixels.toFloat(), mark.point.yPixels.toFloat())
            val finish = Offset(end.xPixels.toFloat(), end.yPixels.toFloat())
            val normal = !mark.confirmedEmergency && mark.state == TrackState.CURRENT
            val color = if (normal) Color(0xFF36BF46) else symbolInk(mark).color
            drawLine(color,start,finish,AtmDimensions.BorderWidth.toPx(),pathEffect = dash)
            if (enabled && mark.state == TrackState.CURRENT) {
                val point = start + (finish - start) * pulse.floatValue
                drawCircle(if (normal) Color(0xFF80FF76) else color,2.dp.toPx(),point)
            }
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
internal fun RadarGrid(viewport: RadarViewport, modifier: Modifier) {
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


internal fun hitRadarTarget(
    point: Offset,
    tags: List<TagPlacement>,
    marks: List<RadarTargetMark>,
    radius: Float,
    selected: TrackKey? = null
): TrackKey? {
    val close = marks.filter { kotlin.math.hypot(it.point.xPixels - point.x,it.point.yPixels - point.y) <= radius / 2 }
        .mapNotNull { it.key }.sortedBy { it.value }
    if (close.size > 1 && selected in close) return close[(close.indexOf(selected) + 1) % close.size]
    val tag = tags.asReversed().firstOrNull {
        point.x.toDouble() in it.left..it.left + it.text.width &&
            point.y.toDouble() in it.top..it.top + it.text.height
    }
    if (tag != null) return tag.input.key
    var best: TrackKey? = null
    var bestDistance = radius.toDouble() * radius
    for (mark in marks) {
        val key = mark.key ?: continue
        val dx = point.x - mark.point.xPixels
        val dy = point.y - mark.point.yPixels
        val distance = dx * dx + dy * dy
        if (distance <= bestDistance) {
            bestDistance = distance
            best = key
        }
    }
    return best
}
