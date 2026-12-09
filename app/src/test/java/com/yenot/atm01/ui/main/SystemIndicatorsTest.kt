package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import java.time.Instant
import java.time.OffsetDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemIndicatorsTest {

    @Test
    fun missingSourceRemainsInStandbyEvenWithInternetAndKnownSourceName() {
        val indicators = SystemUiState(internet = ConnectionState.CONNECTED, sourceName = "  Receiver  ")
            .toIndicators()

        assertEquals(IndicatorStatus.CONNECTED, indicators.net)
        assertEquals(IndicatorStatus.UNKNOWN, indicators.hardware)
        assertEquals(IndicatorStatus.UNKNOWN, indicators.source)
        assertEquals(IndicatorStatus.STANDBY, indicators.header)
        assertEquals("Receiver", indicators.sourceName)
    }

    @Test
    fun mapsAllSourceStatesIndependentlyOfInternet() {
        val expected = mapOf(
            DataSourceState.IDLE to (IndicatorStatus.IDLE to IndicatorStatus.STANDBY),
            DataSourceState.CONNECTING to (IndicatorStatus.CONNECTING to IndicatorStatus.CONNECTING),
            DataSourceState.ACTIVE to (IndicatorStatus.ACTIVE to IndicatorStatus.ACTIVE),
            DataSourceState.DEGRADED to (IndicatorStatus.DEGRADED to IndicatorStatus.DEGRADED),
            DataSourceState.UNAVAILABLE to (IndicatorStatus.UNAVAILABLE to IndicatorStatus.UNAVAILABLE)
        )

        assertEquals(DataSourceState.entries.toSet(), expected.keys)
        for ((state, statuses) in expected) {
            val indicators = SystemUiState(
                internet = ConnectionState.DISCONNECTED,
                sourceStatus = DataSourceStatus("source-id", state),
                sourceName = " "
            ).toIndicators()

            assertEquals(state.name, statuses.first, indicators.source)
            assertEquals(state.name, statuses.second, indicators.header)
            assertEquals(null, indicators.sourceName)
        }
    }

    @Test
    fun mapsConnectionStatesForInternetAndOptionalHardware() {
        val expected = mapOf(
            ConnectionState.UNKNOWN to (IndicatorStatus.UNKNOWN to IndicatorStatus.UNKNOWN),
            ConnectionState.CONNECTING to (IndicatorStatus.CONNECTING to IndicatorStatus.CONNECTING),
            ConnectionState.CONNECTED to (IndicatorStatus.CONNECTED to IndicatorStatus.CONNECTED),
            ConnectionState.DISCONNECTED to (IndicatorStatus.OFFLINE to IndicatorStatus.DISCONNECTED)
        )

        assertEquals(ConnectionState.entries.toSet(), expected.keys)
        for ((state, statuses) in expected) {
            val indicators = SystemUiState(internet = state, hardware = state).toIndicators()
            assertEquals(state.name, statuses.first, indicators.net)
            assertEquals(state.name, statuses.second, indicators.hardware)
        }
    }

    @Test
    fun distinguishesWaitingFaultConfirmedAndInactiveTones() {
        assertEquals(IndicatorTone.ACTIVE, IndicatorStatus.CONNECTED.tone)
        assertEquals(IndicatorTone.ACTIVE, IndicatorStatus.ACTIVE.tone)
        assertEquals(IndicatorTone.CAUTION, IndicatorStatus.CONNECTING.tone)
        assertEquals(IndicatorTone.CAUTION, IndicatorStatus.DEGRADED.tone)
        assertEquals(IndicatorTone.WARNING, IndicatorStatus.OFFLINE.tone)
        assertEquals(IndicatorTone.WARNING, IndicatorStatus.UNAVAILABLE.tone)
        assertEquals(IndicatorTone.INACTIVE, IndicatorStatus.DISCONNECTED.tone)
        assertEquals(IndicatorTone.INACTIVE, IndicatorStatus.UNKNOWN.tone)
        assertEquals(IndicatorTone.INACTIVE, IndicatorStatus.STANDBY.tone)
    }

    @Test
    fun utcClockPadsTimeAndHandlesMidnightAndAfternoon() {
        assertEquals("00:00:00 UTC", formatUtcClock(Instant.EPOCH))
        assertEquals("04:05:06 UTC", formatUtcClock(Instant.parse("2026-12-09T04:05:06.999Z")))
        assertEquals("23:59:59 UTC", formatUtcClock(Instant.parse("2026-12-09T23:59:59Z")))
    }

    @Test
    fun utcClockUsesUtcEvenWhenInputOriginatesInAnotherZone() {
        val instant = OffsetDateTime.parse("2026-12-10T02:03:04+03:00").toInstant()

        assertEquals("23:03:04 UTC", formatUtcClock(instant))
    }
}
