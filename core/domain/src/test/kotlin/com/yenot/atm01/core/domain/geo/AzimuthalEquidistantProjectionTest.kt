package com.yenot.atm01.core.domain.geo

import com.yenot.atm01.core.model.GeoPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val EARTH_RADIUS = 6_371_008.8
private const val DISTANCE_TOLERANCE_METERS = 0.1
private const val AZIMUTH_TOLERANCE_DEGREES = 0.0001

class AzimuthalEquidistantProjectionTest {
    @Test
    fun centerAndEquivalentLongitudeMapToOrigin() {
        val center = GeoPoint(45.0, 180.0)
        val projection = AzimuthalEquidistantProjection(center)
        assertEquals(PlanePoint(0.0, 0.0), projection.project(center))
        assertEquals(PlanePoint(0.0, 0.0), projection.project(GeoPoint(45.0, -180.0)))
        assertEquals(center, projection.unproject(PlanePoint(-0.0, 0.0)))
    }

    @Test
    fun cardinalDirectionsMatchIndependentEquatorialAndMeridionalArcs() {
        val projection = AzimuthalEquidistantProjection(GeoPoint(0.0, 0.0))
        val oneDegree = PI * EARTH_RADIUS / 180.0
        val cardinals = listOf(
            GeoPoint(1.0, 0.0) to PlanePoint(0.0, oneDegree),
            GeoPoint(-1.0, 0.0) to PlanePoint(0.0, -oneDegree),
            GeoPoint(0.0, 1.0) to PlanePoint(oneDegree, 0.0),
            GeoPoint(0.0, -1.0) to PlanePoint(-oneDegree, 0.0)
        )
        for ((target, expected) in cardinals) {
            assertPlane(expected, projection.project(target))
            assertPosition(target, projection.unproject(expected))
        }
    }

    @Test
    fun crossesTheDateLineInBothDirections() {
        val westOfLine = GeoPoint(0.0, 179.5)
        val eastOfLine = GeoPoint(0.0, -179.5)
        val oneDegree = PI * EARTH_RADIUS / 180.0
        for ((center, target, east) in listOf(
            Triple(westOfLine, eastOfLine, oneDegree),
            Triple(eastOfLine, westOfLine, -oneDegree)
        )) {
            val projection = AzimuthalEquidistantProjection(center)
            val offset = PlanePoint(east, 0.0)
            assertPlane(offset, projection.project(target))
            assertPosition(target, projection.unproject(offset))
        }
    }

    @Test
    fun usesCenterLongitudeAsReferenceMeridianAtBothPoles() {
        val distance = PI * EARTH_RADIUS / 2.0
        for (pole in listOf(90.0, -90.0)) {
            val sign = if (pole > 0) -1 else 1
            val projection = AzimuthalEquidistantProjection(GeoPoint(pole, 160.0))
            val positions = listOf(
                GeoPoint(0.0, 160.0) to PlanePoint(0.0, sign * distance),
                GeoPoint(0.0, -110.0) to PlanePoint(distance, 0.0),
                GeoPoint(0.0, 70.0) to PlanePoint(-distance, 0.0),
                GeoPoint(0.0, -20.0) to PlanePoint(0.0, -sign * distance)
            )
            for ((target, offset) in positions) {
                assertPlane(offset, projection.project(target))
                assertPosition(target, projection.unproject(offset))
            }
            assertEquals(PlanePoint(0.0, 0.0), projection.project(GeoPoint(pole, 29.0)))
            assertNull(projection.project(GeoPoint(-pole, 160.0)))
            assertNotNull(projection.project(GeoPoint(-pole * 0.99999, 160.0)))
        }
    }

    @Test
    fun projectsPolarTargetsFromNonpolarCenters() {
        for (sign in listOf(-1, 1)) {
            val projection = AzimuthalEquidistantProjection(GeoPoint(sign * 89.99, -42.0))
            val pole = GeoPoint(sign * 90.0, 130.0)
            val meridian = PlanePoint(0.0, sign * EARTH_RADIUS * Math.toRadians(0.01))
            assertPlane(meridian, projection.project(pole))
            assertPosition(pole, projection.unproject(meridian))
        }
    }

    @Test
    fun rejectsAntipodesAndTheEntireBoundaryAndExteriorOfTheOpenDisk() {
        val projection = AzimuthalEquidistantProjection(GeoPoint(32.0, 20.0))
        assertNull(projection.project(GeoPoint(-32.0, -160.0)))

        val limit = PI * EARTH_RADIUS
        assertNull(projection.unproject(PlanePoint(limit, 0.0)))
        assertNull(projection.unproject(PlanePoint(0.0, -limit)))
        assertNull(projection.unproject(PlanePoint(limit * 0.8, limit * 0.8)))
        assertNull(projection.unproject(PlanePoint(Double.MAX_VALUE, Double.MAX_VALUE)))
    }

