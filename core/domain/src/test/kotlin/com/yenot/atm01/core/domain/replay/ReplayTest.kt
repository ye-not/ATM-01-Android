package com.yenot.atm01.core.domain.replay

import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.events.AviationEventState
import com.yenot.atm01.core.domain.events.EmergencyCategory
import com.yenot.atm01.core.domain.simulator.SyntheticAircraftSource
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReplayTest {
    private val header = "ATM01-REPLAY\t1\t2026-01-01T12:00:00Z\t11000\t55.0\t37.0\t90000"
    private val policy = TrackingPolicy(Duration.ofSeconds(3), Duration.ofSeconds(7), Duration.ofSeconds(15), 100)

    @Test
    fun sourceKeepsReceiptIntervalsAndDeliversEmptySnapshotsAndFailures() = runTest {
        val recording = recording()
        val source = source(recording)
        val delivered = mutableListOf<Pair<Long, DataSourceEvent>>()
        val job = launch {
            source.observeAircraft(recording.query).collect { delivered.add(testScheduler.currentTime to it) }
        }
        step(3_999)
        assertEquals(listOf(0L, 2_000L), delivered.map { it.first })
        step(1)
        assertTrue((delivered.last().second as DataSourceEvent.Snapshot).data.isEmpty)
        step(1_000)
        assertTrue(delivered.last().second is DataSourceEvent.Failure)
        assertEquals(DataSourceState.DEGRADED, source.status.value.state)
        step(1_000)
        val restored = (delivered.last().second as DataSourceEvent.Snapshot).data
        assertEquals(recording.epoch.plusSeconds(6), restored.receivedAt)
        assertEquals(recording.epoch.plusSeconds(5), restored.aircraft.first().position!!.updatedAt)
        assertNull(restored.aircraft.first().motion.headingDegrees)
        assertNull(restored.aircraft.last().position)
        step(5_000)
        job.join()
        assertEquals(listOf(0L, 2_000L, 4_000L, 5_000L, 6_000L, 9_000L), delivered.map { it.first })
        assertEquals(11_000L, source.positionMillis)
        assertTrue(source.completed)
    }

    @Test
    fun pauseFreezesTimeAndAccelerationResumesFromSamePosition() = runTest {
        val session = session(recording())
        session.start()
        step(1_000)
        session.pause()
        val snapshot = session.snapshots.value
        step(15_000)
        assertSame(snapshot, session.snapshots.value)
        assertEquals(1_000L, session.positionMillis)
        assertEquals(ReplayState.PAUSED, session.state.value)
        session.setSpeed(2.0)
        session.start()
        step(499)
        assertTrue(session.snapshots.value.emergencies.isEmpty())
        step(1)
        assertEquals(2_000L, session.positionMillis)
        assertEquals(EmergencyCategory.EMERGENCY, session.snapshots.value.emergencies.values.single().category)
        session.stop()
    }

    @Test
    fun seeksRebuildOnlyThePrefixAndCanResumeWithoutDuplicatingBoundaryEvents() = runTest {
        val recording = recording()
        val session = session(recording)
        session.start()
        step(9_000)
        assertEquals(2, session.snapshots.value.trackedCount)
        assertEquals(AviationEventState.CLEARED, session.snapshots.value.recentEvents.single().state)
        session.pause()

        session.seekTo(500)
        val early = session.snapshots.value
        assertEquals(ReplayState.PAUSED, session.state.value)
        assertEquals(1, early.trackedCount)
        assertTrue(early.emergencies.isEmpty())
        assertTrue(early.recentEvents.isEmpty())
        assertEquals(listOf(recording.epoch), early.history.tracks.values.single().map { it.observedAt })
        assertEquals(recording.epoch.plusMillis(500), session.motionTime().now)

        session.seekTo(6_000)
        val forward = session.snapshots.value
        assertEquals(2, forward.trackedCount)
        assertEquals(EmergencyCategory.EMERGENCY, forward.emergencies.values.single().category)
        assertTrue(forward.recentEvents.isEmpty())
        assertEquals(3, forward.history.tracks.values.single().size)
        session.start()
        step(3_000)
        val closed = session.snapshots.value.recentEvents.single()
        assertEquals(AviationEventState.CLEARED, closed.state)
        assertEquals(recording.epoch.plusSeconds(2), closed.firstObservedAt)
        session.seekTo(2_000)
        assertEquals(ReplayState.PLAYING, session.state.value)
        step(1_000)
        assertEquals(3_000L, session.positionMillis)
        assertTrue(session.snapshots.value.recentEvents.isEmpty())
        session.stop()
    }

    @Test
    fun endFreezesAtDeclaredDurationAndRestartUsesACleanTracker() = runTest {
        val recording = recording()
        val session = session(recording)
        session.start()
        step(11_000)
        assertEquals(ReplayState.COMPLETED, session.state.value)
        assertEquals(11_000L, session.positionMillis)
        val finalSnapshot = session.snapshots.value
        step(30_000)
        assertSame(finalSnapshot, session.snapshots.value)
        assertEquals(recording.epoch.plusSeconds(11), session.motionTime().now)
        session.start()
        runCurrent()
        assertEquals(ReplayState.PLAYING, session.state.value)
        assertEquals(0L, session.positionMillis)
        assertTrue(session.snapshots.value.recentEvents.isEmpty())
        step(2_000)
        session.restart()
        runCurrent()
        assertEquals(0L, session.positionMillis)
        assertEquals(1, session.snapshots.value.trackedCount)
        assertTrue(session.snapshots.value.emergencies.isEmpty())
        session.stop()
    }

    @Test
    fun invalidRecordingsAreRejectedBeforePlayback() {
        val invalid = listOf(
            header.replace("\t1\t", "\t99\t") + "\nS\t0",
            header + "\nA\tx",
            header + "\nS\t12000",
            header + "\nS\t2000\nF\t1999\tTIMEOUT",
            header + "\nF\t0\tNO_SUCH_ERROR",
            header + "\nS\t0\n" + aircraft("A", 2, "7700"),
            header + "\nS\t0\n" + aircraft("A", 0, "9999"),
            header + "\nS\t0\nA\tx\t\t\t\t\t\t\t55",
            header
        )
        invalid.forEach { text ->
            val failure = assertThrows(InvalidReplayRecordingException::class.java) {
                ReplayRecording.read(text.reader())
            }
            assertTrue(failure.message!!.startsWith("Line "))
        }
    }

    @Test
    fun cancellationFreezesSourceAndReplayBatchesDoNotEnterTheSimulatorTracker() = runTest {
        val recording = recording()
        val source = source(recording)
        val other = SyntheticAircraftSource()
        val tracker = AircraftTracker(other.info.id, policy, source.clock, StandardTestDispatcher(testScheduler))
        val job = launch {
            source.observeAircraft(recording.query).collect { tracker.accept(it) }
        }
        step(1_000)
        source.pause()
        job.cancelAndJoin()
        step(30_000)
        assertEquals(1_000L, source.positionMillis)
        assertEquals(DataSourceState.IDLE, source.status.value.state)
        assertTrue(tracker.snapshots.value.targets.isEmpty())
        assertEquals(DataSourceType.REPLAY, source.info.type)
        assertNotEquals(other.info.id, source.info.id)
        source.resume()
        val next = mutableListOf<DataSourceEvent>()
        val resumed = launch { source.observeAircraft(recording.query).collect { next.add(it) } }
        step(1_000)
        assertEquals(recording.epoch.plusSeconds(2),
            (next.single() as DataSourceEvent.Snapshot).data.receivedAt)
        source.stop()
        resumed.join()
        assertFalse(source.completed)
    }

    private fun recording() = ReplayRecording.read(listOf(
        header, "S\t0", aircraft("A", 0, "1200"), "S\t2000", aircraft("A", 2, "7700"),
        "S\t4000", "F\t5000\tTIMEOUT\tSynthetic test error", "S\t6000",
        aircraft("A", 5, "7700"), "A\tB", "S\t9000", aircraft("A", 9, "1200"), "A\tB"
    ).joinToString("\n").reader())

    private fun aircraft(id: String, second: Int, code: String) = listOf(
        "A", id, "", "", "A320", "", "AIRPLANE", "TEST$id", "55.0",
        (37 + second * 0.01).toString(), "1000", "", "2026-01-01T12:00:0${second}Z", "", "", "", "",
        "", "", "", "", "", code
    ).joinToString("\t")

    private fun TestScope.source(recording: ReplayRecording) =
        ReplayAircraftSource(recording) { testScheduler.currentTime * 1_000_000 }

    private fun TestScope.session(recording: ReplayRecording) =
        ReplaySession(recording, policy, backgroundScope, StandardTestDispatcher(testScheduler)) {
            testScheduler.currentTime * 1_000_000
        }

    private fun TestScope.step(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }
}
