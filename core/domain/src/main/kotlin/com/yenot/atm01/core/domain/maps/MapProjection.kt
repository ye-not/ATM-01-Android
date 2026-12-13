package com.yenot.atm01.core.domain.maps

import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.radar.RadarViewport
import com.yenot.atm01.core.domain.radar.ScreenPoint
import com.yenot.atm01.core.model.GeoPoint
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.hypot

sealed interface ProjectedMapGeometry {
    data class Points(val positions: List<ScreenPoint>) : ProjectedMapGeometry
    data class Lines(val segments: List<ScreenSegment>) : ProjectedMapGeometry
    data class Polygon(val exterior: List<ScreenPoint>, val holes: List<List<ScreenPoint>>) : ProjectedMapGeometry
}

data class ScreenSegment(val start: ScreenPoint, val end: ScreenPoint)
data class ProjectedMapFeature(val layer: String, val geometry: ProjectedMapGeometry)

/** Polygon rings stay intact for a rectangular canvas clip, including offscreen vertices of visible rings. */
suspend fun RadarGeometry.projectMap(features: List<MapFeature>): List<ProjectedMapFeature> {
    val context = currentCoroutineContext()

    fun project(position: GeoPoint): ScreenPoint? {
        context.ensureActive()
        return toScreen(position)
    }

    fun farSide(point: ScreenPoint): Boolean =
        hypot(point.xPixels - viewport.center.xPixels, point.yPixels - viewport.center.yPixels) >
            SphericalGeodesy.ANTIPODAL_DISTANCE_METERS * viewport.pixelsPerMeter / 2.0

    fun ring(points: List<GeoPoint>): List<ScreenPoint>? {
        val screen = points.map { project(it) ?: return null }
        if (!viewport.overlaps(screen)) return null
        // A short MVT edge on the far hemisphere must not turn into a bridge across the view.
        if (screen.zipWithNext().any { (a, b) -> farSide(a) && farSide(b) && viewport.clipLine(a, b) != null }) return null
        return screen
    }

    return buildList {
        for ((layer, feature) in features) {
            context.ensureActive()
            val projected = when (feature) {
                is MapGeometry.Points -> ProjectedMapGeometry.Points(
                    feature.positions.mapNotNull { project(it)?.takeIf { point -> point in viewport } }
                ).takeIf { it.positions.isNotEmpty() }
                is MapGeometry.Line -> {
                    val screen = feature.positions.map(::project)
                    val segments = buildList {
                        for (index in 1 until screen.size) {
                            context.ensureActive()
                            val a = screen[index - 1] ?: continue
                            val b = screen[index] ?: continue
                            if (!farSide(a) || !farSide(b)) viewport.clipLine(a, b)?.let(::add)
                        }
                    }
                    ProjectedMapGeometry.Lines(segments).takeIf { it.segments.isNotEmpty() }
                }
                is MapGeometry.Polygon -> ring(feature.exterior)?.let {
                    ProjectedMapGeometry.Polygon(it, feature.holes.mapNotNull(::ring))
                }
            }
            if (projected != null) add(ProjectedMapFeature(layer, projected))
        }
        context.ensureActive()
    }
}

private fun RadarViewport.overlaps(points: List<ScreenPoint>): Boolean =
    points.isNotEmpty() &&
        points.minOf { it.xPixels } <= widthPixels && points.maxOf { it.xPixels } >= 0.0 &&
        points.minOf { it.yPixels } <= heightPixels && points.maxOf { it.yPixels } >= 0.0

/** Liang–Barsky parametric rectangle clip. */
private fun RadarViewport.clipLine(a: ScreenPoint, b: ScreenPoint): ScreenSegment? {
    if (a in this && b in this) return ScreenSegment(a, b)
    val dx = b.xPixels - a.xPixels
    val dy = b.yPixels - a.yPixels
    var entry = 0.0
    var exit = 1.0

    fun keep(direction: Double, distance: Double): Boolean {
        if (direction == 0.0) return distance >= 0.0
        val at = distance / direction
        if (direction < 0.0) entry = maxOf(entry, at) else exit = minOf(exit, at)
        return entry <= exit
    }
    if (!keep(-dx, a.xPixels) || !keep(dx, widthPixels - a.xPixels) ||
        !keep(-dy, a.yPixels) || !keep(dy, heightPixels - a.yPixels)
    ) return null

    fun at(fraction: Double) = ScreenPoint(
        (a.xPixels + dx * fraction).coerceIn(0.0, widthPixels),
        (a.yPixels + dy * fraction).coerceIn(0.0, heightPixels)
    )
    return ScreenSegment(at(entry), at(exit))
}