    @Test
    fun nearAntipodeRemainsProjectableAndRoundTrips() {
        val center = GeoPoint(32.0, 20.0)
        val projection = AzimuthalEquidistantProjection(center)
        val distance = PI * EARTH_RADIUS - 12.0
        val target = analyticDestination(center, 124.0, distance)
        val point = requireNotNull(projection.project(target))
        assertEquals(distance, hypot(point.eastMeters, point.northMeters), DISTANCE_TOLERANCE_METERS)
        assertAzimuth(124.0, point)
        assertPosition(target, projection.unproject(point))
    }

    @Test
    fun rejectsNonfinitePoints() {
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { PlanePoint(value, 0.0) }
            assertThrows(IllegalArgumentException::class.java) { PlanePoint(0.0, value) }
        }
    }

    @Test
    fun deterministicGridMatchesAnalyticSphericalDestinations() {
        var maxRadialError = 0.0
        var maxPositionError = 0.0
        var maxAzimuthError = 0.0
        var cases = 0
        for (latitude in listOf(-89.5, -63.0, -24.0, 0.0, 24.0, 63.0, 89.5)) {
            for (longitude in listOf(-179.9, -38.0, 0.0, 38.0, 179.9)) {
                val center = GeoPoint(latitude, longitude)
                val projection = AzimuthalEquidistantProjection(center)
                for (azimuth in listOf(0.0, 37.0, 90.0, 127.0, 181.0, 238.0, 270.0, 359.0)) {
                    for (distance in listOf(250.0, 1_852.0, 80_000.0, 640_000.0, 5_000_000.0, 17_000_000.0)) {
                        val target = analyticDestination(center, azimuth, distance)
                        val projected = requireNotNull(projection.project(target))
                        val radialError = abs(distance - hypot(projected.eastMeters, projected.northMeters))
                        assertTrue("Radial error: $radialError m", radialError <= DISTANCE_TOLERANCE_METERS)
                        maxRadialError = maxOf(maxRadialError, radialError)
                        maxAzimuthError = maxOf(maxAzimuthError, assertAzimuth(azimuth, projected))
                        val radians = Math.toRadians(azimuth)
                        val expected = PlanePoint(distance * sin(radians), distance * cos(radians))
                        maxPositionError = maxOf(
                            maxPositionError,
                            assertPosition(target, projection.unproject(projected)),
                            assertPosition(target, projection.unproject(expected))
                        )
                        cases++
                    }
                }
            }
        }
        println("AEQD grid ($cases): radius $maxRadialError m, position $maxPositionError m, azimuth $maxAzimuthError deg")
    }

    private fun assertAzimuth(azimuth: Double, point: PlanePoint): Double {
        val actual = Math.toDegrees(atan2(point.eastMeters, point.northMeters))
        val error = abs(Math.IEEEremainder(actual - azimuth, 360.0))
        assertTrue("Azimuth error: $error degrees", error <= AZIMUTH_TOLERANCE_DEGREES)
        return error
    }

    private fun assertPlane(expected: PlanePoint, actual: PlanePoint?) {
        requireNotNull(actual)
        assertEquals(expected.eastMeters, actual.eastMeters, DISTANCE_TOLERANCE_METERS)
        assertEquals(expected.northMeters, actual.northMeters, DISTANCE_TOLERANCE_METERS)
    }

    private fun assertPosition(expected: GeoPoint, actual: GeoPoint?): Double {
        requireNotNull(actual)
        val latDifference = Math.toRadians(actual.latitudeDegrees - expected.latitudeDegrees)
        val lonDifference = Math.toRadians(Math.IEEEremainder(actual.longitudeDegrees - expected.longitudeDegrees, 360.0))
        val a = sin(latDifference / 2)
        val b = sin(lonDifference / 2)
        val latitudeProduct = cos(Math.toRadians(expected.latitudeDegrees)) * cos(Math.toRadians(actual.latitudeDegrees))
        val distance = 2 * EARTH_RADIUS * asin(sqrt((a * a + latitudeProduct * b * b).coerceIn(0.0, 1.0)))
        assertTrue("Position error: $distance m for $expected vs $actual", distance <= DISTANCE_TOLERANCE_METERS)
        return distance
    }

    // Independent spherical navigation formula, with no calls to the production geodesy.
    private fun analyticDestination(start: GeoPoint, bearing: Double, meters: Double): GeoPoint {
        val latitude = Math.toRadians(start.latitudeDegrees)
        val azimuth = Math.toRadians(bearing)
        val arc = meters / EARTH_RADIUS
        val destinationLatitude = asin(sin(latitude) * cos(arc) + cos(latitude) * sin(arc) * cos(azimuth))
        val longitudeOffset = atan2(
            sin(azimuth) * sin(arc) * cos(latitude),
            cos(arc) - sin(latitude) * sin(destinationLatitude)
        )
        return GeoPoint(
            Math.toDegrees(destinationLatitude),
            Math.IEEEremainder(start.longitudeDegrees + Math.toDegrees(longitudeOffset), 360.0)
        )
    }
}
