package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.geo.AzimuthalEquidistantProjection
import com.yenot.atm01.core.domain.geo.Geodesy
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.model.GeoPoint

enum class RadarEdge { TOP, RIGHT, BOTTOM, LEFT }

/** Composes geographic projection and screen geometry for a rectangular radar area. */
class RadarGeometry(
    center: GeoPoint,
    widthPixels: Double,
    heightPixels: Double,
    rangeMeters: Double,
    internal val geodesy: Geodesy = SphericalGeodesy
) {
    val projection = AzimuthalEquidistantProjection(center, geodesy)
    val viewport = RadarViewport(widthPixels, heightPixels, rangeMeters)

    /** Returns the screen position without filtering offscreen points. */
    fun toScreen(point: GeoPoint): ScreenPoint? = projection.project(point)?.let(viewport::toScreen)

    fun toGeographic(point: ScreenPoint): GeoPoint? = projection.unproject(viewport.toPlane(point))

    fun isVisible(point: GeoPoint): Boolean = toScreen(point)?.let { it in viewport } ?: false

    /** Samples an edge clockwise (0..1, inclusive). Null denotes the AEQD boundary or exterior. */
    fun geographicBoundaryPoint(edge: RadarEdge, fraction: Double): GeoPoint? {
        require(fraction in 0.0..1.0) { "Boundary fraction must be within [0, 1]" }
        val width = viewport.widthPixels
        val height = viewport.heightPixels
        val point = when (edge) {
            RadarEdge.TOP -> ScreenPoint(fraction * width, 0.0)
            RadarEdge.RIGHT -> ScreenPoint(width, fraction * height)
            RadarEdge.BOTTOM -> ScreenPoint((1.0 - fraction) * width, height)
            RadarEdge.LEFT -> ScreenPoint(0.0, (1.0 - fraction) * height)
        }
        return toGeographic(point)
    }
}
