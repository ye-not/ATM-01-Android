package com.yenot.atm01.core.domain.geo

import com.yenot.atm01.core.model.GeoPoint
import kotlin.math.PI
import kotlin.math.abs
import net.sf.geographiclib.GeoMath
import net.sf.geographiclib.Geodesic
import net.sf.geographiclib.Pair

/** Mean Earth sphere used by Radar Core. */
object SphericalGeodesy : Geodesy {
    internal const val RADIUS_METERS = 6_371_008.8
    internal const val ANTIPODAL_DISTANCE_METERS = PI * RADIUS_METERS
    private val sphere = Geodesic(RADIUS_METERS, 0.0)

    override fun direct(start: GeoPoint, azimuthDegrees: Double, distanceMeters: Double): DirectGeodesic {
        val azimuth = normalizeAzimuth(azimuthDegrees)
        require(distanceMeters.isFinite() && distanceMeters >= 0.0) { "Distance must be finite and nonnegative" }
        if (distanceMeters == 0.0) {
            return DirectGeodesic(GeoPoint(start.latitudeDegrees, normalizeLongitude(start.longitudeDegrees)), null)
        }

        val result = sphere.Direct(start.latitudeDegrees, start.longitudeDegrees, azimuth, distanceMeters)
        // A computed pole can land one representable latitude below 90 degrees after rounding.
        val latitude = if (abs(result.lat2) >= Math.nextDown(90.0)) Math.copySign(90.0, result.lat2) else result.lat2
        val destination = GeoPoint(latitude, normalizeLongitude(result.lon2))
        return DirectGeodesic(destination, if (destination.isPole) null else normalizeAzimuth(result.azi2))
    }

    override fun inverse(start: GeoPoint, end: GeoPoint): InverseGeodesic {
        val longitudeDifference = Pair()
        GeoMath.AngDiff(longitudeDifference, start.longitudeDegrees, end.longitudeDegrees)
        // The residual distinguishes exact coincidence or opposition from a rounded longitude difference.
        val exactDifference = longitudeDifference.second == 0.0
        if (start.latitudeDegrees == end.latitudeDegrees &&
            (start.isPole || exactDifference && longitudeDifference.first == 0.0)
        ) {
            return InverseGeodesic(0.0, null, null)
        }
        if (start.latitudeDegrees == -end.latitudeDegrees &&
            (start.isPole || exactDifference && abs(longitudeDifference.first) == 180.0)
        ) {
            return InverseGeodesic(ANTIPODAL_DISTANCE_METERS, null, null)
        }

        val result = sphere.Inverse(start.latitudeDegrees, start.longitudeDegrees, end.latitudeDegrees, end.longitudeDegrees)
        return InverseGeodesic(
            distanceMeters = result.s12,
            initialAzimuthDegrees = if (start.isPole) null else normalizeAzimuth(result.azi1),
            finalAzimuthDegrees = if (end.isPole) null else normalizeAzimuth(result.azi2)
        )
    }

    private val GeoPoint.isPole: Boolean get() = abs(latitudeDegrees) == 90.0
}
