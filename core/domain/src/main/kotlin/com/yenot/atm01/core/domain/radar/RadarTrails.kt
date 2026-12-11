package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.geo.PlanePoint
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.model.GeoPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import com.yenot.atm01.core.domain.tracking.HistoricalFix
import com.yenot.atm01.core.domain.tracking.TrackHistorySnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import java.time.Instant
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class RadarTrailMode(val seconds: Long, val label: String) {
    OFF(0, "OFF"), MINUTE_1(60, "1 MIN"), MINUTES_5(300, "5 MIN"), MINUTES_10(600, "10 MIN"),
    MINUTES_15(900, "15 MIN")
}

data class RadarTrailMark(val point: ScreenPoint, val observedAt: Instant)

private class TrailExtent(center: GeoPoint, viewport: RadarViewport, padding: Double) {
    private val latitude = Math.toRadians(center.latitudeDegrees)
    private val longitude = Math.toRadians(center.longitudeDegrees)
    private val centerSin = sin(latitude)
    private val centerCos = cos(latitude)
    private val eastLimit = (viewport.center.xPixels + padding) / viewport.pixelsPerMeter + 1.0
    private val northLimit = (viewport.center.yPixels + padding) / viewport.pixelsPerMeter + 1.0
    private val cornerLimit = hypot(eastLimit, northLimit)
    private val chordLimit = 2 * sin(minOf(PI, cornerLimit / SphericalGeodesy.RADIUS_METERS) / 2)

    fun contains(point: GeoPoint): Boolean {
        val lat = Math.toRadians(point.latitudeDegrees)
        val delta = Math.toRadians(point.longitudeDegrees) - longitude
        val pointCos = cos(lat)
        val latitudeChord = sin((lat - latitude) / 2)
        val longitudeChord = sin(delta / 2)
        if (4 * (latitudeChord * latitudeChord + centerCos * pointCos * longitudeChord * longitudeChord) >
            chordLimit * chordLimit) return false
        // AEQD expands the tangent components by c / sin(c), which is at least one.
        val projectedEast = pointCos * sin(delta) * SphericalGeodesy.RADIUS_METERS
        val projectedNorth = (centerCos * sin(lat) - centerSin * pointCos * cos(delta)) *
            SphericalGeodesy.RADIUS_METERS
        return abs(projectedEast) <= eastLimit && abs(projectedNorth) <= northLimit
    }
}

internal class TrailProjection(
    val fixes: List<HistoricalFix>,
    val planes: Array<PlanePoint?>,
    val computed: BooleanArray,
    val count: Int
)

data class TrailPreparationStats(val outside: Int, val projections: Int, val cached: Int)

class PreparedRadarTrails internal constructor(
    private val geometry: RadarGeometry,
    private val history: TrackHistorySnapshot,
    private val projected: Map<TrackKey, TrailProjection>,
    private val marks: List<RadarTrailMark>,
    internal val windowSeconds: Long,
    internal val padding: Double,
    internal val cellPixels: Double,
    val stats: TrailPreparationStats,
    val hiddenTracks: Set<TrackKey>
) {
    fun marksFor(geometry: RadarGeometry?, history: TrackHistorySnapshot?): List<RadarTrailMark> =
        if (this.geometry === geometry && this.history === history) marks else emptyList()

    internal fun matches(geometry: RadarGeometry, history: TrackHistorySnapshot): Boolean =
        this.geometry === geometry && this.history === history

    fun hasCenterOf(geometry: RadarGeometry): Boolean =
        this.geometry.projection.center == geometry.projection.center && this.geometry.geodesy === geometry.geodesy

    internal fun reuse(geometry: RadarGeometry): Map<TrackKey, TrailProjection> =
        if (hasCenterOf(geometry)) projected else emptyMap()
}

