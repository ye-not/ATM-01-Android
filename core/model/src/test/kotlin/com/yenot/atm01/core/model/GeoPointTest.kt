package com.yenot.atm01.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GeoPointTest {
    @Test
    fun acceptsCoordinateBoundariesAndSharesAircraftCoordinates() {
        assertEquals(GeoPoint(90.0, 180.0), AircraftPosition(90.0, 180.0).coordinates)
        assertEquals(GeoPoint(-90.0, -180.0), AircraftPosition(-90.0, -180.0).coordinates)
    }

    @Test
    fun rejectsOutOfBoundsAndNonfiniteCoordinates() {
        val nonfinite = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
        for (latitude in nonfinite + listOf(-90.0001, 90.0001)) {
            assertThrows(IllegalArgumentException::class.java) { GeoPoint(latitude, 0.0) }
        }
        for (longitude in nonfinite + listOf(-180.0001, 180.0001)) {
            assertThrows(IllegalArgumentException::class.java) { GeoPoint(0.0, longitude) }
        }
    }
}
