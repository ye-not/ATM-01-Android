package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.settings.AltitudeUnit
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.SpeedUnit
import com.yenot.atm01.core.domain.settings.VerticalSpeedUnit
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import java.time.Instant
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class MetricDisplayTest {
    @Test
    fun formatsRadarAndAircraftUsingTheSelectedMetricUnits() {
        assertEquals("74.08 KM", formatRadarDistance(74_080.0, DistanceUnit.KM, Locale.US))
        assertEquals("18.52 KM", formatRadarDistance(18_520.0, DistanceUnit.KM, Locale.US))
        assertEquals("40 NM", formatRadarDistance(74_080.0, DistanceUnit.NM, Locale.US))
        val aircraft = Aircraft(
            identity = AircraftIdentity("metric-test"),
            position = AircraftPosition(0.0, 0.0, barometricAltitudeMeters = 304.8),
            motion = AircraftMotion(groundSpeedMetersPerSecond = 100.0, verticalRateMetersPerSecond = -2.54),
            sourceId = "test",
            receivedAt = Instant.EPOCH
        )
        val settings = InstrumentSettings(
            altitudeUnit = AltitudeUnit.M, speedUnit = SpeedUnit.KMH, verticalSpeedUnit = VerticalSpeedUnit.MPS
        )
        val values = formatAircraftInfo(1, aircraft, Instant.EPOCH, Locale.US, settings)
        assertEquals("305 M", values.barometricAltitude)
        assertEquals("360 KMH", values.groundSpeed)
        assertEquals("-2.54 MPS", values.verticalSpeed)
    }
}
