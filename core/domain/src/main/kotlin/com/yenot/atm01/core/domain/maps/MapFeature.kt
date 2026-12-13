package com.yenot.atm01.core.domain.maps

import com.yenot.atm01.core.domain.geo.normalizeLongitude
import com.yenot.atm01.core.model.GeoPoint
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

data class XyzTile(val zoom: Int, val x: Int, val y: Int) {
    init {
        require(zoom in 0..22)
        val size = 1 shl zoom
        require(x in 0 until size && y in 0 until size)
    }

    internal fun toGeographic(localX: Double, localY: Double, extent: Int): GeoPoint {
        val size = (1 shl zoom).toDouble()
        val longitude = normalizeLongitude((x + localX / extent) / size * 360.0 - 180.0)
        val worldY = ((y + localY / extent) / size).coerceIn(0.0, 1.0)
        val latitude = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * worldY))))
        return GeoPoint(latitude, longitude)
    }
}

data class MapFeature(val layer: String, val geometry: MapGeometry)

sealed interface MapGeometry {
    data class Points(val positions: List<GeoPoint>) : MapGeometry
    data class Line(val positions: List<GeoPoint>) : MapGeometry
    data class Polygon(val exterior: List<GeoPoint>, val holes: List<List<GeoPoint>>) : MapGeometry
}
