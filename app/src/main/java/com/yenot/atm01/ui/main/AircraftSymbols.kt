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
            if (mark.symbol in outlined) drawPath(glyph, ink.color, style = stroke)
            else drawPath(glyph, ink.color)
        }
        ink.ageMark?.let {
            drawLine(it, Offset(x - radius * 0.38f, y + radius * 1.23f),
                Offset(x + radius * 0.38f, y + radius * 1.23f), strokeWidth)
        }
    }
}

private data class Glyph(val directed: Path, val neutral: Path)

private val outlined = setOf(AircraftSymbol.GROUND_VEHICLE, AircraftSymbol.UAV, AircraftSymbol.UNKNOWN)

private fun plane(size: Float, sweep: Float, width: Float = .14f): Glyph {
    fun path(directed: Boolean) = Path().apply {
        if (!directed) {
            addRoundRect(androidx.compose.ui.geometry.RoundRect(
                androidx.compose.ui.geometry.Rect(-width * size,-.86f * size,width * size,.86f * size),
                androidx.compose.ui.geometry.CornerRadius(width * size)))
            addRect(androidx.compose.ui.geometry.Rect(-size,-width * size,size,width * size))
            return@apply
        }
        val tail = .35f
        val edge = sweep
        val points = floatArrayOf(0f,-1f,width,-.76f,width,-.28f,1f,edge-.14f,1f,edge+.06f,
            width,.1f,width*.7f,.63f,tail,.77f,tail,.93f,0f,.84f)
        for (i in points.indices step 2) {
            if (i == 0) moveTo(0f,-size) else lineTo(points[i]*size,points[i+1]*size)
        }
        for (i in points.size-4 downTo 0 step 2) lineTo(-points[i]*size,points[i+1]*size)
        close()
    }
    return Glyph(path(true),path(false))
}

private val glyphs by lazy { mapOf(
    AircraftSymbol.LIGHT to plane(.80f,0f),
    AircraftSymbol.MEDIUM to plane(.94f,.31f),
    AircraftSymbol.HEAVY to plane(1.06f,.39f,.18f),
    AircraftSymbol.AIRPLANE to plane(.9f,.16f),
    AircraftSymbol.GLIDER to plane(1f,-.05f,.075f),
    AircraftSymbol.HELICOPTER to Glyph(helicopter(true), helicopter(false)),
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
    fillType = androidx.compose.ui.graphics.PathFillType.NonZero
    addOval(androidx.compose.ui.geometry.Rect(-.3f,-.51f,.3f,.42f))
    for (dx in listOf(-1f,1f)) for (dy in listOf(-1f,1f)) {
        val x = dx*.71f
        val y = dy*.71f
        val w = .065f
        trace(-y*w,x*w,x-y*w,y+x*w,x+y*w,y-x*w,y*w,-x*w)
        close()
    }
    if (directed) {
        addRect(androidx.compose.ui.geometry.Rect(-.08f,.25f,.08f,1f))
        addRect(androidx.compose.ui.geometry.Rect(-.25f,.85f,.25f,.96f))
    }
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