suspend fun RadarGeometry.prepareTrails(
    history: TrackHistorySnapshot,
    previous: PreparedRadarTrails? = null,
    mode: RadarTrailMode = RadarTrailMode.MINUTES_15,
    paddingPixels: Double = 0.0,
    cellPixels: Double = 0.0,
    spatialFilter: Boolean = true,
    hiddenTracks: Set<TrackKey> = emptySet()
): PreparedRadarTrails {
    val context = currentCoroutineContext()
    context.ensureActive()
    if (previous != null && previous.matches(this, history) && previous.windowSeconds == mode.seconds &&
        previous.padding == paddingPixels && previous.cellPixels == cellPixels && previous.hiddenTracks == hiddenTracks) return previous
    val reusable = previous?.reuse(this).orEmpty()
    val projected = HashMap<TrackKey, TrailProjection>()
    val effectiveCell = if (cellPixels > 0) maxOf(cellPixels, viewport.widthPixels / 2048, viewport.heightPixels / 2048) else 0.0
    val columns = if (effectiveCell > 0) floor((viewport.widthPixels + 2 * paddingPixels) / effectiveCell).toInt() + 1 else 0
    val rows = if (effectiveCell > 0) floor((viewport.heightPixels + 2 * paddingPixels) / effectiveCell).toInt() + 1 else 0
    val grid = arrayOfNulls<RadarTrailMark>(columns * rows)
    val exact = HashMap<ScreenPoint, RadarTrailMark>()
    val cutoff = history.asOf.minusSeconds(mode.seconds)
    val extent = if (spatialFilter && geodesy === SphericalGeodesy)
        TrailExtent(projection.center, viewport, paddingPixels) else null
    var outside = 0
    var projections = 0
    var cachedCount = 0
    if (mode != RadarTrailMode.OFF) for ((key, fixes) in history.tracks) {
        val previousTrack = reusable[key]
        val unchanged = previousTrack?.fixes === fixes
        // Hidden tracks retain reusable projection data but cannot occupy a display cell.
        if (key in hiddenTracks) {
            if (unchanged) projected[key] = requireNotNull(previousTrack)
            continue
        }
        val oldIndices = if (previousTrack != null && !unchanged)
            previousTrack.fixes.withIndex().associate { it.value to it.index } else emptyMap()
        var planes = if (unchanged) requireNotNull(previousTrack).planes else arrayOfNulls(fixes.size)
        var computed = if (unchanged) requireNotNull(previousTrack).computed else BooleanArray(fixes.size)
        var ownsArrays = !unchanged
        var count = if (unchanged) requireNotNull(previousTrack).count else 0
        for ((index, fix) in fixes.withIndex()) {
            context.ensureActive()
            if (!unchanged) {
                val oldIndex = oldIndices[fix]
                if (oldIndex != null && requireNotNull(previousTrack).computed[oldIndex]) {
                    planes[index] = previousTrack.planes[oldIndex]
                    computed[index] = true
                    count++
                }
            }
            if (fix.observedAt < cutoff) continue
            if (!computed[index]) {
                if (extent?.contains(fix.coordinates) == false) {
                    outside++
                    continue
                }
                if (!ownsArrays) {
                    planes = planes.copyOf()
                    computed = computed.copyOf()
                    ownsArrays = true
                }
                projections++
                planes[index] = projection.project(fix.coordinates)
                computed[index] = true
                count++
            }
            val plane = planes[index] ?: continue
            val screen = viewport.toScreen(plane)
            if (screen.xPixels !in -paddingPixels..viewport.widthPixels + paddingPixels ||
                screen.yPixels !in -paddingPixels..viewport.heightPixels + paddingPixels) continue
            if (columns == 0) {
                if (exact[screen]?.observedAt?.let { it >= fix.observedAt } != true)
                    exact[screen] = RadarTrailMark(screen, fix.observedAt)
            } else {
                val column = ((screen.xPixels + paddingPixels) / effectiveCell).toInt().coerceIn(0, columns - 1)
                val row = ((screen.yPixels + paddingPixels) / effectiveCell).toInt().coerceIn(0, rows - 1)
                val cell = row * columns + column
                if (grid[cell]?.observedAt?.let { it >= fix.observedAt } != true)
                    grid[cell] = RadarTrailMark(screen, fix.observedAt)
            }
        }
        if (count > 0) projected[key] = if (ownsArrays) TrailProjection(fixes, planes, computed, count)
            else requireNotNull(previousTrack)
        cachedCount += count
    }
    context.ensureActive()
    return PreparedRadarTrails(this, history, projected, if (columns == 0) exact.values.toList() else grid.filterNotNull(), mode.seconds,
        paddingPixels, cellPixels, TrailPreparationStats(outside, projections, cachedCount), hiddenTracks)
}

/** Brightness is computed from elapsed source time independently of geographic projection. */
fun RadarTrailMode.opacity(ageSeconds: Double): Float =
    if (this == RadarTrailMode.OFF || !ageSeconds.isFinite() || ageSeconds < 0 || ageSeconds > seconds) 0f
    else (0.12 + 0.43 * (1.0 - ageSeconds / seconds)).toFloat()
