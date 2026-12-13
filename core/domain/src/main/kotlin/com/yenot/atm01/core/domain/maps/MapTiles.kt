package com.yenot.atm01.core.domain.maps

import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.geo.normalizeLongitude
import com.yenot.atm01.core.domain.radar.RadarEdge
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.model.GeoPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.asinh
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

enum class MapProfile {
    OFF, ATC, GEO, NAV;

    fun next() = entries[(ordinal + 1) % entries.size]

    fun accepts(layer: String) = when (this) {
        OFF -> false
        ATC -> layer == "water" || layer == "boundary" || layer == "fix"
        GEO -> layer in geographicLayers || layer.startsWith("place:")
        NAV -> layer in setOf("water", "fix", "taxiway", "apron")
    }

    companion object {
        private val geographicLayers = setOf("water", "land", "landcover", "buildings", "urban", "minor", "taxiway", "apron", "roads", "transportation", "boundary", "fix")
    }
}

private const val MERCATOR_LIMIT = 85.0511287798066
const val MAX_VISIBLE_TILES = 24

/** All active profiles use the same source LOD. Differences are applied after loading. */
fun RadarGeometry.visibleTiles(profile: MapProfile, zooms: IntRange = 0..12): List<XyzTile> {
    if (profile == MapProfile.OFF) return emptyList()
    require(!zooms.isEmpty() && zooms.first >= 0 && zooms.last <= 22)
    val center = projection.center
    val latitude = center.latitudeDegrees
    val radius = SphericalGeodesy.RADIUS_METERS
    val longitude = center.longitudeDegrees
    val scale = cos(Math.toRadians(latitude.coerceIn(-MERCATOR_LIMIT, MERCATOR_LIMIT)))
    val desired = log2(2 * PI * radius * scale * viewport.pixelsPerMeter / 384).roundToInt()
    var west = 0.0
    var east = 0.0
    var south = latitude
    var north = latitude
    var allLongitudes = false
    // AEQD inverse cannot expand distance. Cover each edge segment by a spherical
    // cap about its midpoint so that extrema between sample points are included.
    val steps = 24
    for (edge in RadarEdge.entries) {
        val length = if (edge == RadarEdge.TOP || edge == RadarEdge.BOTTOM) viewport.widthMeters else viewport.heightMeters
        val angle = length / (2 * steps * radius)
        for (i in 0 until steps) {
            val p = geographicBoundaryPoint(edge, (i + 0.5) / steps) ?: continue
            val lat = p.latitudeDegrees
            south = min(south, lat - Math.toDegrees(angle))
            north = max(north, lat + Math.toDegrees(angle))
            if (abs(lat) + Math.toDegrees(angle) >= 90) allLongitudes = true
            else {
                val half = Math.toDegrees(asin((sin(angle) / cos(Math.toRadians(lat))).coerceIn(0.0, 1.0)))
                val delta = normalizeLongitude(p.longitudeDegrees - longitude)
                west = min(west, delta - half)
                east = max(east, delta + half)
                if (west <= -180 || east >= 180) allLongitudes = true
            }
        }
    }
    if (isVisible(GeoPoint(90.0, longitude))) {
        north = 90.0
        allLongitudes = true
    }
    if (isVisible(GeoPoint(-90.0, longitude))) {
        south = -90.0
        allLongitudes = true
    }
    if (south > MERCATOR_LIMIT || north < -MERCATOR_LIMIT) return emptyList()

    for (zoom in desired.coerceIn(zooms) downTo zooms.first) {
        val n = 1 shl zoom
        fun x(lon: Double) = floor((lon + 180) * n / 360).toInt()
        fun y(lat: Double): Int {
            val radians = Math.toRadians(lat.coerceIn(-MERCATOR_LIMIT, MERCATOR_LIMIT))
            return floor((1 - asinh(tan(radians)) / PI) * n / 2).toInt().coerceIn(0, n - 1)
        }
        val cx = x(longitude)
        val cy = y(latitude)
        val left = if (allLongitudes) cx - n / 2 else x(longitude + west)
        val right = if (allLongitudes) left + n - 1 else min(left + n - 1, x(longitude + east))
        val top = y(north)
        val bottom = y(south)
        if ((right - left + 1L) * (bottom - top + 1) > MAX_VISIBLE_TILES && zoom > zooms.first) continue
        // At the minimum supported zoom bound even the candidate enumeration.
        val xs = max(left, cx - MAX_VISIBLE_TILES)..min(right, cx + MAX_VISIBLE_TILES)
        val ys = max(top, cy - MAX_VISIBLE_TILES)..min(bottom, cy + MAX_VISIBLE_TILES)
        return xs.flatMap { col -> ys.map { row -> col to row } }
            .sortedBy { (col, row) -> (col - cx) * (col - cx) + (row - cy) * (row - cy) }
            .take(MAX_VISIBLE_TILES).map { (col, row) -> XyzTile(zoom, Math.floorMod(col, n), row) }
    }
    return emptyList()
}
