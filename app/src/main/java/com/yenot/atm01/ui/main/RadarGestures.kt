package com.yenot.atm01.ui.main

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import com.yenot.atm01.core.domain.radar.RadarGesture
import com.yenot.atm01.core.domain.radar.ScreenPoint
import kotlin.math.abs
import kotlin.math.ln

private val pinchStep = ln(1.25)

internal class RadarPinchSteps {
    private var accumulated = 0.0

    fun add(zoom: Double): Int {
        if (!zoom.isFinite() || zoom <= 0.0) return 0
        accumulated += ln(zoom)
        val magnitude = ((abs(accumulated) + 1e-12) / pinchStep).toInt()
        val steps = if (accumulated < 0.0) -magnitude else magnitude
        accumulated -= steps * pinchStep
        return steps
    }
}

internal fun Modifier.radarGestures(
    onTap: (Offset) -> Unit = {},
    onGesture: (RadarGesture) -> Unit
): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        var tap = true
        var drag = Offset.Zero
        var dragging = false
        var pinch = RadarPinchSteps()
        var viewportSize = size
        var restart = false
        do {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) break
            val pressed = event.changes.count { it.pressed }
            val first = event.changes.firstOrNull { it.id == down.id }
            if (pressed > 1 || size != viewportSize || first == null ||
                (first.position - down.position).getDistance() > viewConfiguration.touchSlop) tap = false
            if (pressed == 0 && tap && !dragging && first != null) {
                onTap(first.position)
                first.consume()
                break
            }
            if (size != viewportSize || event.changes.any { it.pressed != it.previousPressed } || restart) {
                drag = Offset.Zero
                dragging = false
                pinch = RadarPinchSteps()
                viewportSize = size
                restart = false
                continue
            }
            if (pressed !in 1..2 || size.width <= 0 || size.height <= 0) continue
            val to = event.calculateCentroid()
            var from = event.calculateCentroid(useCurrent = false)
            val steps: Int
            if (pressed == 1) {
                val pan = event.calculatePan()
                if (!dragging) {
                    drag += pan
                    if (drag.getDistance() <= viewConfiguration.touchSlop) continue
                    dragging = true
                    from = to - drag
                } else if (pan == Offset.Zero) continue
                steps = 0
            } else {
                steps = pinch.add(event.calculateZoom().toDouble())
                if (steps == 0) continue
            }
            if (!from.isFinite() || !to.isFinite()) {
                restart = true
                continue
            }
            tap = false
            onGesture(RadarGesture(size.width.toDouble(), size.height.toDouble(), from.toScreenPoint(), to.toScreenPoint(), steps))
            event.changes.filter { it.pressed }.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

private fun Offset.isFinite() = x.isFinite() && y.isFinite()
private fun Offset.toScreenPoint() = ScreenPoint(x.toDouble(), y.toDouble())
