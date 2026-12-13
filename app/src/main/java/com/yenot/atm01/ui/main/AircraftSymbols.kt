package com.yenot.atm01.ui.main

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.domain.radar.AircraftSymbol
import com.yenot.atm01.core.domain.radar.RadarTargetMark
import com.yenot.atm01.core.domain.tracking.TrackState

internal data class SymbolInk(val color: Color, val ageMark: Color?)

internal fun symbolInk(mark: RadarTargetMark): SymbolInk {
    val alpha = if (mark.state == TrackState.LOST) 0.48f else 1f
    val base = when {
        mark.confirmedEmergency -> Color(0xFFFF4545)
        mark.state == TrackState.CURRENT -> Color(0xFF59FF55)
        else -> Color(0xFFFFD740)
    }
    val ageMark = Color(0xFFFFD740).copy(alpha = alpha)
        .takeIf { mark.confirmedEmergency && mark.state != TrackState.CURRENT }
    return SymbolInk(base.copy(alpha = alpha), ageMark)
}

@Composable
internal fun AircraftSymbols(marks: List<RadarTargetMark>, modifier: Modifier = Modifier) {
    Canvas(modifier) { drawAircraftSymbols(marks) }
}

internal fun DrawScope.drawAircraftSymbols(marks: List<RadarTargetMark>) {
    val radius = 9.dp.toPx()
    val strokeWidth = 1.4.dp.toPx()
    val stroke = Stroke(strokeWidth / radius)
    for (mark in marks) {
        val ink = symbolInk(mark)
        val paths = glyphs.getValue(mark.symbol)
        val glyph = if (mark.rotationDegrees == null) paths.neutral else paths.directed
        val x = mark.point.xPixels.toFloat()
        val y = mark.point.yPixels.toFloat()
        withTransform({
            translate(x, y)
            rotate(mark.rotationDegrees?.toFloat() ?: 0f, Offset.Zero)
            scale(radius, radius, Offset.Zero)
        }) {
            drawPath(glyph, ink.color, style = stroke)
        }
        ink.ageMark?.let {
            drawLine(it, Offset(x - radius * 0.38f, y + radius * 1.23f),
                Offset(x + radius * 0.38f, y + radius * 1.23f), strokeWidth)
        }
    }
}

private data class Glyph(val directed: Path, val neutral: Path)

private val glyphs by lazy { mapOf(
    AircraftSymbol.AIRPLANE to Glyph(
        Path().apply {
            trace(0f, -1f, 0.22f, -0.55f, 0.25f, -0.14f, 1f, 0.25f, 1f, 0.48f,
                0.25f, 0.21f, 0.22f, 0.59f, 0.5f, 0.85f, 0f, 0.78f, -0.5f, 0.85f,
                -0.22f, 0.59f, -0.25f, 0.21f, -1f, 0.48f, -1f, 0.25f, -0.25f, -0.14f,
                -0.22f, -0.55f, 0f, -1f)
        },
        Path().apply {
            trace(0f, -0.82f, 0.24f, -0.47f, 0.24f, -0.18f, 1f, -0.18f, 1f, 0.18f,
                0.24f, 0.18f, 0.24f, 0.47f, 0f, 0.82f, -0.24f, 0.47f, -0.24f, 0.18f,
                -1f, 0.18f, -1f, -0.18f, -0.24f, -0.18f, -0.24f, -0.47f, 0f, -0.82f)
        }
    ),
    AircraftSymbol.HELICOPTER to Glyph(helicopter(true), helicopter(false)),
    AircraftSymbol.GLIDER to Glyph(
        Path().apply {
            trace(-1f, 0.22f, -0.78f, -0.02f, -0.16f, -0.28f, 0f, -0.83f, 0.16f, -0.28f,
                0.78f, -0.02f, 1f, 0.22f, 0f, 0.04f, -1f, 0.22f)
            trace(0f, 0.04f, 0f, 0.8f)
        },
        Path().apply {
            trace(-1f, 0f, -0.17f, -0.23f, 0f, -0.7f, 0.17f, -0.23f, 1f, 0f,
                0.17f, 0.23f, 0f, 0.7f, -0.17f, 0.23f, -1f, 0f)
        }
    ),
    AircraftSymbol.GROUND_VEHICLE to Glyph(
        Path().apply { square(); trace(-0.3f, -0.13f, 0f, -0.42f, 0.3f, -0.13f) },
        Path().apply { square(); trace(-0.35f, 0f, 0.35f, 0f) }
    ),
    AircraftSymbol.UAV to Glyph(uav(true), uav(false)),
    AircraftSymbol.UNKNOWN to Glyph(
        Path().apply { diamond(); trace(0f, -0.72f, 0f, -0.25f) },
        Path().apply { diamond(); trace(-0.15f, 0f, 0.15f, 0f) }
    )
) }

private fun helicopter(directed: Boolean) = Path().apply {
    addOval(androidx.compose.ui.geometry.Rect(-0.66f, -0.66f, 0.66f, 0.66f))
    trace(-0.97f, 0f, 0.97f, 0f)
    trace(0f, -0.42f, 0f, if (directed) 1f else 0.42f)
    if (directed) trace(-0.23f, 0.9f, 0.23f, 0.9f)
}

private fun uav(directed: Boolean) = Path().apply {
    trace(-0.58f, -0.58f, 0.58f, 0.58f)
    trace(-0.58f, 0.58f, 0.58f, -0.58f)
    for (x in listOf(-0.67f, 0.67f)) for (y in listOf(-0.67f, 0.67f)) {
        addOval(androidx.compose.ui.geometry.Rect(x - 0.23f, y - 0.23f, x + 0.23f, y + 0.23f))
    }
    if (directed) trace(0f, 0f, 0f, -0.9f)
}

private fun Path.square() = trace(-0.8f, -0.62f, 0.8f, -0.62f, 0.8f, 0.62f, -0.8f, 0.62f, -0.8f, -0.62f)
private fun Path.diamond() = trace(0f, -0.85f, 0.85f, 0f, 0f, 0.85f, -0.85f, 0f, 0f, -0.85f)

private fun Path.trace(vararg points: Float) {
    moveTo(points[0], points[1])
    for (index in 2 until points.size step 2) lineTo(points[index], points[index + 1])
}
