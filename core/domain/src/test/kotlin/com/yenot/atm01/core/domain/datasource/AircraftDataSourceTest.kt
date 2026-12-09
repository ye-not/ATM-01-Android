package com.yenot.atm01.core.domain.datasource

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AircraftDataSourceTest {

    private val query =
        AircraftQuery(55.75, 37.62, 100000.0)

    @Test
    fun startsIdleWithoutInternetRequirement() {
        val source = FakeAircraftDataSource()

        assertEquals(
            DataSourceState.IDLE,
            source.status.value.state
        )

        assertFalse(source.info.requiresInternet)
    }

    @Test
    fun collectionStartsAcquisition() = runTest {
        val source = FakeAircraftDataSource()

        val job = launch {
            source.observeAircraft(query).collect {}
        }

        runCurrent()

        assertEquals(
            DataSourceState.CONNECTING,
            source.status.value.state
        )

        job.cancelAndJoin()
    }

    @Test
    fun emitsExpectedEventSequence() = runTest {
        val source = FakeAircraftDataSource()

        val events = source.observeAircraft(query)
            .take(4)
            .toList()

        assertEquals(4, events.size)

        val first = events[0] as DataSourceEvent.Snapshot
        val failure = events[1] as DataSourceEvent.Failure
        val recovered = events[2] as DataSourceEvent.Snapshot
        val empty = events[3] as DataSourceEvent.Snapshot

        assertEquals(1, first.data.aircraftCount)
        assertEquals(query, first.data.query)

        assertEquals(
            DataSourceErrorType.TIMEOUT,
            failure.error.type
        )

        assertEquals(1, recovered.data.aircraftCount)
        assertTrue(empty.data.isEmpty)
        assertEquals(4000L, testScheduler.currentTime)
    }

    @Test
    fun updatesStatusDuringFailureAndRecovery() = runTest {
        val source = FakeAircraftDataSource()

        val job = launch {
            source.observeAircraft(query).collect {}
        }

        runCurrent()

        advanceTimeBy(1000)
        runCurrent()

        assertEquals(
            DataSourceState.ACTIVE,
            source.status.value.state
        )

        advanceTimeBy(1000)
        runCurrent()

        assertEquals(
            DataSourceState.DEGRADED,
            source.status.value.state
        )
        assertEquals(
            1, source.status.value.consecutiveFailures
        )
        assertNotNull(source.status.value.lastError)

        advanceTimeBy(1000)
        runCurrent()

        assertEquals(
            DataSourceState.ACTIVE,
            source.status.value.state
        )
        assertEquals(
            0, source.status.value.consecutiveFailures
        )
        assertNull(source.status.value.lastError)

        job.cancelAndJoin()
    }

    @Test
    fun cancellationReturnsSourceToIdle() = runTest {
        val source = FakeAircraftDataSource()

        val job = launch {
            source.observeAircraft(query).collect {}
        }

        advanceTimeBy(1500)
        runCurrent()

        job.cancelAndJoin()

        assertEquals(
            DataSourceState.IDLE,
            source.status.value.state
        )
    }

    @Test
    fun rejectsConcurrentCollectors() = runTest {
        val source = FakeAircraftDataSource()

        val first = launch {
            source.observeAircraft(query).collect {}
        }

        runCurrent()

        try {
            source.observeAircraft(query)
                .take(1)
                .toList()

            fail("Concurrent collector must be rejected")
        } catch (expected: IllegalStateException) {
            assertEquals(
                DataSourceState.CONNECTING,
                source.status.value.state
            )
        } finally {
            first.cancelAndJoin()
        }
    }

    @Test
    fun canRestartAfterCancellation() = runTest {
        val source = FakeAircraftDataSource()

        repeat(2) {
            val events = source.observeAircraft(query)
                .take(1)
                .toList()

            assertEquals(1, events.size)

            assertTrue(
                events.first() is DataSourceEvent.Snapshot
            )

            assertEquals(
                DataSourceState.IDLE,
                source.status.value.state
            )
        }
    }
}
