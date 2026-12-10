package com.yenot.atm01.core.domain.geo

import com.yenot.atm01.core.domain.units.metersToNauticalMiles
import com.yenot.atm01.core.domain.units.nauticalMilesToMeters
import com.yenot.atm01.core.model.GeoPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val EARTH_RADIUS = 6_371_008.8
private const val DISTANCE_TOLERANCE = 0.1
private const val AZIMUTH_TOLERANCE = 0.0001

class SphericalGeodesyTest {
    private val sphere: Geodesy = SphericalGeodesy
    private val origin = GeoPoint(0.0, 0.0)

    @Test
    fun normalizesAnglesAtBoundaries() {
        for ((input, expected) in listOf(
            180.0 to -180.0, -180.0 to -180.0, 540.0 to -180.0,
            -181.0 to 179.0, 181.0 to -179.0, 720.0 to 0.0, -0.0 to 0.0
        )) {
            assertEquals(expected, normalizeLongitude(input), 0.0)
        }
        for ((input, expected) in listOf(
            360.0 to 0.0, -720.0 to 0.0, -1.0 to 359.0,
            361.0 to 1.0, -0.0 to 0.0, -Double.MIN_VALUE to 0.0
        )) {
            assertEquals(expected, normalizeAzimuth(input), 0.0)
        }
        assertTrue(normalizeLongitude(Double.MAX_VALUE) in -180.0..<180.0)
        assertTrue(normalizeAzimuth(-Double.MAX_VALUE) in 0.0..<360.0)
    }

