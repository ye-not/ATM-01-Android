package com.yenot.atm01.core.model

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class AircraftTest {

    private val now = Instant.parse("2026-12-09T12:00:00Z")

    private val identity = AircraftIdentity(
        id = "test-001",
        icao24 = "ABC123"
    )

    @Test
    fun createsCompleteAircraft() {
        val aircraft = Aircraft(
            identity = identity,
            position = AircraftPosition(
                latitude = 55.75,
                longitude = 37.62,
                barometricAltitudeMeters = 3000.0,
                updatedAt = now
            ),
            motion = AircraftMotion(
                groundSpeedMetersPerSecond = 200.0,
                trackDegrees = 270.0,
                onGround = false
            ),
            flight = AircraftFlight(
                callsign = "TEST123",
                departureAirport = "UUEE",
                arrivalAirport = "ULLI"
            ),
            squawk = "0123",
            sourceId = "simulator",
            lastSeenAt = now,
            receivedAt = now
        )

        assertEquals("ABC123", aircraft.identity.icao24)
        assertEquals(55.75, aircraft.position!!.latitude, 0.0)
        assertEquals(270.0, aircraft.motion.trackDegrees!!, 0.0)
        assertEquals("TEST123", aircraft.flight.callsign)
        assertEquals("UUEE", aircraft.flight.departureAirport)
        assertEquals("ULLI", aircraft.flight.arrivalAirport)
        assertEquals("0123", aircraft.squawk)
        assertEquals(now, aircraft.receivedAt)
    }

    @Test
    fun acceptsMissingOptionalData() {
        val aircraft = Aircraft(
            identity = AircraftIdentity(id = "sim-001"),
            sourceId = "simulator",
            receivedAt = now
        )

        assertNull(aircraft.identity.icao24)
        assertNull(aircraft.position)
        assertNull(aircraft.motion.onGround)
        assertNull(aircraft.motion.groundSpeedMetersPerSecond)
        assertNull(aircraft.flight.callsign)
        assertNull(aircraft.lastSeenAt)
    }

    @Test
    fun distinguishesZeroFromUnknownSpeed() {
        assertNull(AircraftMotion().groundSpeedMetersPerSecond)

        assertEquals(
            0.0,
            AircraftMotion(
                groundSpeedMetersPerSecond = 0.0
            ).groundSpeedMetersPerSecond!!,
            0.0
        )
    }

    @Test
    fun acceptsNegativeAltitude() {
        val position = AircraftPosition(
            latitude = 0.0,
            longitude = 0.0,
            barometricAltitudeMeters = -100.0
        )

        assertEquals(
            -100.0,
            position.barometricAltitudeMeters!!,
            0.0
        )
    }

    @Test
    fun acceptsCoordinateBoundaries() {
        AircraftPosition(-90.0, -180.0)
        AircraftPosition(90.0, 180.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankAircraftId() {
        AircraftIdentity(id = " ")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidIcaoAddress() {
        AircraftIdentity(id = "test", icao24 = "XYZ123")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidLatitude() {
        AircraftPosition(91.0, 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidLongitude() {
        AircraftPosition(0.0, 181.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNaNCoordinate() {
        AircraftPosition(Double.NaN, 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInfiniteAltitude() {
        AircraftPosition(
            0.0,
            0.0,
            barometricAltitudeMeters = Double.POSITIVE_INFINITY
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeGroundSpeed() {
        AircraftMotion(groundSpeedMetersPerSecond = -1.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInfiniteGroundSpeed() {
        AircraftMotion(
            groundSpeedMetersPerSecond = Double.POSITIVE_INFINITY
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidTrack() {
        AircraftMotion(trackDegrees = 360.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidHeading() {
        AircraftMotion(headingDegrees = -1.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidVerticalRate() {
        AircraftMotion(verticalRateMetersPerSecond = Double.NaN)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidSquawk() {
        Aircraft(
            identity = identity,
            squawk = "8888",
            sourceId = "simulator",
            receivedAt = now
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankSourceId() {
        Aircraft(
            identity = identity,
            sourceId = "",
            receivedAt = now
        )
    }

    @Test
    fun separatesObservationAndReceptionTime() {
        val aircraft = Aircraft(
            identity = identity,
            sourceId = "simulator",
            lastSeenAt = now.minusSeconds(10),
            receivedAt = now
        )

        assertEquals(now.minusSeconds(10), aircraft.lastSeenAt)
        assertEquals(now, aircraft.receivedAt)
    }
}
