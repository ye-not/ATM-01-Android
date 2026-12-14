package com.yenot.atm01.core.domain.tracking

import com.yenot.atm01.core.domain.datasource.AircraftDataSource
import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.AircraftSnapshot
import com.yenot.atm01.core.domain.datasource.DataSourceError
import com.yenot.atm01.core.domain.datasource.DataSourceErrorType
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.datasource.DataSourceInfo
import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.events.*
import com.yenot.atm01.core.domain.events.EmergencyCategory
import com.yenot.atm01.core.domain.radar.AlertRadius
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.core.domain.radar.RadarFilters
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftFlight
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AircraftTrackerTest {
    @Test fun journalMergesAliasesAndCodeTransitions() = runTest {
        val journal = Journal(DataSourceType.SIMULATOR, SOURCE)
        val rows = mutableListOf<Entry>()
        val alerts = mutableListOf<Entry>()
        val fixes = mutableListOf<Fix>()
        tracker.onPublished = { frame, at ->
            val batch = journal.frame(frame, at)
            rows.addAll(batch.entries.filter { it.topic == Topic.EMERGENCY })
            alerts.addAll(batch.alerts)
            fixes.addAll(batch.fixes)
        }
        val first = aircraft("local").copy(squawk = "7700")
        send(first,first)
        clock.moveTo(1)
        send(aircraft("local","aabbcc",1))
        send(first)
        clock.moveTo(2)
        send(aircraft("local","aabbcc",2).copy(squawk = "7600"))
        clock.moveTo(3)
        send(aircraft("local","aabbcc",3).copy(squawk = "1200"))
        assertEquals(1,rows.map { it.id }.distinct().size)
        assertEquals("CLEARED", rows.last().status)
        assertEquals(listOf("7700","7600"),alerts.map { it.reason })
        assertEquals(4, fixes.size)
        assertFalse(Journal(DataSourceType.LIVE,SOURCE).persistent)
    }

    @Test fun coalescesWatchAndSpecialWithoutMatchingSubstrings() = runTest {
        val rules = EventOptions.factory + Rule(MatchField.CALLSIGN,setOf("TEST1"),"demo")
        val owner = Journal(DataSourceType.SIMULATOR,SOURCE)
        val a = aircraft().copy(identity = AircraftIdentity("test-a", aircraftType = "IL-76"),
            flight = AircraftFlight(" test1 "))
        assertTrue(EventOptions(rules).valid())
        assertFalse(EventOptions(rules + rules.last()).valid())
        assertFalse(rules.last().matches(a.copy(flight = AircraftFlight("TEST10"))))
        send(a)
        val first = owner.frame(current,clock.utc,rules)
        assertEquals(2,first.entries.count { it.topic != Topic.SYSTEM })
        assertEquals(1,first.alerts.size)
        assertFalse(EventOptions().sounds(first.alerts.single()))
        assertTrue(EventOptions(simulatorSound = true).sounds(first.alerts.single()))
        assertTrue(owner.frame(current,clock.utc,rules).alerts.isEmpty())
        clock.moveTo(20)
        tracker.advanceTime()
        assertTrue(owner.frame(current,clock.utc,rules).alerts.isEmpty())
        clock.moveTo(31)
        tracker.advanceTime()
        assertTrue(owner.frame(current,clock.utc,rules).entries.any { it.status == "REMOVED" })
        clock.moveTo(32)
        send(a.copy(position=aircraft(positionTime=32).position,receivedAt=clock.utc))
        assertEquals(1,owner.frame(current,clock.utc,rules).alerts.size)
    }

    @Test fun independentGlobalAndLocalShareOneEpisode() = runTest {
        send(aircraft("a","abcdef").copy(squawk = "7700"))
        val global = GlobalEmergencyChannel { current.emergencies.values.toList() }
        val journal = Journal(DataSourceType.SIMULATOR,SOURCE,global = global)
        val remote = journal.frame(AirspaceSnapshot.NO_SOURCE,clock.utc).alerts.single()
        val local = journal.frame(current,clock.utc)
        assertTrue(local.alerts.isEmpty())
        assertTrue(local.entries.filter { it.topic == Topic.EMERGENCY }.all { it.id == remote.id })
        assertTrue(journal.frame(AirspaceSnapshot.NO_SOURCE,clock.utc).alerts.isEmpty())
    }

    @Test fun alertRadiusControlsOnlyLocalSignals() = runTest {
        send(aircraft("a","abcdef").copy(squawk = "7700"))
        val journal = Journal(DataSourceType.SIMULATOR,SOURCE)
        val delta = journal.frame(current,clock.utc)
        val home = GeoPoint(50.0,37.0)
        val muted = delta.forAlerts(AlertRadius.OFF,home,current)
        assertTrue(muted.alerts.isEmpty())
        assertEquals(delta.entries,muted.entries)
        assertEquals(1,delta.forAlerts(AlertRadius.NM_25,home,current).alerts.size)
        assertTrue(delta.forAlerts(AlertRadius.NM_25,GeoPoint(52.0,37.0),current).alerts.isEmpty())
        val remote = Journal(DataSourceType.SIMULATOR,SOURCE,global = GlobalEmergencyChannel { current.emergencies.values.toList() })
        assertEquals(1,remote.frame(current,clock.utc).forAlerts(AlertRadius.OFF,home,current).alerts.size)
        assertTrue(journal.frame(current,clock.utc).alerts.isEmpty())
    }

    @Test fun clockNeedsIndependentAdvancingEvidence() {
        val oldData = Receipt(UTC,0,0,0,0,0,0,0,UTC.minusSeconds(144000),UTC)
        assertFalse(oldData.checked(null).clockError)
        assertFalse(oldData.copy(at=UTC.plusSeconds(20),server=UTC.plusSeconds(20)).checked(oldData).clockError)
        assertFalse(oldData.copy(at=UTC.plusSeconds(144000)).checked(oldData).clockError)
    }

    @Test fun liveBoundariesAndReceipt() = runTest {
        for (interval in listOf(10L,15L,20L,30L,60L)) {
            val policy = TrackingPolicy(seconds(10),seconds(20),seconds(40),1000,
                liveIntervals = mapOf("p" to interval*1000))
            val time = ManualClock()
            val live = AircraftTracker(SOURCE,policy,time)
            val fix = aircraft().copy(providerId="p")
            suspend fun feed(vararg rows: Aircraft) = live.accept(DataSourceEvent.Snapshot(
                AircraftSnapshot(SOURCE,query,rows.toList(),time.utc,provider="p",httpDate=time.utc.plusSeconds(144000))))
            time.moveTo(interval+4)
            feed(fix)
            assertEquals(TrackState.CURRENT,live.snapshots.value.targets.values.single().state)
            time.moveTo(interval+5)
            val first = aircraft("old").copy(providerId="p")
            feed(fix,first,aircraft("future",positionTime=999).copy(providerId="p"),aircraft("none",positionTime=null).copy(providerId="p"))
            val response = live.responses.getValue("p")
            assertEquals(listOf(4,1,1,1,1),listOf(response.received,response.accepted,response.future,response.duplicates,response.missing))
            assertTrue(response.clockError)
            assertEquals(TrackState.STALE,live.snapshots.value.targets.getValue(local("old")).state)
            assertEquals(seconds(10),policy.forProvider("p").extrapolateFor)
            time.moveTo(interval*3)
            live.advanceTime()
            assertEquals(TrackState.LOST,live.snapshots.value.targets.getValue(local("old")).state)
            time.moveTo(interval*6)
            live.advanceTime()
            assertFalse(local("old") in live.snapshots.value.targets)
        }
    }

    private val clock = ManualClock()
    private val query = AircraftQuery(55.0, 37.0, 100_000.0)
    private val tracker = AircraftTracker(SOURCE, TrackingPolicy(seconds(10), seconds(20), seconds(30), 4), clock)

    @Test
    fun singleAndMultipleObservationsProduceImmutableSnapshots() = runTest {
        assertNull(current.trackedCount)
        assertTrue(current.targets.isEmpty())
        assertEquals(DataSourceState.IDLE, current.status?.state)
        send(aircraft("A"))
        val first = current
        send(aircraft("B"), aircraft("C"))
        assertEquals(2, current.reportedCount)
        assertEquals(3, current.trackedCount)
        assertEquals(setOf(local("A")), first.targets.keys)
        assertThrows(UnsupportedOperationException::class.java) {
            (first.targets as MutableMap<TrackKey, TrackedAircraft>).clear()
        }
    }

    @Test
    fun normalizedIcaoCoalescesDuplicatesAndUsesTheFreshestFixRegardlessOfOrder() = runTest {
        clock.moveTo(5)
        val fresh = aircraft("new", "ABCDEF", 5)
        send(fresh, aircraft("old", "abcdef", 1), fresh)
        assertEquals(1, current.reportedCount)
        val track = current.targets.getValue(icao("abcdef"))
        assertEquals(fresh, track.positionObservation)
        assertEquals(clock.utc, track.lastObservedAt)
        assertEquals("new", track.latestObservation.identity.id)
    }

    @Test
    fun missingIcaoUsesSourceIdAndCanBePromotedAndUpdatedThroughAnUnambiguousAlias() = runTest {
        send(aircraft("A"), aircraft("B"))
        val originalStart = current.targets.getValue(local("A")).trackedSince
        assertEquals(setOf(local("A"), local("B")), current.targets.keys)
        clock.moveTo(1)
        send(aircraft("A", "AABBCC", 1))
        assertEquals(originalStart, current.targets.getValue(icao("aabbcc")).promotedFrom[local("A")])
        assertEquals(setOf(icao("aabbcc"), local("B")), current.targets.keys)
        clock.moveTo(2)
        send(aircraft("A", positionTime = 2).copy(flight = AircraftFlight("TEST002")))
        clock.moveTo(3)
        send(aircraft("A", positionTime = 3).copy(flight = AircraftFlight("TEST003")))
        assertEquals(setOf(icao("aabbcc"), local("B")), current.targets.keys)
        assertEquals("TEST003", current.targets.getValue(icao("aabbcc")).latestObservation.flight.callsign)
    }

    @Test
    fun collidingLocalIdsWithDifferentIcaosStaySeparateAndAmbiguousAliasesAreIgnored() = runTest {
        send(aircraft("A"))
        clock.moveTo(1)
        send(aircraft("A", "aaa111", 1), aircraft("A", "bbb222", 1), aircraft("A", positionTime = 1))
        assertEquals(setOf(icao("aaa111"), icao("bbb222")), current.targets.keys)
        assertEquals(2, current.reportedCount)
        clock.moveTo(2)
        send(aircraft("A", positionTime = 2))
        assertNull(current.reportedCount)
        assertTrue(current.targets.values.all { it.lastObservedAt == UTC.plusSeconds(1) })
    }

    @Test
    fun samePollIsIdempotentAndNewReceiptDoesNotRefreshATimedPosition() = runTest {
        val original = aircraft()
        send(original)
        val first = current
        send(original)
        assertSame(first, current)
        clock.moveTo(10)
        send(original.copy(receivedAt = clock.utc))
        assertEquals(TrackState.STALE, only.state)
        assertEquals(UTC, only.lastObservedAt)
        assertEquals(original, only.positionObservation)
    }

    @Test
    fun lateAndPartialObservationsCannotRollBackPositionOrMixMotionCohorts() = runTest {
        clock.moveTo(4)
        val fresh = aircraft(positionTime = 4).copy(motion = AircraftMotion(0.0, 180.0))
        send(fresh)
        clock.moveTo(5)
        send(aircraft(positionTime = 1).copy(flight = AircraftFlight("TEST-OLD")))
        assertEquals(fresh, only.latestObservation)
        assertEquals(fresh, only.positionObservation)
        val metadata = aircraft(positionTime = null).copy(
            lastSeenAt = clock.utc, motion = AircraftMotion(90.0), flight = AircraftFlight("TEST-NEW")
        )
        send(metadata)
        assertEquals(metadata, only.latestObservation)
        assertEquals(fresh, only.positionObservation)
        assertEquals(UTC.plusSeconds(4), only.lastObservedAt)
        assertEquals(0.0, only.aircraftForDisplay().motion.groundSpeedMetersPerSecond)

        clock.moveTo(6)
        send(aircraft(positionTime = 6).copy(motion = AircraftMotion()))
        assertNull(only.aircraftForDisplay().motion.groundSpeedMetersPerSecond)
        assertEquals(UTC.plusSeconds(6), only.positionObservation?.position?.updatedAt)
    }

    @Test
    fun undatedAndFuturePositionsHaveNoFalseFreshness() = runTest {
        send(aircraft(positionTime = 1))
        assertNull(current.reportedCount)
        assertTrue(current.targets.isEmpty())
        val undated = aircraft(positionTime = null).copy(position = AircraftPosition(55.0, 37.0))
        send(undated)
        val initial = only
        assertEquals(TrackState.STALE, initial.state)
        assertNull(initial.lastObservedAt)
        clock.moveTo(20)
        send(undated.copy(receivedAt = clock.utc))
        assertEquals(TrackState.LOST, only.state)
        clock.moveTo(30)
        send(undated.copy(receivedAt = clock.utc))
        assertTrue(current.targets.isEmpty())
        clock.moveTo(31)
        send(aircraft(positionTime = 31))
        assertEquals(TrackState.CURRENT, only.state)
    }

    @Test
    fun explicitContactCanAgeATargetWithoutPretendingThereIsAPosition() = runTest {
        val observation = aircraft(positionTime = null).copy(lastSeenAt = UTC)
        send(observation)
        assertEquals(TrackState.CURRENT, only.state)
        assertNull(only.positionObservation)
        assertNull(only.aircraftForDisplay().position)
        clock.moveTo(20)
        tracker.advanceTime()
        assertEquals(TrackState.LOST, only.state)
    }

    @Test
    fun contactDoesNotMakeAnUndatedPositionCurrent() = runTest {
        send(aircraft(positionTime = null).copy(lastSeenAt = UTC))
        clock.moveTo(1)
        send(aircraft(positionTime = null).copy(position = AircraftPosition(55.0, 37.0), lastSeenAt = clock.utc))
        assertNull(only.lastObservedAt)
        assertEquals(TrackState.STALE, only.state)
        assertNull(only.aircraftForDisplay().position?.updatedAt)
    }

    @Test
    fun emptySuccessAndFailureHaveDifferentStatusAndDoNotEvictRetainedTracks() = runTest {
        tracker.accept(failure(0))
        assertNull(current.reportedCount)
        assertEquals(DataSourceState.DEGRADED, current.status?.state)
        tracker.accept(failure(0))
        assertEquals(1, current.status?.consecutiveFailures)
        clock.moveTo(1)
        send()
        assertEquals(0, current.reportedCount)
        assertEquals(0, current.trackedCount)
        assertEquals(DataSourceState.ACTIVE, current.status?.state)
        send(aircraft(positionTime = 1))
        val before = only
        clock.moveTo(2)
        tracker.accept(failure(2))
        assertEquals(before, only)
        assertEquals(1, current.reportedCount)
        val queryElsewhere = AircraftQuery(-55.0, -37.0, 70_000.0)
        clock.moveTo(3)
        send(query = queryElsewhere)
        assertEquals(queryElsewhere, current.lastSuccessfulQuery)
        assertEquals(0, current.reportedCount)
        assertEquals(1, current.trackedCount)
        assertEquals(before, only)
        tracker.accept(failure(1))
        assertEquals(DataSourceState.ACTIVE, current.status?.state)
    }

    @Test
    fun freshnessLossAndRetentionBoundariesUseObservationAgeAndOnlyFreshDataRevives() = runTest {
        send(aircraft())
        clock.moveTo(9)
        tracker.advanceTime()
        assertEquals(TrackState.CURRENT, only.state)
        clock.moveTo(10)
        tracker.advanceTime()
        assertEquals(TrackState.STALE, only.state)
        clock.moveTo(19)
        tracker.advanceTime()
        assertEquals(TrackState.STALE, only.state)
        clock.moveTo(20)
        send(aircraft(positionTime = 10))
        assertEquals(TrackState.LOST, only.state)
        assertEquals(UTC, only.lastObservedAt)
        send(aircraft(positionTime = 20))
        assertEquals(TrackState.CURRENT, only.state)
        clock.moveTo(49)
        tracker.advanceTime()
        assertEquals(TrackState.LOST, only.state)
        clock.moveTo(50)
        send(aircraft(positionTime = 39))
        assertTrue(current.targets.isEmpty())
        send(aircraft(positionTime = 50))
        assertEquals(TrackState.CURRENT, only.state)
    }

    @Test
    fun absoluteClockJumpsAndRegressingTickDoNotChangeAge() = runTest {
        send(aircraft())
        val first = current
        clock.utc = UTC.plusSeconds(10_000)
        clock.elapsed = seconds(9)
        tracker.advanceTime()
        assertSame(first, current)
        clock.utc = UTC.minusSeconds(10_000)
        clock.elapsed = seconds(10)
        send(aircraft(positionTime = 10))
        assertEquals(TrackState.CURRENT, only.state)
        assertEquals(UTC.plusSeconds(10), only.lastObservedAt)
        clock.elapsed = seconds(30)
        tracker.advanceTime()
        clock.elapsed = seconds(0)
        tracker.advanceTime()
        assertEquals(TrackState.LOST, only.state)
    }

    @Test
    fun concurrentEventsAndTicksPublishOnlyConsistentState() = runTest {
        clock.moveTo(9)
        val jobs = (0L..9L).map { age ->
            launch { send(aircraft(positionTime = age)) }
        } + launch { tracker.advanceTime() }
        jobs.joinAll()
        assertEquals(UTC.plusSeconds(9), only.lastObservedAt)
        assertEquals(only.lastObservedAt, only.positionObservation?.position?.updatedAt)
        assertEquals(1, current.trackedCount)
        tracker.accept(DataSourceEvent.Failure("another-source", failure(9).error))
        assertEquals(DataSourceState.ACTIVE, current.status?.state)
    }

    @Test
    fun sourceCollectionHasOneOwnerAndCanBeCancelledAndReplacedForAnotherQuery() = runTest {
        for (type in DataSourceType.entries) {
            val started = CompletableDeferred<AircraftQuery>()
            val stopped = CompletableDeferred<Unit>()
            val source = object : AircraftDataSource {
                override val info = DataSourceInfo(SOURCE, "Synthetic test source", type, false)
                override val status = MutableStateFlow(DataSourceStatus(SOURCE))
                override fun observeAircraft(query: AircraftQuery) = flow {
                    try {
                        emit(DataSourceEvent.Snapshot(snapshot(listOf(aircraft()), query)))
                        started.complete(query)
                        awaitCancellation()
                    } finally {
                        stopped.complete(Unit)
                    }
                }
            }
            val newQuery = query.copy(radiusMeters = query.radiusMeters + type.ordinal)
            val job = launch { tracker.collect(source, newQuery) }
            assertEquals(newQuery, started.await())
            try {
                tracker.collect(source, newQuery)
                fail("A second subscriber was accepted")
            } catch (_: IllegalStateException) {
                assertEquals(1, current.trackedCount)
            }
            job.cancelAndJoin()
            stopped.await()
            assertEquals(newQuery, current.lastSuccessfulQuery)
            assertEquals(1, current.trackedCount)
        }
    }

    @Test
    fun capacityAndRetentionBoundRepeatedArrivalAndExpiry() = runTest {
        repeat(40) { cycle ->
            clock.moveTo(cycle * 31L)
            send(*Array(9) { aircraft("$cycle-$it", positionTime = cycle * 31L) })
            assertEquals(4, current.targets.size)
            assertEquals(9, current.reportedCount)
        }
        clock.moveTo(40 * 31L)
        tracker.advanceTime()
        assertTrue(current.targets.isEmpty())
    }

    @Test
    fun emergencyObservationsAreDeduplicatedAndOnlyExplicitCodesCloseOrChangeAnEvent() = runTest {
        val first = aircraft().copy(squawk = "7500", flight = AircraftFlight("TEST001"))
        send(first, first)
        val hijack = current.emergencies.values.single()
        assertEquals(EmergencyCategory.HIJACK, hijack.category)
        assertEquals("TEST001", hijack.callsign)
        clock.moveTo(1)
        send(aircraft(positionTime = 1).copy(squawk = "7500"))
        assertEquals(hijack.id, current.emergencies.values.single().id)
        assertEquals(clock.utc, current.emergencies.values.single().lastObservedAt)
        clock.moveTo(2)
        send(aircraft(positionTime = 2))
        assertEquals(hijack.id, current.emergencies.values.single().id)
        assertEquals(UTC.plusSeconds(1), current.emergencies.values.single().lastObservedAt)
        assertEquals(aircraft(positionTime = 2).position?.coordinates, current.emergencies.values.single().lastPosition)
        send(aircraft(positionTime = 0).copy(squawk = "1200"))
        assertTrue(current.recentEvents.isEmpty())
        clock.moveTo(3)
        send(aircraft(positionTime = 3).copy(squawk = "7600"))
        val radioFailure = current.emergencies.values.single()
        assertEquals(EmergencyCategory.RADIO_FAILURE, radioFailure.category)
        assertNotEquals(hijack.id, radioFailure.id)
        assertEquals(AviationEventState.CHANGED, current.recentEvents.single().state)
        clock.moveTo(4)
        send(aircraft(positionTime = 4).copy(squawk = "1200"))
        assertTrue(current.emergencies.isEmpty())
        assertEquals(AviationEventState.CLEARED, current.recentEvents.last().state)
    }

    @Test
    fun keyPromotionAndLossPreserveEmergencyAndFilterBypassUntilRemoval() = runTest {
        send(aircraft().copy(squawk = "7700", motion = AircraftMotion(onGround = true)))
        val id = current.emergencies.values.single().id
        clock.moveTo(1)
        send(aircraft(icao = "aabbcc", positionTime = 1).copy(motion = AircraftMotion(onGround = true)))
        val key = icao("aabbcc")
        assertEquals(id, current.emergencies.getValue(key).id)
        val filters = RadarFilters(showGround = false)
        assertEquals(setOf(key), filters.hiddenTracks(current.targets, null, emptySet()))
        assertTrue(filters.hiddenTracks(current.targets, null, current.emergencies.keys).isEmpty())
        clock.moveTo(12)
        tracker.advanceTime()
        assertEquals(TrackState.STALE, only.state)
        assertEquals(AviationEventState.ACTIVE, current.emergencies.getValue(key).state)
        clock.moveTo(22)
        tracker.advanceTime()
        assertEquals(TrackState.LOST, only.state)
        assertEquals(AviationEventState.DATA_LOST, current.emergencies.getValue(key).state)
        clock.moveTo(23)
        send(aircraft(icao = "aabbcc", positionTime = 23))
        assertEquals(id, current.emergencies.getValue(key).id)
        assertEquals(AviationEventState.ACTIVE, current.emergencies.getValue(key).state)
        clock.moveTo(54)
        tracker.advanceTime()
        assertTrue(current.emergencies.isEmpty())
        assertEquals(id, current.recentEvents.single().id)
        assertEquals(AviationEventState.DATA_LOST, current.recentEvents.single().state)
    }

    @Test
    fun newerCanonicalClearSurvivesUnknownCodeAndDelayedLink() = runTest {
        send(aircraft("local").copy(squawk = "7700"))
        val localEvent = current.emergencies.getValue(local("local"))
        clock.moveTo(2)
        send(aircraft("canonical", "aabbcc", 2).copy(squawk = "1200"))
        clock.moveTo(3)
        send(aircraft("canonical", "aabbcc", 3))
        clock.moveTo(4)
        val delayedLink = aircraft("local", "aabbcc", 1).copy(squawk = "7700")
        send(delayedLink, delayedLink)
        assertEquals(setOf(icao("aabbcc")), current.targets.keys)
        assertTrue(current.emergencies.isEmpty())
        val closed = current.recentEvents.single()
        assertEquals(localEvent.id, closed.id)
        assertEquals(icao("aabbcc"), closed.trackKey)
        assertEquals(AviationEventState.CLEARED, closed.state)
        send(delayedLink)
        assertTrue(current.emergencies.isEmpty())
        assertEquals(listOf(closed), current.recentEvents)
    }

    @Test
    fun newerLocalEmergencySurvivesOlderCanonicalNormalCode() = runTest {
        send(aircraft("canonical", "aabbcc").copy(squawk = "1200"))
        clock.moveTo(2)
        send(aircraft("local", positionTime = 2).copy(squawk = "7700"))
        val id = current.emergencies.getValue(local("local")).id
        clock.moveTo(3)
        send(aircraft("local", "aabbcc", 1))
        assertEquals(id, current.emergencies.getValue(icao("aabbcc")).id)
        assertTrue(current.recentEvents.isEmpty())
    }

    @Test
    fun canonicalUnknownCodeKeepsTheLocalEmergencyAndRefreshesItsPosition() = runTest {
        send(aircraft("local").copy(squawk = "7700"))
        val before = current.emergencies.getValue(local("local"))
        clock.moveTo(2)
        val canonical = aircraft("canonical", "aabbcc", 2)
        send(canonical)
        clock.moveTo(3)
        send(aircraft("local", "aabbcc", 1))
        val after = current.emergencies.getValue(icao("aabbcc"))
        assertEquals(before.id, after.id)
        assertEquals(before.lastObservedAt, after.lastObservedAt)
        assertEquals(canonical.position?.coordinates, after.lastPosition)
        assertTrue(current.recentEvents.isEmpty())
    }

    @Test
    fun matchingEmergencyCodesOnBothTracksCoalesceWithoutADuplicateEvent() = runTest {
        send(aircraft("local").copy(squawk = "7700"))
        clock.moveTo(2)
        send(aircraft("canonical", "aabbcc", 2).copy(squawk = "7700"))
        val canonical = current.emergencies.getValue(icao("aabbcc"))
        clock.moveTo(3)
        send(aircraft("local", "aabbcc", 1).copy(squawk = "7700"))
        val merged = current.emergencies.values.single()
        assertEquals(canonical.id, merged.id)
        assertEquals(UTC, merged.firstObservedAt)
        assertEquals(UTC.plusSeconds(2), merged.lastObservedAt)
        assertTrue(current.recentEvents.isEmpty())
    }

    @Test
    fun conflictingEmergencyCodesOnBothTracksUseTheNewerConfirmation() = runTest {
        send(aircraft("canonical", "aabbcc").copy(squawk = "7600"))
        val originalId = current.emergencies.getValue(icao("aabbcc")).id
        clock.moveTo(2)
        send(aircraft("local", positionTime = 2).copy(squawk = "7700"))
        val latestId = current.emergencies.getValue(local("local")).id
        clock.moveTo(3)
        send(aircraft("local", "aabbcc", 1).copy(squawk = "7600"))
        assertEquals(latestId, current.emergencies.values.single().id)
        val previous = current.recentEvents.single()
        assertEquals(originalId, previous.id)
        assertEquals(AviationEventState.CHANGED, previous.state)
    }

    @Test
    fun delayedMergeDoesNotDuplicateAnArchivedEpisodeWithDifferentConfirmationTimes() = runTest {
        send(aircraft("local").copy(squawk = "7700"))
        clock.moveTo(1)
        send(aircraft("canonical", "aabbcc", 1).copy(squawk = "7700"))
        clock.moveTo(2)
        send(aircraft("canonical", "aabbcc", 2).copy(squawk = "1200"))
        val closed = current.recentEvents.single()
        clock.moveTo(3)
        send(aircraft("local", "aabbcc", 1))
        assertTrue(current.emergencies.isEmpty())
        assertEquals(listOf(closed), current.recentEvents)
    }

    @Test
    fun delayedMergeKeepsTwoEpisodesSeparatedByAClear() = runTest {
        send(aircraft("canonical", "aabbcc").copy(squawk = "7700"))
        clock.moveTo(1)
        send(aircraft("canonical", "aabbcc", 1).copy(squawk = "1200"))
        val first = current.recentEvents.single()
        clock.moveTo(2)
        send(aircraft("local", positionTime = 2).copy(squawk = "7700"))
        val secondId = current.emergencies.getValue(local("local")).id
        clock.moveTo(3)
        send(aircraft("canonical", "aabbcc", 3).copy(squawk = "1200"))
        clock.moveTo(4)
        send(aircraft("local", "aabbcc", 2))
        assertTrue(current.emergencies.isEmpty())
        assertEquals(first, current.recentEvents.first())
        assertEquals(listOf(first.id, secondId), current.recentEvents.map { it.id })
        assertTrue(current.recentEvents.all { it.state == AviationEventState.CLEARED })
    }

    @Test
    fun delayedMergeDoesNotBackdateAReopenedEmergencyAcrossAClear() = runTest {
        send(aircraft("local").copy(squawk = "7700"), aircraft("canonical", "aabbcc").copy(squawk = "7700"))
        clock.moveTo(2)
        send(aircraft("canonical", "aabbcc", 2).copy(squawk = "1200"))
        val closed = current.recentEvents.single()
        clock.moveTo(3)
        send(aircraft("canonical", "aabbcc", 3).copy(squawk = "7700"))
        val reopened = current.emergencies.getValue(icao("aabbcc"))
        clock.moveTo(4)
        send(aircraft("local", "aabbcc", 1))
        val currentEvent = current.emergencies.values.single()
        assertEquals(reopened.id, currentEvent.id)
        assertEquals(UTC.plusSeconds(3), currentEvent.firstObservedAt)
        assertEquals(listOf(closed), current.recentEvents)
    }

    @Test
    fun closedEmergencyMemoryIsBounded() = runTest {
        repeat(260) { index ->
            val start = index * 2L
            clock.moveTo(start)
            send(aircraft(positionTime = start).copy(squawk = "7700"))
            clock.moveTo(start + 1)
            send(aircraft(positionTime = start + 1).copy(squawk = "1200"))
        }
        assertEquals(256, current.recentEvents.size)
        assertEquals(UTC.plusSeconds(8), current.recentEvents.first().firstObservedAt)
        assertTrue(current.emergencies.isEmpty())
    }

    private val current get() = tracker.snapshots.value
    private val only get() = current.targets.values.single()

    private suspend fun send(vararg observations: Aircraft, query: AircraftQuery = this.query) {
        tracker.accept(DataSourceEvent.Snapshot(snapshot(observations.toList(), query)))
    }

    private fun snapshot(observations: List<Aircraft>, query: AircraftQuery) =
        AircraftSnapshot(SOURCE, query, observations, clock.utc)

    private fun aircraft(id: String = "test-a", icao: String? = null, positionTime: Long? = 0) = Aircraft(
        identity = AircraftIdentity(id, icao),
        position = positionTime?.let { AircraftPosition(50.0 + it / 1000.0, 37.0, updatedAt = UTC.plusSeconds(it)) },
        sourceId = SOURCE,
        receivedAt = clock.utc
    )

    private fun failure(time: Long) =
        DataSourceEvent.Failure(SOURCE, DataSourceError(DataSourceErrorType.TIMEOUT, occurredAt = UTC.plusSeconds(time)))

    private fun local(id: String) = TrackKey(SOURCE, TrackKeyKind.SOURCE_LOCAL, id)
    private fun icao(id: String) = TrackKey(SOURCE, TrackKeyKind.ICAO24, id)

    private class ManualClock : TrackingClock {
        var utc: Instant = UTC
        var elapsed: Duration = Duration.ZERO
        override fun now() = TrackingTime(utc, elapsed)
        fun moveTo(time: Long) {
            elapsed = seconds(time)
            utc = UTC.plusSeconds(time)
        }
    }

    private companion object {
        const val SOURCE = "test-source"
        val UTC: Instant = Instant.parse("2026-01-01T00:00:00Z")
        fun seconds(value: Long) = Duration.ofSeconds(value)
    }
}