    @Test
    fun rejectsNegativeDistanceAndNonfiniteInput() {
        assertThrows(IllegalArgumentException::class.java) { sphere.direct(origin, 0.0, -1.0) }
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { normalizeLongitude(value) }
            assertThrows(IllegalArgumentException::class.java) { normalizeAzimuth(value) }
            assertThrows(IllegalArgumentException::class.java) { sphere.direct(origin, value, 0.0) }
            assertThrows(IllegalArgumentException::class.java) { sphere.direct(origin, 0.0, value) }
        }
    }

    @Test
    fun coincidentPointsHaveNoAzimuthsAndZeroTravelKeepsPosition() {
        val point = GeoPoint(38.0, 180.0)
        assertEquals(InverseGeodesic(0.0, null, null), sphere.inverse(point, point))
        assertEquals(InverseGeodesic(0.0, null, null), sphere.inverse(point, GeoPoint(38.0, -180.0)))
        assertEquals(DirectGeodesic(GeoPoint(38.0, -180.0), null), sphere.direct(point, 100.0, 0.0))
    }

    @Test
    fun followsAllCardinalDirectionsWithTrueForwardAzimuths() {
        for ((azimuth, end) in listOf(
            0.0 to GeoPoint(1.0, 0.0), 90.0 to GeoPoint(0.0, 1.0),
            180.0 to GeoPoint(-1.0, 0.0), 270.0 to GeoPoint(0.0, -1.0)
        )) {
            assertRoute(origin, end, EARTH_RADIUS * PI / 180, azimuth)
        }
    }

    @Test
    fun crossesEquatorAndPrimeMeridian() {
        val arc = EARTH_RADIUS * PI / 180
        assertRoute(GeoPoint(-0.5, 37.0), GeoPoint(0.5, 37.0), arc, 0.0)
        assertRoute(GeoPoint(0.0, -0.5), GeoPoint(0.0, 0.5), arc, 90.0)
    }

    @Test
    fun crossesDateLineInBothDirectionsAndReturnsNormalizedLongitudes() {
        val east = GeoPoint(0.0, 179.5)
        val west = GeoPoint(0.0, -179.5)
        val arc = EARTH_RADIUS * PI / 180
        assertRoute(east, west, arc, 90.0)
        assertRoute(west, east, arc, 270.0)
        assertEquals(-180.0, sphere.direct(east, 90.0, arc / 2).destination.longitudeDegrees, 0.0)
    }

    @Test
    fun reportsOnlyNonpolarAzimuthsAndHandlesDepartureAndArrivalAtBothPoles() {
        val quarterCircle = PI * EARTH_RADIUS / 2
        for ((latitude, heading) in listOf(90.0 to 0.0, -90.0 to 180.0)) {
            val pole = GeoPoint(latitude, 0.0)
            assertEquals(InverseGeodesic(0.0, null, null), sphere.inverse(pole, GeoPoint(latitude, 140.0)))
            val toPole = sphere.inverse(origin, pole)
            assertEquals(quarterCircle, toPole.distanceMeters, DISTANCE_TOLERANCE)
            assertAzimuth(heading, toPole.initialAzimuthDegrees)
            assertNull(toPole.finalAzimuthDegrees)
            val fromPole = sphere.inverse(pole, origin)
            assertNull(fromPole.initialAzimuthDegrees)
            assertAzimuth(heading + 180.0, fromPole.finalAzimuthDegrees)
            val landing = sphere.direct(origin, heading, quarterCircle)
            assertPosition(pole, landing.destination)
            assertNull(landing.finalAzimuthDegrees)
            assertPosition(origin, sphere.direct(pole, heading + 180.0, quarterCircle).destination)
        }
    }

    @Test
    fun exactAntipodesHaveDistanceAndNoUniqueInverseAzimuths() {
        for ((start, end) in listOf(
            GeoPoint(37.0, 15.0) to GeoPoint(-37.0, -165.0),
            GeoPoint(90.0, 89.0) to GeoPoint(-90.0, 29.0),
            origin to GeoPoint(0.0, 180.0)
        )) {
            val inverse = sphere.inverse(start, end)
            assertEquals(PI * EARTH_RADIUS, inverse.distanceMeters, DISTANCE_TOLERANCE)
            assertNull(inverse.initialAzimuthDegrees)
            assertNull(inverse.finalAzimuthDegrees)
        }
        val directed = sphere.direct(origin, 90.0, PI * EARTH_RADIUS)
        assertPosition(GeoPoint(0.0, -180.0), directed.destination)
        assertAzimuth(90.0, directed.finalAzimuthDegrees)
    }

    @Test
    fun nearlyAntipodalPointsKeepTheirUniqueAzimuths() {
        val start = GeoPoint(32.0, -0.00005)
        val end = GeoPoint(-32.00013, 179.99985)
        val oracle = analyticInverse(start, end)
        val actual = sphere.inverse(start, end)
        assertEquals(oracle.distance, actual.distanceMeters, DISTANCE_TOLERANCE)
        assertAzimuth(oracle.initialAzimuth, actual.initialAzimuthDegrees)
        assertAzimuth(oracle.finalAzimuth, actual.finalAzimuthDegrees)
        assertPosition(end, sphere.direct(start, requireNotNull(actual.initialAzimuthDegrees), actual.distanceMeters).destination)
        val roundedDifference = sphere.inverse(GeoPoint(0.0, 1e-14), GeoPoint(0.0, 180.0))
        assertAzimuth(90.0, roundedDifference.initialAzimuthDegrees)
    }

    @Test
    fun resolvesCentimeterDistanceAndEveryRadarRange() {
        val meters = listOf(0.01) +
            listOf(1, 2, 5, 10, 20, 40, 80, 160, 320).map {
                val distance = nauticalMilesToMeters(it.toDouble())
                assertEquals(it * 1852.0, distance, 0.0)
                assertEquals(it.toDouble(), metersToNauticalMiles(distance), 0.0)
                distance
            } + listOf(2, 4, 10, 20, 40, 80, 160, 320, 640).map { it * 1000.0 }
        for (distance in meters) {
            assertRoute(origin, GeoPoint(0.0, Math.toDegrees(distance / EARTH_RADIUS)), distance, 90.0)
        }
        assertEquals(0.75, metersToNauticalMiles(nauticalMilesToMeters(0.75)), 0.0)
    }

    @Test
    fun intercontinentalRoutesMatchIndependentVectorOracleAndAreSymmetric() {
        assertInverse(GeoPoint(51.5, -0.12), GeoPoint(35.68, 139.69))
        assertInverse(GeoPoint(55.75, 37.62), GeoPoint(-33.87, 151.21))
    }

    @Test
    fun deterministicGridMatchesAnalyticSphereAndRoundTrips() {
        var maxDistanceError = 0.0
        var maxAzimuthError = 0.0
        var maxPositionError = 0.0
        var maxRoundTripError = 0.0
        var cases = 0
        for (latitude in listOf(-89.5, -64.0, -25.0, 0.0, 29.0, 70.0, 89.5)) {
            for (longitude in listOf(-179.9, -112.0, -0.1, 0.0, 67.0, 179.9)) {
                val start = GeoPoint(latitude, longitude)
                for (azimuth in listOf(5.0, 45.0, 90.0, 139.0, 181.0, 235.0, 270.0, 319.0, 359.0)) {
                    for (distance in listOf(150.0, 1_852.0, 70_000.0, 640_000.0, 7_000_000.0, 17_000_000.0)) {
                        val end = analyticDestination(start, azimuth, distance)
                        val direct = sphere.direct(start, azimuth, distance)
                        val inverse = assertInverse(start, end)
                        assertAzimuth(inverse.finalAzimuth, direct.finalAzimuthDegrees)
                        maxPositionError = maxOf(maxPositionError, assertPosition(end, direct.destination))
                        maxDistanceError = maxOf(maxDistanceError, abs(distance - inverse.actual.distanceMeters))
                        maxAzimuthError = maxOf(
                            maxAzimuthError,
                            assertAzimuth(azimuth, inverse.actual.initialAzimuthDegrees),
                            assertAzimuth(inverse.finalAzimuth, inverse.actual.finalAzimuthDegrees)
                        )
                        val reconstructed = sphere.direct(start, requireNotNull(inverse.actual.initialAzimuthDegrees), inverse.actual.distanceMeters)
                        maxRoundTripError = maxOf(maxRoundTripError, assertPosition(end, reconstructed.destination))
                        cases++
                    }
                }
            }
        }
        println("Sphere grid ($cases): distance $maxDistanceError m, azimuth $maxAzimuthError deg, " +
            "destination $maxPositionError m, round trip $maxRoundTripError m")
    }

    private fun assertRoute(start: GeoPoint, end: GeoPoint, meters: Double, azimuth: Double) {
        val inverse = sphere.inverse(start, end)
        assertEquals(meters, inverse.distanceMeters, DISTANCE_TOLERANCE)
        assertAzimuth(azimuth, inverse.initialAzimuthDegrees)
        assertAzimuth(azimuth, inverse.finalAzimuthDegrees)
        val direct = sphere.direct(start, azimuth, meters)
        assertPosition(end, direct.destination)
        assertAzimuth(azimuth, direct.finalAzimuthDegrees)
    }

    private fun assertInverse(start: GeoPoint, end: GeoPoint): CheckedInverse {
        val oracle = analyticInverse(start, end)
        val actual = sphere.inverse(start, end)
        assertEquals(oracle.distance, actual.distanceMeters, DISTANCE_TOLERANCE)
        assertAzimuth(oracle.initialAzimuth, actual.initialAzimuthDegrees)
        assertAzimuth(oracle.finalAzimuth, actual.finalAzimuthDegrees)
        assertEquals(actual.distanceMeters, sphere.inverse(end, start).distanceMeters, DISTANCE_TOLERANCE)
        return CheckedInverse(oracle.finalAzimuth, actual)
    }

    private fun assertPosition(expected: GeoPoint, actual: GeoPoint): Double {
        val error = angularDistance(expected.frame().position, actual.frame().position) * EARTH_RADIUS
        assertTrue("Position error: $error m ($expected vs $actual)", error <= DISTANCE_TOLERANCE)
        return error
    }

    private fun assertAzimuth(expected: Double, actual: Double?): Double {
        val difference = Math.IEEEremainder(requireNotNull(actual) - expected, 360.0)
        assertEquals("Azimuth: $expected vs $actual", 0.0, difference, AZIMUTH_TOLERANCE)
        return abs(difference)
    }
}

