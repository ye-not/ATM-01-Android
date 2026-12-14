package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.radar.RadarTargetMark
import com.yenot.atm01.core.domain.radar.ScreenPoint
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackState
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class TagText(val lines: List<String>, val width: Double, val height: Double)
internal data class TagInput(val key: TrackKey, val mark: RadarTargetMark, val basic: TagText, val full: TagText?)
internal data class TagPlacement(val input: TagInput, val text: TagText, val full: Boolean, val slot: Int,
    val left: Double, val top: Double)
internal data class TagLayoutMetrics(val symbolRadius: Double, val gap: Double, val cellSize: Double)

internal suspend fun placeAircraftTags(
    inputs: List<TagInput>,
    width: Double,
    height: Double,
    metrics: TagLayoutMetrics,
    mode: DataTagMode,
    previous: Map<TrackKey, Int> = emptyMap(),
    priorityKey: TrackKey? = null,
    reserveDebugLegend: Boolean = false,
    attributionHeight: Double = 0.0
): List<TagPlacement> {
    if ((mode == DataTagMode.OFF && priorityKey == null) || inputs.isEmpty()) return emptyList()
    val context = currentCoroutineContext()
    val occupied = TagOccupancy(width, height, metrics.cellSize)
    if (attributionHeight > 0) occupied.fill(0.0,(height-attributionHeight).coerceAtLeast(0.0),width,height)
    if (reserveDebugLegend) occupied.fill((width - 48 * metrics.cellSize).coerceAtLeast(0.0), 0.0,
        width, (6 * metrics.cellSize).coerceAtMost(height))
    for (input in inputs) {
        context.ensureActive()
        val p = input.mark.point
        val radius = metrics.symbolRadius
        occupied.fill(p.xPixels - radius, p.yPixels - radius, p.xPixels + radius, p.yPixels + radius)
    }
    val ordered = inputs.sortedWith(compareByDescending<TagInput> { it.key == priorityKey }
        .thenByDescending { it.mark.confirmedEmergency }
        .thenBy { when (it.mark.state) {
            TrackState.CURRENT -> 0
            TrackState.STALE -> 1
            TrackState.LOST -> 2
        } }
        .thenBy { it.key.sourceId }.thenBy { it.key.kind }.thenBy { it.key.value })
    return buildList {
        for (input in ordered) {
            context.ensureActive()
            if (mode == DataTagMode.OFF && input.key != priorityKey) continue
            fun fit(text: TagText, full: Boolean): TagPlacement? {
                val preferred = previous[input.key]
                fun trySlot(slot: Int): TagPlacement? {
                    val (left, top) = tagOrigin(input.mark.point, text, slot, metrics)
                    val right = left + text.width
                    val bottom = top + text.height
                    if (!occupied.isFree(left, top, right, bottom)) return null
                    occupied.fill(left, top, right, bottom)
                    return TagPlacement(input, text, full, slot, left, top)
                }
                if (preferred != null) trySlot(preferred)?.let { return it }
                for (slot in 0 until 8) {
                    if (slot != preferred) trySlot(slot)?.let { return it }
                }
                return null
            }
            val full = input.full
            val placement = when {
                input.key == priorityKey && full != null -> fit(full, true) ?: run {
                    val (x, y) = tagOrigin(input.mark.point, full, 0, metrics)
                    val left = x.coerceIn(0.0, (width - full.width).coerceAtLeast(0.0))
                    val top = y.coerceIn(0.0, (height - attributionHeight - full.height).coerceAtLeast(0.0))
                    occupied.fill(left, top, left + full.width, top + full.height)
                    TagPlacement(input, full, true, 0, left, top)
                }
                mode == DataTagMode.FULL && full != null -> fit(full, true) ?: fit(input.basic, false)
                else -> fit(input.basic, false)
            }
            if (placement != null) add(placement)
        }
        context.ensureActive()
    }
}

private fun tagOrigin(point: ScreenPoint, text: TagText, slot: Int, metrics: TagLayoutMetrics): Pair<Double, Double> {
    val distance = metrics.symbolRadius + metrics.gap * if (slot < 4) 1 else 3
    val left = when (slot % 4) {
        0 -> point.xPixels + distance
        1 -> point.xPixels - distance - text.width
        else -> point.xPixels - text.width / 2
    }
    val top = when (slot % 4) {
        0, 1 -> point.yPixels - text.height / 2
        2 -> point.yPixels - distance - text.height
        else -> point.yPixels + distance
    }
    return left to top
}

/** Conservative pixel grid. A shared cell is treated as a collision, including at a cell boundary. */
private class TagOccupancy(private val width: Double, private val height: Double, private val cell: Double) {
    private val columns = ceil(width / cell).toInt() + 1
    private val rows = ceil(height / cell).toInt() + 1
    private val taken = BooleanArray(columns * rows)

    private fun x(value: Double) = floor(value / cell).toInt().coerceIn(0, columns - 1)
    private fun y(value: Double) = floor(value / cell).toInt().coerceIn(0, rows - 1)

    fun fill(left: Double, top: Double, right: Double, bottom: Double) {
        val first = x(left)
        val last = x(right)
        for (row in y(top)..y(bottom)) taken.fill(true, row * columns + first, row * columns + last + 1)
    }

    fun isFree(left: Double, top: Double, right: Double, bottom: Double): Boolean {
        if (left < 0 || top < 0 || right > width || bottom > height) return false
        val first = x(left)
        val last = x(right)
        for (row in y(top)..y(bottom)) {
            for (column in first..last) if (taken[row * columns + column]) return false
        }
        return true
    }
}
