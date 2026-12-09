package com.yenot.atm01.core.domain.datasource

import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftIdentity
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class DataSourceModelsTest {

    private val now = Instant.parse("2026-12-09T12:00:00Z")
    private val query = AircraftQuery(55.75, 37.62, 100000.0)

    @Test
    fun acceptsValidQuery() {
        assertEquals(55.75, query.latitude, 0.0)
        assertEquals(37.62, query.longitude, 0.0)
        assertEquals(100000.0, query.radiusMeters, 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidLatitude() {
        AircraftQuery(91.0, 0.0, 1000.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidLongitude() {
        AircraftQuery(0.0, 181.0, 1000.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroRadius() {
        AircraftQuery(0.0, 0.0, 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInfiniteRadius() {
        AircraftQuery(0.0, 0.0, Double.POSITIVE_INFINITY)
    }

    @Test
    fun acceptsEmptySnapshot() {
        val snapshot = AircraftSnapshot(
            "fake", query, emptyList(), now
        )

        assertTrue(snapshot.isEmpty)
        assertEquals(0, snapshot.aircraftCount)
    }

    @Test
    fun countsAircraft() {
        val aircraft = Aircraft(
            identity = AircraftIdentity("test-001"),
            sourceId = "fake",
            receivedAt = now
        )

        val snapshot = AircraftSnapshot(
            "fake", query, listOf(aircraft), now
        )

        assertFalse(snapshot.isEmpty)
        assertEquals(1, snapshot.aircraftCount)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsAircraftFromDifferentSource() {
        val aircraft = Aircraft(
            identity = AircraftIdentity("test-001"),
            sourceId = "other",
            receivedAt = now
        )

        AircraftSnapshot(
            "fake", query, listOf(aircraft), now
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankSourceId() {
        DataSourceInfo(
            "", "Test", DataSourceType.LIVE, true
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankSourceName() {
        DataSourceInfo(
            "fake", "", DataSourceType.LIVE, true
        )
    }

    @Test
    fun sourceStartsIdle() {
        val status = DataSourceStatus("fake")

        assertEquals(DataSourceState.IDLE, status.state)
        assertEquals(0, status.consecutiveFailures)
        assertNull(status.lastSuccessAt)
        assertNull(status.lastError)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeFailureCount() {
        DataSourceStatus(
            sourceId = "fake",
            consecutiveFailures = -1
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeResponseTime() {
        DataSourceStatus(
            sourceId = "fake",
            lastResponseTimeMillis = -1
        )
    }

    @Test
    fun acceptsRateLimitError() {
        val error = DataSourceError(
            type = DataSourceErrorType.RATE_LIMIT,
            httpStatusCode = 429,
            occurredAt = now,
            retryAfter = now.plusSeconds(60)
        )

        assertEquals(429, error.httpStatusCode)
        assertEquals(now.plusSeconds(60), error.retryAfter)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidHttpStatus() {
        DataSourceError(
            type = DataSourceErrorType.UNKNOWN,
            httpStatusCode = 999,
            occurredAt = now
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsRetryTimeBeforeError() {
        DataSourceError(
            type = DataSourceErrorType.RATE_LIMIT,
            occurredAt = now,
            retryAfter = now.minusSeconds(1)
        )
    }
}