private data class CheckedInverse(val finalAzimuth: Double, val actual: InverseGeodesic)
private data class AnalyticInverse(val distance: Double, val initialAzimuth: Double, val finalAzimuth: Double)

// Independent spherical oracle using 3D vectors and tangent bases.
private fun analyticInverse(start: GeoPoint, end: GeoPoint): AnalyticInverse {
    val a = start.frame()
    val b = end.frame()
    val normal = a.position.cross(b.position)
    return AnalyticInverse(
        EARTH_RADIUS * angularDistance(a.position, b.position),
        a.azimuth(normal.cross(a.position)),
        b.azimuth(normal.cross(b.position))
    )
}

private fun analyticDestination(start: GeoPoint, azimuth: Double, meters: Double): GeoPoint {
    val frame = start.frame()
    val bearing = Math.toRadians(azimuth)
    val tangent = frame.north * cos(bearing) + frame.east * sin(bearing)
    val arc = meters / EARTH_RADIUS
    val end = frame.position * cos(arc) + tangent * sin(arc)
    return GeoPoint(
        Math.toDegrees(atan2(end.z, sqrt(end.x * end.x + end.y * end.y))),
        Math.toDegrees(atan2(end.y, end.x))
    )
}

private fun angularDistance(a: Vector, b: Vector): Double = atan2(a.cross(b).length(), a.dot(b))

private fun GeoPoint.frame(): Frame {
    val lat = Math.toRadians(latitudeDegrees)
    val lon = Math.toRadians(longitudeDegrees)
    return Frame(
        Vector(cos(lat) * cos(lon), cos(lat) * sin(lon), sin(lat)),
        Vector(-sin(lat) * cos(lon), -sin(lat) * sin(lon), cos(lat)),
        Vector(-sin(lon), cos(lon), 0.0)
    )
}

private data class Frame(val position: Vector, val north: Vector, val east: Vector) {
    fun azimuth(tangent: Vector): Double = Math.toDegrees(atan2(tangent.dot(east), tangent.dot(north)))
}

private data class Vector(val x: Double, val y: Double, val z: Double) {
    fun dot(other: Vector): Double = x * other.x + y * other.y + z * other.z
    fun cross(other: Vector): Vector = Vector(y * other.z - z * other.y, z * other.x - x * other.z, x * other.y - y * other.x)
    fun length(): Double = sqrt(dot(this))
    operator fun times(scale: Double): Vector = Vector(x * scale, y * scale, z * scale)
    operator fun plus(other: Vector): Vector = Vector(x + other.x, y + other.y, z + other.z)
}
