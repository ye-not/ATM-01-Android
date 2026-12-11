package com.yenot.atm01.ui.main

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import android.graphics.Paint
import android.util.Log
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.domain.radar.PreparedRadarTrails
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.radar.RadarTrailMode
import com.yenot.atm01.core.domain.radar.RadarTrailMark
import com.yenot.atm01.core.domain.radar.opacity
import com.yenot.atm01.core.domain.radar.prepareTrails
import com.yenot.atm01.core.domain.tracking.TrackHistorySnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackingPredictionTime
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

private const val TRAIL_RADIUS_DP = 1.6f
private const val BRIGHTNESS_LEVELS = 16

private class TrailJobs {
    val gate = Mutex()
    var started = 0
    var completed = 0
    var cancelled = 0
}

@Composable
internal fun RadarTrails(
    geometry: RadarGeometry?,
    history: TrackHistorySnapshot,
    visibleHistory: TrackHistorySnapshot?,
    mode: RadarTrailMode,
    motionTime: (() -> TrackingPredictionTime)?,
    modifier: Modifier,
    testData: Boolean = false,
    hiddenTracks: Set<TrackKey> = emptySet()
) {
    var prepared by remember(motionTime) { mutableStateOf<PreparedRadarTrails?>(null) }
    val jobs = remember { TrailJobs() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val radius = with(LocalDensity.current) { TRAIL_RADIUS_DP.dp.toPx() }
    LaunchedEffect(lifecycle, geometry, history, mode, radius, motionTime, hiddenTracks) {
        if (geometry == null || history.tracks.isEmpty() || mode == RadarTrailMode.OFF) {
            prepared = null
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val startedAt = System.nanoTime()
            val previous = prepared
            jobs.started++
            var published = false
            try {
                if (mode.seconds > 60 && previous?.hasCenterOf(geometry) != true) {
                    prepared = withContext(Dispatchers.Default) {
                        jobs.gate.withLock {
                            geometry.prepareTrails(history, previous, RadarTrailMode.MINUTE_1,
                                radius.toDouble(), radius.toDouble(), hiddenTracks = hiddenTracks)
                        }
                    }
                    if (testData) Log.i("AtmStage91", "previewMs=${(System.nanoTime() - startedAt) / 1_000_000}")
                }
                val cache = prepared
                prepared = withContext(Dispatchers.Default) {
                    jobs.gate.withLock {
                        geometry.prepareTrails(history, cache, mode, radius.toDouble(), radius.toDouble(), hiddenTracks = hiddenTracks)
                    }
                }
                published = true
            } finally {
                if (published) jobs.completed++ else jobs.cancelled++
                if (testData) Log.i("AtmStage91", "started=${jobs.started} complete=${jobs.completed}" +
                    " cancelled=${jobs.cancelled} cache=${prepared?.stats?.cached ?: 0}" +
                    " published=$published elapsedMs=${(System.nanoTime() - startedAt) / 1_000_000}")
            }
        }
    }
    val marks = prepared?.takeIf { it.hiddenTracks == hiddenTracks }?.marksFor(geometry, visibleHistory).orEmpty()
    if (marks.isEmpty()) return
    var clockSample by remember(motionTime) { mutableStateOf<Instant?>(null) }
    LaunchedEffect(lifecycle, motionTime) {
        if (motionTime == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                clockSample = motionTime().now
                delay(1_000)
            }
        }
    }
    val now = maxOf(clockSample ?: history.asOf, history.asOf)
    var ink by remember(marks, mode) { mutableStateOf<Array<FloatArray>?>(null) }
    LaunchedEffect(marks, mode, now) {
        ink = withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            batchRadarTrailMarks(marks, mode, now) { context.ensureActive() }
        }
    }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND } }
    Canvas(modifier.testTag("aircraftTrails")) {
        ink?.let { drawTrailBatches(it, paint) }
    }
}

internal fun batchRadarTrailMarks(
    marks: List<RadarTrailMark>,
    mode: RadarTrailMode,
    now: Instant,
    checkActive: () -> Unit = {}
): Array<FloatArray> {
    val counts = IntArray(BRIGHTNESS_LEVELS)
    val levels = ByteArray(marks.size)
    for ((index, mark) in marks.withIndex()) {
        checkActive()
        val age = (now.epochSecond - mark.observedAt.epochSecond).toDouble() +
            (now.nano - mark.observedAt.nano) / 1e9
        val opacity = mode.opacity(age)
        if (opacity <= 0f) continue
        val level = ((opacity - 0.12f) / 0.43f * (BRIGHTNESS_LEVELS - 1)).roundToInt()
            .coerceIn(0, BRIGHTNESS_LEVELS - 1)
        counts[level] += 2
        levels[index] = (level + 1).toByte()
    }
    val batches = Array(BRIGHTNESS_LEVELS) { FloatArray(counts[it]) }
    counts.fill(0)
    for ((index, mark) in marks.withIndex()) {
        checkActive()
        val level = levels[index].toInt() - 1
        if (level < 0) continue
        val offset = counts[level]
        batches[level][offset] = mark.point.xPixels.toFloat()
        batches[level][offset + 1] = mark.point.yPixels.toFloat()
        counts[level] += 2
    }
    return batches
}

internal fun DrawScope.drawTrailBatches(batches: Array<FloatArray>, paint: Paint) {
    paint.strokeWidth = 2 * TRAIL_RADIUS_DP.dp.toPx()
    drawIntoCanvas { canvas ->
        for ((level, points) in batches.withIndex()) {
            if (points.isEmpty()) continue
            val alpha = 0.12f + 0.43f * level / (BRIGHTNESS_LEVELS - 1)
            paint.color = AtmColors.TextSecondary.copy(alpha = alpha).toArgb()
            canvas.nativeCanvas.drawPoints(points, paint)
        }
    }
}

internal fun DrawScope.drawRadarTrailMarks(marks: List<RadarTrailMark>, mode: RadarTrailMode, now: Instant) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    drawTrailBatches(batchRadarTrailMarks(marks, mode, now), paint)
}
