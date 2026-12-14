package com.yenot.atm01.ui.main

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.settings.AltitudeUnit
import com.yenot.atm01.core.domain.units.height
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.data.Sample
import java.time.Instant
import kotlinx.coroutines.*

internal fun historyGap(samples: List<Sample>,mode: String): Long {
    val steps = samples.zipWithNext { a,b -> a.time-b.time }.filter { it > 0 }.sorted()
    val nominal = if (mode == "REPLAY") 5000L else 1000L
    return ((steps.getOrNull(steps.size/2) ?: nominal).coerceIn(100,nominal)*3/2)
}

@Composable internal fun HistoryRadar(samples: List<Sample>, key: String, unit: AltitudeUnit, gap: Long, close: () -> Unit) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    var pick by remember { mutableIntStateOf(0) }
    val plot by produceState<Pair<RadarGeometry,List<Offset?>>?>(null,size,samples) {
        if (size.width < 1 || size.height < 1) return@produceState
        value = withContext(Dispatchers.Default) {
            val points = samples.map { GeoPoint(it.lat,it.lon) }
            val center = points[points.size/2]
            val range = points.maxOf { SphericalGeodesy.inverse(center,it).distanceMeters }.coerceAtLeast(100.0)
            val g = RadarGeometry(center,size.width.toDouble(),size.height.toDouble(),range*1.1)
            g to points.map { p -> g.toScreen(p)?.let { Offset(it.xPixels.toFloat(),it.yPixels.toFloat()) } }
        }
    }
    Dialog(onDismissRequest = close,properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(AtmColors.RadarBackground).padding(18.dp)) {
            Row {
                Text("HISTORY · $key · PAGE · ${samples.size} FIXES",Modifier.weight(1f),color = Color.Cyan)
                TextButton(onClick = close) { Text("RETURN") }
            }
            Text("START ${Instant.ofEpochMilli(samples.last().time)}  →  END ${Instant.ofEpochMilli(samples.first().time)}   ·   gaps > $gap ms")
            Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { size = it }) {
                plot?.let { (g,pts) ->
                    RadarGrid(g.viewport,Modifier.matchParentSize())
                    Canvas(Modifier.matchParentSize().pointerInput(pts) {
                        detectTapGestures { tap ->
                            pick = pts.indices.minByOrNull { pts[it]?.minus(tap)?.getDistance() ?: Float.MAX_VALUE } ?: 0
                        }
                    }) {
                        pts.forEachIndexed { i,p ->
                            if (p == null) return@forEachIndexed
                            if (i > 0 && samples[i-1].time-samples[i].time <= gap)
                                pts[i-1]?.let { drawLine(Color.Cyan,it,p,2.dp.toPx()) }
                            drawCircle(Color.Cyan,2.dp.toPx(),p)
                        }
                        pts.last()?.let { drawCircle(Color.Green,7.dp.toPx(),it) }
                        pts.first()?.let { drawCircle(Color.Magenta,6.dp.toPx(),it) }
                        pts[pick]?.let { drawCircle(Color.Yellow,4.dp.toPx(),it) }
                    }
                }
            }
            val s = samples[pick]
            Text("GREEN start · MAGENTA end · YELLOW selected    ${Instant.ofEpochMilli(s.time)}    ${height(s.baro,s.geo,unit)?.display() ?: "—"}",color = Color.Yellow)
        }
    }
}
