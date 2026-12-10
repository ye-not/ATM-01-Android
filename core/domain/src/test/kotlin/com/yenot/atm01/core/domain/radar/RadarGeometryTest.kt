package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.geo.PlanePoint
import com.yenot.atm01.core.domain.units.nauticalMilesToMeters
import com.yenot.atm01.core.model.GeoPoint
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val EARTH_RADIUS = 6_371_008.8
private const val TOLERANCE = 1e-7

class RadarGeometryTest {
    private val equator = GeoPoint(0.0, 0.0)

    @Test
    fun geographicCenterAndCardinalDistancesMapToExpectedScreenPoints() {
        val center = GeoPoint(0.0, 23.0)
        val geometry = RadarGeometry(center, 1340.0, 800.0, 100_000.0)
        assertEquals(ScreenPoint(670.0, 400.0), geometry.toScreen(center))
        assertEquals(center, geometry.toGeographic(geometry.viewport.center))

        val degrees = Math.toDegrees(50_000.0 / EARTH_RADIUS)
        for ((target, screen) in listOf(
            GeoPoint(degrees, 23.0) to ScreenPoint(670.0, 200.0),
            GeoPoint(-degrees, 23.0) to ScreenPoint(670.0, 600.0),
            GeoPoint(0.0, 23.0 + degrees) to ScreenPoint(870.0, 400.0),
            GeoPoint(0.0, 23.0 - degrees) to ScreenPoint(470.0, 400.0)
        )) {
            assertScreen(screen, requireNotNull(geometry.toScreen(target)))
            val restored = requireNotNull(geometry.toGeographic(screen))
            assertEquals(target.latitudeDegrees, restored.latitudeDegrees, 1e-9)
            assertEquals(target.longitudeDegrees, restored.longitudeDegrees, 1e-9)
        }
    }

    @Test
    fun allRangesKeepASingleScaleInSquareWideAndTallViewports() {
        val ranges = listOf(1, 2, 5, 10, 20, 40, 80, 160, 320).map { nauticalMilesToMeters(it.toDouble()) } +
            listOf(2, 4, 10, 20, 40, 80, 160, 320, 640).map { it * 1000.0 }
        for ((width, height) in listOf(800.0 to 800.0, 1340.0 to 800.0, 460.0 to 980.0, 997.5 to 535.25)) {
            val radius = minOf(width, height) / 2.0
            for (range in ranges) {
                val viewport = RadarViewport(width, height, range)
                assertEquals(radius, viewport.outerRadiusPixels, 0.0)
                assertScreen(ScreenPoint(width / 2.0 + radius, height / 2.0), viewport.toScreen(PlanePoint(range, 0.0)))
                assertScreen(ScreenPoint(width / 2.0, height / 2.0 - radius), viewport.toScreen(PlanePoint(0.0, range)))
                val diagonal = viewport.toScreen(PlanePoint(range / sqrt(2.0), range / sqrt(2.0)))
                assertEquals(radius, hypot(diagonal.xPixels - viewport.center.xPixels, diagonal.yPixels - viewport.center.yPixels), TOLERANCE)
                val restored = viewport.toPlane(diagonal)
                assertEquals(range / sqrt(2.0), restored.eastMeters, TOLERANCE)
                assertEquals(range / sqrt(2.0), restored.northMeters, TOLERANCE)
            }
        }
    }

    @Test
    fun resizingOnlyTheLongSideChangesCoverageButKeepsPhysicalScale() {
        val square = RadarViewport(800.0, 800.0, 40_000.0)
        val wide = RadarViewport(1340.0, 800.0, 40_000.0)
        val tall = RadarViewport(800.0, 1340.0, 40_000.0)
        for (viewport in listOf(wide, tall)) {
            assertEquals(square.pixelsPerMeter, viewport.pixelsPerMeter, 0.0)
            val offset = viewport.toScreen(PlanePoint(12_000.0, 6_000.0))
            assertEquals(120.0, offset.xPixels - viewport.center.xPixels, TOLERANCE)
            assertEquals(-60.0, offset.yPixels - viewport.center.yPixels, TOLERANCE)
        }
        assertEquals(134_000.0, wide.widthMeters, TOLERANCE)
        assertEquals(80_000.0, wide.heightMeters, TOLERANCE)
        assertEquals(wide.widthMeters, tall.heightMeters, TOLERANCE)
        assertEquals(wide.heightMeters, tall.widthMeters, TOLERANCE)
        assertEquals(sqrt(67_000.0 * 67_000.0 + 40_000.0 * 40_000.0), wide.maxCornerDistanceMeters, TOLERANCE)
        assertEquals(wide.maxCornerDistanceMeters, tall.maxCornerDistanceMeters, TOLERANCE)
    }

