package com.yenot.atm01.core.domain.simulator

import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.events.EmergencyCategory
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyntheticAircraftSourceTest {
    private val query = AircraftQuery(55.98, 37.41, 60_000.0)
    private val config = SimulatorConfig(seed = 42)
    private val policy = TrackingPolicy(seconds(3), seconds(8), seconds(30), 100)

    @Test
    fun seedReproducesFramesAndDenseTargetsMoveWithStableLocalIds() {
        val dense = config.copy(scenario = SimulatorScenario.DENSE_TRAFFIC, denseTargetCount = 100)
        val first = traffic(dense)
        val second = traffic(dense)
        val initial = first.snapshotAt(0)
        val next = first.snapshotAt(1)
        assertEquals(initial, second.snapshotAt(0))
        assertEquals(next, second.snapshotAt(1))
        assertNotEquals(initial, traffic(dense.copy(seed = 43)).snapshotAt(0))
        assertEquals(100, initial.aircraft.map { it.identity.id }.toSet().size)
        initial.aircraft.zip(next.aircraft).forEach { (before, after) ->
            assertEquals(before.identity, after.identity)
            assertNull(after.identity.icao24)
            assertNotEquals(before.position!!.coordinates, after.position!!.coordinates)
            assertEquals(after.receivedAt, after.position!!.updatedAt)
        }
    }

    @Test
    fun normalAndDemoShowFlightPhasesAndAppearance() {
        val scene = traffic(config)
        assertEquals(scene.snapshotAt(30), traffic(config.copy(scenario = SimulatorScenario.DEMO)).snapshotAt(30))
        fun target(second: Long, index: Int) = scene.snapshotAt(second).aircraft[index]
        val before = target(0, 0)
        val moving = target(1, 0)
        val traveled = SphericalGeodesy.inverse(before.position!!.coordinates, moving.position!!.coordinates)
        assertEquals(before.motion.groundSpeedMetersPerSecond!!, traveled.distanceMeters, 0.001)
        assertNotEquals(target(49, 0).motion.trackDegrees, target(51, 0).motion.trackDegrees)
        assertNotEquals(target(49, 0).motion.groundSpeedMetersPerSecond, target(51, 0).motion.groundSpeedMetersPerSecond)
        assertTrue(target(0, 4).motion.onGround!!)
        assertFalse(target(25, 4).motion.onGround!!)
        assertTrue(target(25, 4).motion.verticalRateMetersPerSecond!! > 0)
        assertTrue(target(70, 4).motion.verticalRateMetersPerSecond!! < 0)
        assertTrue(target(70, 4).position!!.barometricAltitudeMeters!! > target(90, 4).position!!.barometricAltitudeMeters!!)
        assertTrue(target(105, 4).motion.onGround!!)
        assertEquals(0.0, target(105, 4).position!!.barometricAltitudeMeters!!, 0.0)
        assertTrue(target(0, 3).motion.onGround!!)
        assertNotEquals(target(0, 3).position!!.coordinates, target(1, 3).position!!.coordinates)
        assertEquals(5, scene.snapshotAt(0).aircraftCount)
        assertEquals(6, scene.snapshotAt(30).aircraftCount)
        assertEquals(5, scene.snapshotAt(90).aircraftCount)
    }

    @Test
    fun pauseFreezesTrackerAndSpeedControlsTimeAndPublication() = runTest {
        val settings = config.copy(publicationIntervalMillis = 500)
        val source = source(settings)
        val tracker = tracker(source)
        val job = launch { tracker.collect(source, query, ticks()) }
        step(500)
        source.pause()
        val frozen = tracker.snapshots.value
        val prediction = tracker.motionTime()
        assertEquals(settings.epoch.plusMillis(500), frozen.status!!.lastSuccessAt)
        step(20_000)
        assertEquals(frozen, tracker.snapshots.value)
        assertEquals(prediction, tracker.motionTime())

        source.setSpeed(2.0)
        source.resume()
        step(250)
        assertEquals(settings.epoch.plusMillis(1_000), tracker.motionTime().now)
        val updated = tracker.snapshots.value
        assertEquals(settings.epoch.plusMillis(1_000), updated.status!!.lastSuccessAt)
        assertNotEquals(frozen.targets.values.first().positionObservation!!.position!!.coordinates,
            updated.targets.values.first().positionObservation!!.position!!.coordinates)
        job.cancelAndJoin()
    }

    @Test
    fun emergencyCodesOpenChangeAndCloseEventsInSimulationTime() = runTest {
        val source = source(config.copy(scenario = SimulatorScenario.EMERGENCY))
        val tracker = tracker(source)
        val job = launch { tracker.collect(source, query) }
        runCurrent()
        assertTrue(tracker.snapshots.value.emergencies.isEmpty())
        for (code in listOf("7500", "7600", "7700")) {
            step(5_000)
            val emergency = tracker.snapshots.value.emergencies.values.single()
            assertEquals(code, emergency.category.squawk)
        }
        step(5_000)
        val snapshot = tracker.snapshots.value
        assertTrue(snapshot.emergencies.isEmpty())
        assertEquals(EmergencyCategory.entries.toSet(), snapshot.recentEvents.map { it.category }.toSet())
        job.cancelAndJoin()
    }

    @Test
    fun signalLossDelaysSkipsFailsAndRecoversThroughTheTracker() = runTest {
        val source = source(config.copy(scenario = SimulatorScenario.SIGNAL_LOSS))
        val tracker = tracker(source)
        val job = launch { tracker.collect(source, query, ticks()) }
        step(8_000)
        assertEquals(config.epoch.plusSeconds(8), tracker.snapshots.value.status!!.lastSuccessAt)
        assertEquals(config.epoch.plusSeconds(6), tracker.snapshots.value.targets.values.first().lastObservedAt)
        step(10_000)
        assertEquals(config.epoch.plusSeconds(9), tracker.snapshots.value.status!!.lastSuccessAt)
        assertTrue(tracker.snapshots.value.targets.values.all { it.state == TrackState.LOST })
        step(2_000)
        assertEquals(DataSourceState.DEGRADED, tracker.snapshots.value.status!!.state)
        assertEquals(DataSourceState.DEGRADED, source.status.value.state)
        step(20_000)
        assertEquals(DataSourceState.ACTIVE, tracker.snapshots.value.status!!.state)
        assertEquals(DataSourceState.ACTIVE, source.status.value.state)
        assertTrue(tracker.snapshots.value.targets.values.all { it.state == TrackState.CURRENT })
        job.cancelAndJoin()
    }

    @Test
    fun stopWhilePausedCancellationAndResetReleaseTheCollector() = runTest {
        val source = source(config)
        val events = mutableListOf<DataSourceEvent>()
        val job = launch { source.observeAircraft(query).collect { events.add(it) } }
        step(1_000)
        assertThrows(IllegalStateException::class.java) { source.reset() }
        source.pause()
        source.stop()
        job.join()
        assertEquals(2, events.size)
        assertEquals(DataSourceState.IDLE, source.status.value.state)
        step(3_000)
        assertEquals(config.epoch.plusSeconds(1), source.clock.now().utc)
        source.reset()
        val nextTracker = tracker(source)
        assertTrue(nextTracker.snapshots.value.targets.isEmpty())
        assertEquals(config.epoch, nextTracker.motionTime().now)
        assertEquals(events.first(), source.observeAircraft(query).first())

        val restarted = launch { nextTracker.collect(source, query) }
        step(1_000)
        restarted.cancelAndJoin()
        val stopped = source.clock.now()
        step(5_000)
        assertEquals(stopped, source.clock.now())
        assertEquals(DataSourceState.IDLE, source.status.value.state)
    }

    @Test
    fun switchingSourcesKeepsCollidingLocalIdsAndStateSeparate() = runTest {
        val source = source(config)
        val previous = tracker(source)
        val job = launch { previous.collect(source, query) }
        step(1_000)
        job.cancelAndJoin()
        val old = previous.snapshots.value
        val simulatedEvent = traffic(config).frame(0)!!
        val batch = (simulatedEvent as DataSourceEvent.Snapshot).data
        val nextId = "fixture-next-source"
        val next = AircraftTracker(nextId, policy, source.clock, StandardTestDispatcher(testScheduler))
        next.accept(simulatedEvent)
        assertTrue(next.snapshots.value.targets.isEmpty())
        next.accept(DataSourceEvent.Snapshot(batch.copy(sourceId = nextId, aircraft = listOf(
            batch.aircraft.first().copy(sourceId = nextId)
        ))))
        assertEquals(batch.aircraft.first().identity.id, next.snapshots.value.targets.values.single().latestObservation.identity.id)
        assertTrue(next.snapshots.value.targets.keys.intersect(old.targets.keys).isEmpty())
        assertEquals(old, previous.snapshots.value)
    }

    private fun traffic(settings: SimulatorConfig) = SyntheticTraffic(settings, query, "atm-simulator")

    private fun SyntheticTraffic.snapshotAt(seconds: Long) =
        (frame(seconds * 1_000) as DataSourceEvent.Snapshot).data

    private fun TestScope.source(settings: SimulatorConfig) =
        SyntheticAircraftSource(settings) { testScheduler.currentTime * 1_000_000 }

    private fun TestScope.tracker(source: SyntheticAircraftSource) =
        AircraftTracker(source.info.id, policy, source.clock, StandardTestDispatcher(testScheduler))

    private fun TestScope.step(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private fun ticks() = flow {
        while (true) {
            delay(250)
            emit(Unit)
        }
    }

    private fun seconds(value: Long) = Duration.ofSeconds(value)
}
