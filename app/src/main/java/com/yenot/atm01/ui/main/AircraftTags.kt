package com.yenot.atm01.ui.main

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.yenot.atm01.core.designsystem.theme.AtmDimensions
import com.yenot.atm01.core.designsystem.theme.AtmTypography
import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.radar.RadarTargetMark
import com.yenot.atm01.core.domain.radar.RadarViewport
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.model.Aircraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.hypot

internal data class TagStyle(val textPixels: Float, val padding: Double, val metrics: TagLayoutMetrics) {
    fun newPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = textPixels
    }
}

private data class TagFields(
    val callsign: String?, val registration: String?, val icao24: String?,
    val barometric: Double?, val geometric: Double?, val speed: Double?, val vertical: Double?
) {
    constructor(aircraft: Aircraft) : this(
        aircraft.flight?.callsign, aircraft.identity.registration, aircraft.identity.icao24,
        aircraft.position?.barometricAltitudeMeters, aircraft.position?.geometricAltitudeMeters,
        aircraft.motion.groundSpeedMetersPerSecond, aircraft.motion.verticalRateMetersPerSecond
    )
}

private data class MeasuredTag(val fields: TagFields, val basic: TagText, val full: TagText?)

internal class TagPresentation(
    val marks: List<RadarTargetMark>,
    val airspace: AirspaceSnapshot,
    val viewport: RadarViewport
)

internal class PreparedAircraftTags private constructor(
    val presentation: TagPresentation,
    val mode: DataTagMode,
    val units: TagUnits,
    val style: TagStyle,
    val placements: List<TagPlacement>,
    private val measured: Map<TrackKey, MeasuredTag>
) {
    val fullCount = placements.count { it.full }

    companion object {
        suspend fun prepare(
            presentation: TagPresentation,
            mode: DataTagMode,
            units: TagUnits,
            style: TagStyle,
            previous: PreparedAircraftTags?,
            reserveDebugLegend: Boolean,
            priorityKey: TrackKey? = null
        ): PreparedAircraftTags {
            val sameSource = previous?.takeIf {
                it.presentation.airspace.status?.sourceId == presentation.airspace.status?.sourceId
            }
            val reusable = sameSource?.takeIf { it.units == units && it.style == style }?.measured.orEmpty()
            val measured = HashMap<TrackKey, MeasuredTag>()
            // Keep measurements for retained tracks while they are offscreen.
            val context = currentCoroutineContext()
            for ((key, entry) in reusable) {
                context.ensureActive()
                if (key in presentation.airspace.targets) measured[key] = entry
            }
            val paint = style.newPaint()
            val inputs = ArrayList<TagInput>(presentation.marks.size)
            for (mark in presentation.marks) {
                context.ensureActive()
                val key = mark.key ?: continue
                val track = presentation.airspace.targets[key] ?: continue
                val observation = track.positionObservation ?: continue
                val fields = TagFields(observation)
                val full = mode == DataTagMode.FULL || key == priorityKey
                val cached = measured[key]?.takeIf { it.fields == fields }
                val entry = if (cached != null && (!full || cached.full != null)) cached else {
                    val lines = formatTag(observation, units, full)
                    val basic = cached?.basic ?: measureTag(paint, lines.take(2), style.padding)
                    MeasuredTag(fields, basic, if (full) measureTag(paint, lines, style.padding) else null)
                }
                measured[key] = entry
                inputs += TagInput(key, mark, entry.basic, entry.full)
            }
            val viewport = presentation.viewport
            val slots = sameSource?.placements?.associate { it.input.key to it.slot }.orEmpty()
            val placements = placeAircraftTags(inputs, viewport.widthPixels, viewport.heightPixels, style.metrics,
                mode, slots, priorityKey, reserveDebugLegend)
            context.ensureActive()
            return PreparedAircraftTags(presentation, mode, units, style, placements, measured)
        }
    }
}

internal fun measureTag(paint: Paint, lines: List<String>, padding: Double): TagText {
    val font = paint.fontMetrics
    val lineHeight = font.bottom - font.top
    return TagText(lines, ceil(lines.maxOf { paint.measureText(it) }.toDouble()) + 2 * padding,
        ceil((lineHeight * lines.size).toDouble()) + 2 * padding)
}

@Composable
internal fun rememberAircraftTags(
    presentation: TagPresentation?,
    mode: DataTagMode,
    units: TagUnits,
    testData: Boolean,
    sourceId: String?,
    hasTargets: Boolean
): PreparedAircraftTags? {
    val density = LocalDensity.current
    val style = with(density) {
        TagStyle(AtmTypography.InstrumentLabel.fontSize.toPx(), 2.dp.toPx().toDouble(),
            TagLayoutMetrics(11.dp.toPx().toDouble(), AtmDimensions.SpaceXs.toPx().toDouble(),
                AtmDimensions.SpaceXs.toPx().toDouble()))
    }
    var prepared by remember(sourceId, hasTargets, mode == DataTagMode.OFF) { mutableStateOf<PreparedAircraftTags?>(null) }
    LaunchedEffect(presentation, mode, units, style, testData) {
        if (mode == DataTagMode.OFF || presentation == null) return@LaunchedEffect
        val previous = prepared
        val result = withContext(Dispatchers.Default) {
            PreparedAircraftTags.prepare(presentation, mode, units, style, previous, testData)
        }
        ensureActive()
        prepared = result
    }
    return prepared?.takeIf { mode != DataTagMode.OFF && it.presentation === presentation &&
        it.mode == mode && it.units == units && it.style == style }
}

@Composable
internal fun AircraftTags(tags: PreparedAircraftTags, modifier: Modifier) {
    val paint = remember(tags.style) { tags.style.newPaint() }
    Canvas(modifier.testTag("aircraftTags")) { drawAircraftTags(tags, paint) }
}

internal fun DrawScope.drawAircraftTags(tags: PreparedAircraftTags, paint: Paint) {
    val style = tags.style
    val font = paint.fontMetrics
    val lineHeight = font.bottom - font.top
    for (tag in tags.placements) {
        val mark = tag.input.mark
        val ink = symbolInk(mark)
        val left = tag.left.toFloat()
        val top = tag.top.toFloat()
        if (tag.slot >= 4) {
            val point = mark.point
            val x = point.xPixels.coerceIn(tag.left, tag.left + tag.text.width)
            val y = point.yPixels.coerceIn(tag.top, tag.top + tag.text.height)
            val length = hypot(x - point.xPixels, y - point.yPixels)
            val start = style.metrics.symbolRadius / length
            drawLine(ink.color, Offset((point.xPixels + (x - point.xPixels) * start).toFloat(),
                (point.yPixels + (y - point.yPixels) * start).toFloat()), Offset(x.toFloat(), y.toFloat()), 1.dp.toPx())
        }
        ink.ageMark?.let { color ->
            drawLine(color, Offset(left, top), Offset(left + tag.text.width.toFloat(), top), 1.dp.toPx())
        }
        paint.color = ink.color.toArgb()
        drawIntoCanvas { canvas ->
            tag.text.lines.forEachIndexed { index, text ->
                canvas.nativeCanvas.drawText(text, left + style.padding.toFloat(),
                    top + style.padding.toFloat() - font.top + index * lineHeight, paint)
            }
        }
    }
}