    @Test
    fun visibleRegionIsTheClosedRectangleRegardlessOfTheRangeRing() {
        val geometry = RadarGeometry(equator, 1340.0, 800.0, 40_000.0)
        val viewport = geometry.viewport
        val insideTheRectangle = GeoPoint(0.0, Math.toDegrees(50_000.0 / EARTH_RADIUS))
        assertTrue(geometry.isVisible(insideTheRectangle))
        assertTrue(requireNotNull(geometry.toScreen(insideTheRectangle)).xPixels - viewport.center.xPixels > viewport.outerRadiusPixels)
        assertFalse(geometry.isVisible(GeoPoint(0.0, Math.toDegrees(68_000.0 / EARTH_RADIUS))))
        assertFalse(geometry.isVisible(GeoPoint(Math.toDegrees(40_001.0 / EARTH_RADIUS), 0.0)))
        assertFalse(geometry.isVisible(GeoPoint(0.0, 180.0)))

        for (corner in listOf(ScreenPoint(0.0, 0.0), ScreenPoint(1340.0, 0.0), ScreenPoint(0.0, 800.0), ScreenPoint(1340.0, 800.0))) {
            assertTrue(corner in viewport)
            val plane = viewport.toPlane(corner)
            assertEquals(viewport.maxCornerDistanceMeters, hypot(plane.eastMeters, plane.northMeters), TOLERANCE)
        }
        assertTrue(ScreenPoint(670.0, 0.0) in viewport)
        assertFalse(ScreenPoint(-0.001, 400.0) in viewport)
        assertFalse(ScreenPoint(1340.001, 400.0) in viewport)
        assertFalse(ScreenPoint(670.0, -0.001) in viewport)
        assertFalse(ScreenPoint(670.0, 800.001) in viewport)
    }

    @Test
    fun geographicEdgesSampleCornersAndInteriorPositionsWithClockwiseOrdering() {
        val geometry = RadarGeometry(GeoPoint(11.0, 179.85), 1340.0, 800.0, 80_000.0)
        for ((edge, positions) in mapOf(
            RadarEdge.TOP to listOf(ScreenPoint(0.0, 0.0), ScreenPoint(670.0, 0.0), ScreenPoint(1340.0, 0.0)),
            RadarEdge.RIGHT to listOf(ScreenPoint(1340.0, 0.0), ScreenPoint(1340.0, 400.0), ScreenPoint(1340.0, 800.0)),
            RadarEdge.BOTTOM to listOf(ScreenPoint(1340.0, 800.0), ScreenPoint(670.0, 800.0), ScreenPoint(0.0, 800.0)),
            RadarEdge.LEFT to listOf(ScreenPoint(0.0, 800.0), ScreenPoint(0.0, 400.0), ScreenPoint(0.0, 0.0))
        )) {
            for ((index, expected) in positions.withIndex()) {
                val point = requireNotNull(geometry.geographicBoundaryPoint(edge, index / 2.0))
                assertScreen(expected, requireNotNull(geometry.toScreen(point)))
            }
        }
        assertTrue(requireNotNull(geometry.geographicBoundaryPoint(RadarEdge.RIGHT, 0.5)).longitudeDegrees < 0.0)
    }

    @Test
    fun edgesOutsideTheGeographicDiskHaveNoGeographicCoordinate() {
        val geometry = RadarGeometry(equator, 1200.0, 800.0, PI * EARTH_RADIUS)
        assertNull(geometry.geographicBoundaryPoint(RadarEdge.TOP, 0.5))
        assertNull(geometry.geographicBoundaryPoint(RadarEdge.RIGHT, 0.0))
        assertNull(geometry.toGeographic(ScreenPoint(1340.0, 400.0)))
    }

    @Test
    fun rejectsInvalidDimensionsRangesPointsAndBoundaryFractions() {
        for (value in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { RadarViewport(value, 800.0, 1000.0) }
            assertThrows(IllegalArgumentException::class.java) { RadarViewport(800.0, value, 1000.0) }
            assertThrows(IllegalArgumentException::class.java) { RadarViewport(800.0, 800.0, value) }
        }
        assertThrows(IllegalArgumentException::class.java) { RadarViewport(Double.MAX_VALUE, 2.0, 1000.0) }
        val geometry = RadarGeometry(equator, 1340.0, 800.0, 40_000.0)
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { ScreenPoint(value, 0.0) }
            assertThrows(IllegalArgumentException::class.java) { ScreenPoint(0.0, value) }
        }
        for (value in listOf(-0.1, 1.1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { geometry.geographicBoundaryPoint(RadarEdge.TOP, value) }
        }
    }

    private fun assertScreen(expected: ScreenPoint, actual: ScreenPoint) {
        assertEquals(expected.xPixels, actual.xPixels, TOLERANCE)
        assertEquals(expected.yPixels, actual.yPixels, TOLERANCE)
    }
}
