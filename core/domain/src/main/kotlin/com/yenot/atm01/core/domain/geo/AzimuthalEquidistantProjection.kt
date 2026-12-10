package com.yenot.atm01.core.domain.geo

import com.yenot.atm01.core.model.GeoPoint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Spherical AEQD centered on [center], with a longitude-based orientation at either pole. */
class AzimuthalEquidistantProjection(
    val center: GeoPoint,
    private val geodesy: Geodesy = SphericalGeodesy
) {
    /** Returns null when the radial distance or direction cannot be represented unambiguously. */
    fun project(point: GeoPoint): PlanePoint? {
        val route = geodesy.inverse(center, point)
        if (route.distanceMeters == 0.0) return PlanePoint(0.0, 0.0)
        if (route.distanceMeters >= SphericalGeodesy.ANTIPODAL_DISTANCE_METERS) return null

        val azimuth = route.initialAzimuthDegrees ?: polarPlaneAzimuth(point) ?: return null
        val radians = Math.toRadians(azimuth)
        val projected = PlanePoint(route.distanceMeters * sin(radians), route.distanceMeters * cos(radians))
        return projected.takeIf { hypot(it.eastMeters, it.northMeters) < SphericalGeodesy.ANTIPODAL_DISTANCE_METERS }
    }

    /** Returns null on or outside the open disk with the antipodal distance as its radius. */
    fun unproject(point: PlanePoint): GeoPoint? {
        val distance = hypot(point.eastMeters, point.northMeters)
        if (distance == 0.0) return center
        if (distance >= SphericalGeodesy.ANTIPODAL_DISTANCE_METERS) return null

        val azimuth = Math.toDegrees(atan2(point.eastMeters, point.northMeters))
        return geodesy.direct(center, azimuth, distance).destination
    }

    private fun polarPlaneAzimuth(point: GeoPoint): Double? {
        val longitudeOffset = normalizeLongitude(point.longitudeDegrees - center.longitudeDegrees)
        return when (center.latitudeDegrees) {
            90.0 -> 180.0 - longitudeOffset
            -90.0 -> longitudeOffset
            else -> null
        }
    }
}
