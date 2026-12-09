package com.yenot.atm01.ui.main

import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftFlight
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import java.time.Instant
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class AircraftInfoFormatterTest {

    private val now = Instant.parse("2026-01-02T03:04:05Z")
    private val aircraft = Aircraft(
        identity = AircraftIdentity("test-id"),
        sourceId = "test",
        lastSeenAt = now.minusSeconds(2),
        receivedAt = now.minusSeconds(1)
    )

    @Test
    fun missingSourceAndSelectionShowUnknownFields() {
        assertEquals(
            AircraftInfoValues(
                trackedCount = "---",
                callsign = "---",
                registration = "---",
                aircraftType = "---",
                icao24 = "---",
                barometricAltitude = "---",
                groundSpeed = "---",
                track = "---",
                verticalSpeed = "---",
                squawk = "---",
                departure = "---",
                destination = "---",
                positionAge = "---"
            ),
            formatAircraftInfo(null, null, now, Locale.US)
        )
    }

    @Test
    fun convertsSiValuesAndFormatsIdentificationAndRoute() {
        val selected = aircraft.copy(
            identity = aircraft.identity.copy(icao24 = "a1b2c3", registration = "N123AB", aircraftType = "B738"),
            position = AircraftPosition(0.0, 0.0, barometricAltitudeMeters = 304.8, updatedAt = now.minusSeconds(27)),
            motion = AircraftMotion(
                groundSpeedMetersPerSecond = 92.6,
                trackDegrees = 274.2,
                headingDegrees = 278.0,
                verticalRateMetersPerSecond = 5.08
            ),
            flight = AircraftFlight(" TEST123 ", "KSEA", "KSFO"),
            squawk = "0042"
        )

        assertEquals(
            AircraftInfoValues(
                trackedCount = "1",
                callsign = "TEST123",
                registration = "N123AB",
                aircraftType = "B738",
                icao24 = "A1B2C3",
                barometricAltitude = "1,000 FT",
                groundSpeed = "180 KT",
                track = "274°",
                verticalSpeed = "1,000 FPM",
                squawk = "0042",
                departure = "KSEA",
                destination = "KSFO",
                positionAge = "27 s"
            ),
            formatAircraftInfo(1, selected, now, Locale.US)
        )
    }

    @Test
    fun realZeroValuesRemainVisible() {
        assertEquals("0", formatAircraftInfo(0, null, now, Locale.US).trackedCount)
        val selected = aircraft.copy(
            position = AircraftPosition(0.0, 0.0, barometricAltitudeMeters = 0.0, updatedAt = now),
            motion = AircraftMotion(groundSpeedMetersPerSecond = 0.0, trackDegrees = 0.0, verticalRateMetersPerSecond = 0.0),
            squawk = "0000"
        )

        val result = formatAircraftInfo(1, selected, now, Locale.US)

        assertEquals("0 FT", result.barometricAltitude)
        assertEquals("0 KT", result.groundSpeed)
        assertEquals("0°", result.track)
        assertEquals("0 FPM", result.verticalSpeed)
        assertEquals("0 s", result.positionAge)
        assertEquals("0000", result.squawk)
    }

    @Test
    fun preservesNegativeAltitudeAndVerticalSpeed() {
        val selected = aircraft.copy(
            position = AircraftPosition(0.0, 0.0, barometricAltitudeMeters = -30.48),
            motion = AircraftMotion(verticalRateMetersPerSecond = -2.54)
        )

        val result = formatAircraftInfo(1, selected, now, Locale.US)

        assertEquals("-100 FT", result.barometricAltitude)
        assertEquals("-500 FPM", result.verticalSpeed)
    }

    @Test
    fun doesNotSubstituteGeometricAltitudeHeadingOrReceptionTime() {
        val selected = aircraft.copy(
            position = AircraftPosition(0.0, 0.0, geometricAltitudeMeters = 304.8),
            motion = AircraftMotion(headingDegrees = 90.0),
            flight = AircraftFlight(callsign = " ")
        )

        val result = formatAircraftInfo(1, selected, now, Locale.US)

        assertEquals("---", result.barometricAltitude)
        assertEquals("---", result.track)
        assertEquals("---", result.positionAge)
        assertEquals("---", result.callsign)
    }

    @Test
    fun roundsTrackAcrossNorthAndClampsFuturePositionAge() {
        val selected = aircraft.copy(
            position = AircraftPosition(0.0, 0.0, updatedAt = now.plusSeconds(5)),
            motion = AircraftMotion(trackDegrees = 359.8)
        )

        val result = formatAircraftInfo(1, selected, now, Locale.US)

        assertEquals("0°", result.track)
        assertEquals("0 s", result.positionAge)
    }
}
