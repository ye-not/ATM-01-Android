package com.yenot.atm01.core.domain.settings

import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.radar.AlertRadius
import com.yenot.atm01.core.domain.radar.RadarFilters
import com.yenot.atm01.core.domain.radar.RadarTrailMode
import com.yenot.atm01.core.domain.radar.RadarVectorMode
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InstrumentSettingsTest {
    @Test
    fun defaultsUseAviationUnitsWithoutAnObservationCenter() {
        val settings = InstrumentSettings()
        assertNull(settings.observationCenter)
        assertEquals(74_080.0, settings.initialRangeMeters, 0.0)
        assertEquals(DistanceUnit.NM, settings.distanceUnit)
        assertEquals(AltitudeUnit.AUTO, settings.altitudeUnit)
        assertEquals(AltitudeUnit.FT, settings.altitudeUnit.filterUnit)
        assertEquals(SpeedUnit.KT, settings.speedUnit)
        assertEquals(VerticalSpeedUnit.FPM, settings.verticalSpeedUnit)
        assertEquals(Duration.ofDays(7), settings.historyRetention)
        assertTrue(settings.immersiveMode)
        assertTrue(settings.keepScreenOn)
    }

    @Test
    fun radarPreferencesKeepExistingDefaultsAndRejectInvertedBounds() {
        val radar = InstrumentSettings().radar
        assertEquals(DataTagMode.BASIC, radar.dataTagMode)
        assertEquals(RadarVectorMode.MINUTE_1, radar.vectorMode)
        assertEquals(RadarTrailMode.MINUTES_5, radar.trailMode)
        assertTrue(!radar.filters.showGround)
        assertNull(radar.filters.minimumAltitudeMeters)
        assertNull(radar.filters.maximumAltitudeMeters)
        assertEquals(AlertRadius.NM_200, radar.alertRadius)
        assertThrows(IllegalArgumentException::class.java) {
            RadarPreferences(filters = RadarFilters(minimumAltitudeMeters = 200.0, maximumAltitudeMeters = 100.0))
        }
    }

    @Test
    fun validatesBothCoordinatesAndAcceptsZeroAndBoundaries() {
        assertEquals(0.0, ObservationCenter(0.0, 0.0).latitudeDegrees, 0.0)
        assertEquals(-180.0, ObservationCenter(90.0, -180.0).longitudeDegrees, 0.0)
        assertThrows(IllegalArgumentException::class.java) { ObservationCenter(90.1, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { ObservationCenter(0.0, -180.1) }
        assertThrows(IllegalArgumentException::class.java) { ObservationCenter(Double.NaN, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { ObservationCenter(0.0, Double.POSITIVE_INFINITY) }
    }

    @Test
    fun rejectsUnsupportedRangeAndNonPositiveRetention() {
        assertThrows(IllegalArgumentException::class.java) { InstrumentSettings(initialRangeMeters = 55_560.0) }
        assertThrows(IllegalArgumentException::class.java) { InstrumentSettings(initialRangeMeters = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { InstrumentSettings(historyRetention = Duration.ZERO) }
        assertThrows(IllegalArgumentException::class.java) { InstrumentSettings(historyRetention = Duration.ofDays(-1)) }
    }
}
