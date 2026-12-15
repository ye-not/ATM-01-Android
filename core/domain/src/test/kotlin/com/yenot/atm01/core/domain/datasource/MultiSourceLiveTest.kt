package com.yenot.atm01.core.domain.datasource

import com.yenot.atm01.core.domain.tracking.*
import com.yenot.atm01.core.model.*
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MultiSourceLiveTest {
    private val query = AircraftQuery(55.0, 37.0, 100000.0)
    private var time = Instant.ofEpochSecond(10)
    private val a = Provider("a")
    private val b = Provider("b")
    private val c = Provider("c")
    private val providers = listOf(a, b, c)
    private val live = MultiSourceLive(providers) { time }
    private lateinit var tracker: AircraftTracker
    private val frame get() = tracker.snapshots.value
    private val key = TrackKey("live", TrackKeyKind.ICAO24, "abc123")

    private inner class Provider(id: String, type: DataSourceType = DataSourceType.LIVE) : AircraftDataSource {
        override val info = DataSourceInfo(id, id, type, false)
        override val status = MutableStateFlow(DataSourceStatus(id))
        val events = Channel<DataSourceEvent>(1)
        var active = false

        override fun observeAircraft(query: AircraftQuery) = flow {
            active = true
            try {
                for (event in events) emit(event)
            } finally {
                active = false
            }
        }

        fun fix(second: Long, address: String? = "ABC123", code: String? = null, local: String = "1") =
            Aircraft(
                AircraftIdentity(local, address, registration = "SAME"),
                AircraftPosition(55.0, second.toDouble(), updatedAt = Instant.ofEpochSecond(second)),
                AircraftMotion(groundSpeedMetersPerSecond = second.toDouble()),
                flight = AircraftFlight("SAME"), sourceId = info.id, receivedAt = time, squawk = code
            )
    }

    private fun TestScope.start() = backgroundScope.launch {
        val policy = TrackingPolicy(Duration.ofSeconds(10), Duration.ofSeconds(20), Duration.ofSeconds(30), 10)
        val clock = TrackingClock { TrackingTime(time, Duration.between(Instant.EPOCH, time)) }
        tracker = AircraftTracker(live.info.id, policy, clock, StandardTestDispatcher(testScheduler))
        tracker.collect(live, query)
    }.also { runCurrent() }

    private suspend fun TestScope.send(provider: Provider, vararg aircraft: Aircraft) {
        provider.events.send(DataSourceEvent.Snapshot(AircraftSnapshot(provider.info.id, query, aircraft.toList(), time)))
        runCurrent()
    }

    @Test
    fun threeProvidersShareOneTrackAndKeepTheirUniqueTargets() = runTest {
        start()
        providers.forEachIndexed { index, provider ->
            send(provider, provider.fix(6L + index), provider.fix(8, "00000${index + 1}", local = "2"))
            assertEquals(index + 2, frame.trackedCount)
        }
        assertEquals("c", frame.targets.getValue(key).positionObservation?.providerId)
        assertEquals(3, frame.history.tracks.getValue(key).size)
    }

    @Test fun liveQualityTieSupplementAndImpossibleJump() = runTest {
        val fi = Provider("adsb.fi")
        val merged = MultiSourceLive(listOf(fi,b))
        val policy = TrackingPolicy(Duration.ofSeconds(10),Duration.ofSeconds(20),Duration.ofSeconds(40),10,
            liveIntervals = mapOf("adsb.fi" to 10000L,"b" to 15000L))
        tracker = AircraftTracker("live",policy,TrackingClock { TrackingTime(time,Duration.ZERO) },
            StandardTestDispatcher(testScheduler))
        backgroundScope.launch { tracker.collect(merged,query) }
        runCurrent()
        send(b,b.fix(8,code = "7700"))
        send(fi,fi.fix(8,code = "1200").copy(identity = AircraftIdentity("2","abc123"),
            motion = AircraftMotion(headingDegrees = 90.0)))
        val track = frame.targets.getValue(key)
        assertEquals("adsb.fi",track.positionObservation?.providerId)
        assertEquals("SAME",track.latestObservation.identity.registration)
        assertEquals(8.0,track.positionObservation?.motion?.groundSpeedMetersPerSecond)
        assertTrue(frame.emergencies.isNotEmpty())
        send(b,b.fix(9))
        assertEquals("7700",frame.targets.getValue(key).latestObservation.squawk)
        assertEquals(8.0,frame.targets.getValue(key).positionObservation?.position?.longitude)
        assertEquals(1,tracker.responses["b"]?.other)
        send(b,b.fix(9).copy(position = AircraftPosition(55.0,8.0001,updatedAt = Instant.ofEpochSecond(9))))
        assertEquals("b",frame.targets.getValue(key).positionObservation?.providerId)
    }

    @Test
    fun lateAndRepeatedFixesPreserveMotionAndHistory() = runTest {
        start()
        send(a, a.fix(9))
        time = time.plusSeconds(1)
        send(b, b.fix(6, "abc123"))
        send(c, c.fix(9).copy(motion = AircraftMotion()))
        send(a, a.fix(9))
        val fix = frame.targets.getValue(key).positionObservation!!
        assertEquals("a", fix.providerId)
        assertEquals(9.0, fix.position?.longitude)
        assertEquals(9.0, fix.motion.groundSpeedMetersPerSecond)
        assertEquals(1, frame.history.tracks.getValue(key).size)
    }

    @Test
    fun localIdsAreScopedAndPromotionSurvivesHandover() = runTest {
        start()
        send(a, a.fix(5, null, local = "abcdef"))
        send(b, b.fix(5, null, local = "abcdef"))
        assertEquals(2, frame.trackedCount)
        send(a, a.fix(6, local = "abcdef"))
        send(b, b.fix(7, local = "abcdef"))
        send(a, a.fix(8, null, local = "abcdef"))
        assertEquals(setOf(key), frame.targets.keys)
        assertEquals("a", frame.targets.getValue(key).positionObservation?.providerId)
    }

    @Test
    fun conflictingAddressesRejectAmbiguousLocalUpdate() = runTest {
        start()
        send(a, a.fix(6), a.fix(7, "def456"))
        send(a, a.fix(8, null))
        assertNull(frame.reportedCount)
        assertEquals(2, frame.targets.size)
        assertEquals(Instant.ofEpochSecond(6), frame.targets.getValue(key).lastObservedAt)
    }

    @Test
    fun explicitCodeHasItsOwnTimelineAcrossHandover() = runTest {
        start()
        send(a, a.fix(4, code = "7700"))
        val id = frame.emergencies.getValue(key).id
        send(b, b.fix(6, code = "7700"))
        send(c, c.fix(9))
        send(a, a.fix(5, code = "1200"))
        assertEquals(id, frame.emergencies.getValue(key).id)
        assertTrue(frame.recentEvents.isEmpty())
        send(b, b.fix(8, code = "1200"))
        assertTrue(frame.emergencies.isEmpty())
        assertEquals(id, frame.recentEvents.single().id)
        assertEquals("c", frame.targets.getValue(key).positionObservation?.providerId)
    }

    @Test
    fun laterReceiptOfSameFixCannotClearEmergencyOrRefreshPosition() = runTest {
        start()
        send(a, a.fix(9, code = "7700"))
        val id = frame.emergencies.getValue(key).id
        time = time.plusSeconds(5)
        send(b, b.fix(9, code = "1200"))
        assertEquals(id, frame.emergencies.getValue(key).id)
        assertEquals(Instant.ofEpochSecond(9), frame.targets.getValue(key).lastObservedAt)
        send(b, b.fix(10, code = "1200"))
        assertTrue(frame.emergencies.isEmpty())
    }

    @Test
    fun failureEmptyRecoveryAndExpiryAreIndependent() = runTest {
        start()
        send(a, a.fix(10))
        val error = DataSourceError(DataSourceErrorType.TIMEOUT, occurredAt = time)
        b.events.send(DataSourceEvent.Failure("b", error))
        runCurrent()
        assertEquals(error, frame.status?.lastError)
        send(c, c.fix(10, "def456"))
        assertEquals(DataSourceState.DEGRADED, live.status.value.state)
        send(b)
        assertEquals(0, frame.reportedCount)
        assertEquals(DataSourceState.ACTIVE, live.status.value.state)
        assertEquals(2, frame.trackedCount)
        send(b, b.fix(10, "123456"))
        assertEquals(3, frame.trackedCount)
        for (stage in listOf(TrackState.STALE, TrackState.LOST)) {
            time = time.plusSeconds(10)
            tracker.advanceTime()
            assertTrue(frame.targets.size == 3 && frame.targets.values.all { it.state == stage })
        }
    }

    @Test
    fun thrownExceptionDoesNotCancelOtherProviders() = runTest {
        start()
        a.events.close(IllegalStateException())
        runCurrent()
        assertEquals(DataSourceErrorType.UNKNOWN, frame.status?.lastError?.type)
        send(b, b.fix(10))
        assertEquals(1, frame.trackedCount)
    }

    @Test
    fun cancellationStopsEveryProviderAndRestartIsClean() = runTest {
        val job = start()
        assertTrue(providers.all { it.active })
        send(a, a.fix(9, code = "7700"))
        job.cancelAndJoin()
        assertTrue(providers.none { it.active })
        assertEquals(DataSourceState.IDLE, live.status.value.state)
        start()
        send(b, b.fix(10, null))
        assertEquals(TrackKeyKind.SOURCE_LOCAL, frame.targets.keys.single().kind)
        assertTrue(frame.emergencies.isEmpty())
    }

    @Test
    fun rejectsMixedModesAndDuplicateIds() {
        for (type in listOf(DataSourceType.REPLAY, DataSourceType.SIMULATOR)) {
            assertThrows(IllegalArgumentException::class.java) { MultiSourceLive(listOf(a, Provider("x", type))) }
        }
        assertThrows(IllegalArgumentException::class.java) { MultiSourceLive(listOf(a, Provider("a"))) }
    }
}
