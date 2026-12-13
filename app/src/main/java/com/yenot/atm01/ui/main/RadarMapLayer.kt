package com.yenot.atm01.ui.main

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.nativeCanvas
import com.yenot.atm01.core.model.GeoPoint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.yenot.atm01.core.domain.maps.MapFeature
import com.yenot.atm01.core.domain.maps.MapProfile
import com.yenot.atm01.core.domain.maps.MapTiles
import com.yenot.atm01.core.domain.maps.ProjectedMapGeometry
import com.yenot.atm01.core.domain.maps.projectMap
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.radar.ScreenPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal val LocalMapConnected = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
internal fun RadarMapLayer(
    geometry: RadarGeometry,
    tiles: MapTiles,
    profile: MapProfile,
    modifier: Modifier
) {
    if (profile == MapProfile.OFF || (tiles.openFreeMap && !LocalMapConnected.current)) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Active profiles share coverage and projected paths. Navigation invalidates both immediately.
    val clip = remember(geometry, tiles) {
        tiles.coverage?.let { b ->
            Path().apply {
                for (i in 0..4) {
                    val p = geometry.toScreen(GeoPoint(if (i == 0 || i >= 3) b.north else b.south,
                        if (i == 2 || i == 3) b.east else b.west)) ?: return@remember Path()
                    if (i == 0) moveTo(p.xPixels.toFloat(), p.yPixels.toFloat())
                    else lineTo(p.xPixels.toFloat(), p.yPixels.toFloat())
                }
                close()
            }
        }
    }
    val drawings = remember(lifecycle, geometry, tiles) { mutableStateListOf<MapDrawing>() }
    LaunchedEffect(lifecycle, geometry, tiles) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (tiles.openFreeMap) kotlinx.coroutines.delay(100)
            for (attempt in 0..2) {
                val wait = tiles.retryInMs
                if (wait > 0) kotlinx.coroutines.delay(wait)
                drawings.clear()
                tiles.load(geometry, profile).collect { features ->
                    val drawing = withContext(Dispatchers.Default) { geometry.prepareDrawing(features) }
                    ensureActive()
                    if (drawing.fills.isNotEmpty() || drawing.lines.isNotEmpty() ||
                        drawing.points.isNotEmpty() || drawing.labels.isNotEmpty()) drawings.add(drawing)
                }
                if (!tiles.openFreeMap || tiles.retryInMs == 0L) break
            }
        }
    }
    // Keep a stable list for the entire draw even if more tiles arrive.
    val frame = drawings.toList()
    if (frame.isEmpty()) return
    val ink = remember { android.graphics.Paint(1).apply { color = 0xff89a5a2.toInt() } }
    Canvas(modifier.testTag("radarMapLayer")) {
        if (clip == null) drawTiles(frame, profile, ink)
        else clipPath(clip) { drawTiles(frame, profile, ink) }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawTiles(
    drawings: List<MapDrawing>, profile: MapProfile, ink: android.graphics.Paint
) {
        for (tile in drawings) for ((layer, path) in tile.fills) {
            if (!profile.accepts(layer)) continue
            if (layer != "water") drawPath(path, when (layer) {
                "urban" -> Color(0xFF272E34)
                "buildings", "apron" -> Color(0xFF48505A)
                else -> Color(0xFF21382E)
            })
            else when (profile) {
                MapProfile.ATC -> drawPath(path, Color(0xFF375E61), style = Stroke(1.dp.toPx()))
                MapProfile.GEO -> drawPath(path, Color(0xFF1F454A))
                MapProfile.NAV -> drawPath(path, Color(0xFF172F40))
                MapProfile.OFF -> Unit
            }
        }
        for (tile in drawings) for ((layer, path) in tile.lines) {
            if (profile.accepts(layer)) drawPath(path, when (layer) {
                "water" -> Color(0xFF386979)
                "minor" -> Color(0xFF344348)
                "boundary" -> Color(0xFFA49070)
                "taxiway" -> Color(0xFFBD9851)
                else -> Color(0xFF478282)
            }, style = Stroke((if (layer == "minor") 0.65.dp else 1.15.dp).toPx()))
        }
        for (tile in drawings) for (point in tile.points) {
            drawCircle(Color(0xFFA9C3BC), 7.dp.toPx(), point, style = Stroke(1.dp.toPx()))
            if (profile == MapProfile.NAV) {
                val r = 11.dp.toPx()
                drawRect(Color(0xFF93B5DA), point - Offset(r, r),
                    Size(2 * r, 2 * r), style = Stroke(1.dp.toPx()))
            }
        }
        if (profile == MapProfile.GEO) {
            ink.textSize = 11.dp.toPx()
            val occupied = mutableListOf<Offset>()
            for (tile in drawings) for ((name, p) in tile.labels) {
                if (occupied.size >= 14 || occupied.any { (it - p).getDistance() < 90.dp.toPx() }) continue
                occupied.add(p)
                drawContext.canvas.nativeCanvas.drawText(name, p.x, p.y, ink)
            }
        }
}

private data class MapDrawing(
    val labels: List<Pair<String, Offset>>,
    val fills: List<Pair<String, Path>>,
    val lines: Map<String, Path>,
    val points: List<Offset>
)

private suspend fun RadarGeometry.prepareDrawing(features: List<MapFeature>): MapDrawing {
    val context = kotlin.coroutines.coroutineContext
    val fills = mutableListOf<Pair<String, Path>>()
    val lines = mutableMapOf<String, Path>()
    val points = mutableListOf<Offset>()
    val labels = mutableListOf<Pair<String, Offset>>()
    for ((layer, feature) in projectMap(features.filter { MapProfile.GEO.accepts(it.layer) })) {
        context.ensureActive()
        when (feature) {
            is ProjectedMapGeometry.Polygon -> {
                val exterior = feature.exterior
                if (exterior.maxOf { it.xPixels } - exterior.minOf { it.xPixels } < 1 &&
                    exterior.maxOf { it.yPixels } - exterior.minOf { it.yPixels } < 1) continue
                val path = Path().apply {
                    fillType = PathFillType.EvenOdd
                    for (ring in listOf(feature.exterior) + feature.holes) {
                        val first = ring.first().toOffset()
                        moveTo(first.x, first.y)
                        for (index in 1 until ring.size) {
                            context.ensureActive()
                            val point = ring[index].toOffset()
                            lineTo(point.x, point.y)
                        }
                        close()
                    }
                }
                fills += layer to path
            }
            is ProjectedMapGeometry.Lines -> {
                val path = lines.getOrPut(layer) { Path() }
                for ((start, end) in feature.segments) {
                    context.ensureActive()
                    moveSegment(path, start.toOffset(), end.toOffset())
                }
            }
            is ProjectedMapGeometry.Points -> for (point in feature.positions) {
                context.ensureActive()
                if (layer == "fix") points += point.toOffset()
                else if (layer.startsWith("place:")) labels += layer.substringAfter(':') to point.toOffset()
            }
        }
    }
    return MapDrawing(labels, fills, lines, points)
}

private fun moveSegment(path: Path, start: Offset, end: Offset) {
    path.moveTo(start.x, start.y)
    path.lineTo(end.x, end.y)
}

private fun ScreenPoint.toOffset() = Offset(xPixels.toFloat(), yPixels.toFloat())
