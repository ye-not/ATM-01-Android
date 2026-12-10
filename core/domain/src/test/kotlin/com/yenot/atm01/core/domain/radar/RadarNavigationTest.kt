package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.model.GeoPoint
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadarNavigationTest {
    @Test
    fun initializesWithUueeAndLeavesHomeUnknown() {
        val navigation = RadarNavigation()
        assertNull(navigation.home)
        assertEquals(UUEE_REFERENCE, navigation.reference)
        assertEquals(navigation.reference, navigation.center)
        assertEquals(55.9725, navigation.reference.latitudeDegrees, 1e-10)
        assertEquals(37.4130555556, navigation.reference.longitudeDegrees, 1e-10)
    }

    @Test
    fun usesBothDiscreteScalesAndClampsExtremeSteps() {
        val scales = mapOf(
            DistanceUnit.NM to listOf(1852, 3704, 9260, 18520, 37040, 74080, 148160, 296320, 592640),
            DistanceUnit.KM to listOf(2000, 4000, 10000, 20000, 40000, 80000, 160000, 320000, 640000)
        )
        for ((unit, expected) in scales) {
            val meters = expected.map(Int::toDouble)
            assertEquals(meters, RadarRanges.optionsMeters(unit))
            for ((index, range) in meters.withIndex()) {
                assertEquals(meters[maxOf(0, index - 1)], RadarRanges.change(range, 1, unit), 0.0)
                assertEquals(meters[minOf(meters.lastIndex, index + 1)], RadarRanges.change(range, -1, unit), 0.0)
                assertEquals(meters.first(), RadarRanges.change(range, Int.MAX_VALUE, unit), 0.0)
                assertEquals(meters.last(), RadarRanges.change(range, Int.MIN_VALUE, unit), 0.0)
            }
        }
    }

    @Test
    fun migratesPhysicalRangeAndChoosesLargerStepForATie() {
        assertEquals(80_000.0, RadarRanges.storedMeters(74_080.0, DistanceUnit.KM), 0.0)
        assertEquals(37_040.0, RadarRanges.storedMeters(40_000.0, DistanceUnit.NM), 0.0)
        assertEquals(4_000.0, RadarRanges.closestMeters(3_000.0, DistanceUnit.KM), 0.0)
        assertEquals(74_080.0, RadarRanges.storedMeters(Double.NaN, DistanceUnit.NM), 0.0)
        assertEquals(80_000.0, RadarRanges.storedMeters(null, DistanceUnit.KM), 0.0)
    }

    @Test
    fun panAndPinchKeepTheGeographicalAnchorAcrossSizesAndTheDateLine() {
        for ((width, height) in listOf(1340.0 to 800.0, 500.0 to 1000.0)) {
            for (center in listOf(GeoPoint(0.0, 179.99), GeoPoint(78.0, -179.95), GeoPoint(-78.0, 60.0))) {
                val navigation = RadarNavigation(reference = center)
                val from = ScreenPoint(width * 0.55, height * 0.45)
                val to = ScreenPoint(width * 0.77, height * 0.54)
                for (range in listOf(74_080.0, 37_040.0)) {
                    val gesture = RadarGesture(width, height, from, to)
                    val result = requireNotNull(navigation.transform(gesture, 74_080.0, range))
                    val anchor = requireNotNull(RadarGeometry(center, width, height, 74_080.0).toGeographic(from))
                    val screen = requireNotNull(RadarGeometry(result.center, width, height, range).toScreen(anchor))
                    assertTrue(hypot(screen.xPixels - to.xPixels, screen.yPixels - to.yPixels) <= 0.1)
                    assertNotEquals(center, result.center)
                    assertEquals(center, result.reference)
                    assertNull(result.home)
                }
            }
        }
        val navigation = RadarNavigation(reference = GeoPoint(0.0, -179.99))
        val across = requireNotNull(navigation.transform(
            RadarGesture(800.0, 800.0, ScreenPoint(400.0, 400.0), ScreenPoint(600.0, 400.0)),
            74_080.0, 74_080.0
        ))
        assertTrue(across.center.longitudeDegrees > 179.0)
    }

    @Test
    fun polarGestureKeepsValidStateAndInvalidGeometryIsRejected() {
        for (pole in listOf(-90.0, 90.0)) {
            val navigation = RadarNavigation(reference = GeoPoint(pole, 15.0))
            val gesture = RadarGesture(1000.0, 500.0, ScreenPoint(500.0, 250.0), ScreenPoint(500.0, 300.0))
            val result = requireNotNull(navigation.transform(gesture, 74_080.0, 74_080.0))
            assertEquals(navigation.reference, result.reference)
            assertTrue(result.center.latitudeDegrees in -90.0..90.0)
            assertNull(navigation.transform(gesture.copy(widthPixels = 0.0), 74_080.0, 74_080.0))
            assertNull(navigation.transform(gesture.copy(to = ScreenPoint(Double.MAX_VALUE, 0.0)), 74_080.0, 74_080.0))
        }
    }

    @Test
    fun successiveSubpixelDeltasAreNotDiscarded() {
        val navigation = RadarNavigation(reference = GeoPoint(0.0, 0.0))
        val middle = ScreenPoint(400.0, 250.0)
        val gesture = RadarGesture(800.0, 500.0, middle, middle.copy(xPixels = 400.05))
        val updated = requireNotNull(navigation.transform(gesture, 74_080.0, 74_080.0))
        assertTrue(updated.center.longitudeDegrees < 0.0)
    }

    @Test
    fun horizontalPolarRegressionTakesAShorterStepInsteadOfStalling() {
        val range = 592_640.0
        val middle = ScreenPoint(445.0, 270.0)
        for (latitude in listOf(89.95, -89.95)) {
            for (longitude in listOf(37.0, 179.99, -179.99)) {
                for (dx in listOf(-5.0, 5.0)) {
                    val start = RadarNavigation(reference = GeoPoint(latitude, longitude))
                    val target = middle.copy(xPixels = middle.xPixels + dx)
                    val moved = checkAnchor(start, RadarGesture(890.0, 540.0, middle, target), range, range)
                    val geometry = RadarGeometry(moved.center, 890.0, 540.0, range)
                    val projected = requireNotNull(geometry.toScreen(start.center))
                    assertTrue(hypot(projected.xPixels - target.xPixels, projected.yPixels - target.yPixels) < 5.0)
                    val travel = SphericalGeodesy.inverse(start.center, moved.center).distanceMeters
                    assertTrue(travel > 0.0 && travel <= range * 2.5 / 270.0 + 1e-6)
                }
            }
        }
    }

    @Test
    fun exactPolarAnchorUsesOnlyTheAttainableVerticalComponent() {
        val middle = ScreenPoint(445.0, 270.0)
        for (sign in listOf(-1, 1)) {
            val initial = RadarNavigation(reference = GeoPoint(sign * 90.0, 179.99))
            for (range in listOf(1852.0, 74_080.0, 592_640.0)) {
                for (dy in listOf(0.0, sign * 5.0)) {
                    val result = checkAnchor(initial, RadarGesture(890.0, 540.0, middle, ScreenPoint(450.0, 270.0 + dy)), range, range)
                    assertEquals(initial, result)
                }
                val target = ScreenPoint(450.0, 270.0 - sign * 5.0)
                val moved = checkAnchor(initial, RadarGesture(890.0, 540.0, middle, target), range, range)
                assertNotEquals(initial.center, moved.center)
                val projected = requireNotNull(RadarGeometry(moved.center, 890.0, 540.0, range).toScreen(initial.center))
                assertEquals(middle.xPixels, projected.xPixels, 1e-7)
                assertEquals(target.yPixels, projected.yPixels, 1e-7)
            }
        }
    }

    @Test
    fun aMeridianCrossingCanContinueOnTheOppositeLongitudeAtEitherPole() {
        val range = 74_080.0
        for ((sign, fromY, toY) in listOf(Triple(1, 110.0, 235.0), Triple(-1, 340.0, 290.0))) {
            val initial = RadarNavigation(reference = GeoPoint(sign * 89.95, 37.0))
            val gesture = RadarGesture(890.0, 540.0, ScreenPoint(445.0, fromY), ScreenPoint(445.0, toY))
            val crossed = checkAnchor(initial, gesture, range, range)
            assertEquals(-143.0, crossed.center.longitudeDegrees, 1e-8)
            assertTrue(sign * crossed.center.latitudeDegrees in 89.0..<90.0)
        }
    }

    @Test
    fun polarGestureMatrixNeverIncreasesAnchorErrorOrChangesHomeOrReference() {
        val middle = ScreenPoint(445.0, 270.0)
        val home = GeoPoint(45.0, 0.0)
        for (sign in listOf(-1, 1)) {
            for (latitude in listOf(80.0, 85.0, 89.0, 89.9, 89.95, 89.99, 90.0)) {
                for (longitude in listOf(0.0, 37.0, 179.99, -179.99)) {
                    for (range in listOf(1852.0, 74_080.0, 592_640.0)) {
                        var navigation = RadarNavigation(home, GeoPoint(sign * latitude, longitude))
                        for ((dx, dy) in listOf(
                            0.05 to 0.0, 5.0 to 0.0, 0.0 to -5.0,
                            -165.0 to 52.0, 97.0 to -75.0, 0.0 to 110.0
                        )) {
                            val target = ScreenPoint(middle.xPixels + dx, middle.yPixels + dy)
                            navigation = checkAnchor(navigation, RadarGesture(890.0, 540.0, middle, target), range, range)
                        }
                        val pinch = RadarGesture(890.0, 540.0, ScreenPoint(545.0, 230.0), ScreenPoint(530.0, 242.0), 1)
                        checkAnchor(navigation, pinch, range, range / 2.0)
                    }
                }
            }
        }
    }

    private fun checkAnchor(
        navigation: RadarNavigation,
        gesture: RadarGesture,
        previousRange: Double,
        nextRange: Double
    ): RadarNavigation {
        val before = RadarGeometry(navigation.center, gesture.widthPixels, gesture.heightPixels, previousRange)
        val anchor = requireNotNull(before.toGeographic(gesture.from))
        fun error(center: GeoPoint): Double {
            val geometry = RadarGeometry(center, gesture.widthPixels, gesture.heightPixels, nextRange)
            val point = requireNotNull(geometry.toScreen(anchor))
            return hypot(point.xPixels - gesture.to.xPixels, point.yPixels - gesture.to.yPixels)
        }
        val result = requireNotNull(navigation.transform(gesture, previousRange, nextRange))
        assertEquals(result, navigation.transform(gesture, previousRange, nextRange))
        assertEquals(navigation.home, result.home)
        assertEquals(navigation.reference, result.reference)
        assertTrue("Error increased for $navigation, $gesture", error(result.center) <= error(navigation.center) + 1e-8)
        val requestedMeters = error(navigation.center) / before.viewport.pixelsPerMeter * nextRange / previousRange
        val travelMeters = SphericalGeodesy.inverse(navigation.center, result.center).distanceMeters
        assertTrue("Unexpected center displacement $travelMeters m", travelMeters <= 6.0 * requestedMeters + 1e-6)
        return result
    }
}
