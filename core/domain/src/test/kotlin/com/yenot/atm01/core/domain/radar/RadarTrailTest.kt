package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.AircraftSnapshot
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.geo.Geodesy
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.HistoricalFix
import com.yenot.atm01.core.domain.tracking.TrackHistorySnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackKeyKind
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackingClock
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import com.yenot.atm01.core.domain.tracking.TrackingTime
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.core.model.GeoPoint
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RadarTrailTest {
    @Test
    fun recordsAcceptedFixesIncludingStationaryObservationsAcrossUncollectedBatches() = runTest {
        val session = Session()
        session.send(0, session.fix(0), session.fix(0))
        val first = session.tracker.snapshots.value.history
        session.send(4, session.fix(2), session.fix(4), session.fix(3), session.fix(null))
        session.send(5, session.fix(4))
        val second = session.tracker.snapshots.value.history
        assertEquals(listOf(0L), first.tracks.getValue(key).seconds())
        assertEquals(listOf(0L, 2L, 4L), second.tracks.getValue(key).seconds())
        assertEquals(1, second.tracks.getValue(key).map { it.coordinates }.distinct().size)

        session.clock = 6
        val published = session.tracker.snapshots.value
        val geometry = RadarGeometry(GeoPoint(0.0, 0.0), 800.0, 500.0, 10_000.0)
        geometry.prepareTargets(published, motionTime = session.tracker.motionTime(), vectorMode = RadarVectorMode.MINUTES_5)
        assertSame(second, session.tracker.snapshots.value.history)
        assertSame(published, session.tracker.snapshots.value)
    }

    @Test
    fun stopsAtTimeAndCountBoundariesAndKeepsLifecycleUntilRemoval() = runTest {
        val session = Session(cap = 8, fresh = 30, lost = 60, retain = 90)
        for (i in 0L..20) session.send(i, session.fix(i, longitude = if (i < 9) 0.0 else 0.5))
        val fixes = session.tracker.snapshots.value.history.tracks.getValue(key)
        assertTrue(fixes.size <= 8)
        assertEquals(listOf(0L, 20L), listOf(fixes.first(), fixes.last()).seconds())
        assertTrue(fixes.all { it.coordinates.longitudeDegrees in listOf(0.0, 0.5) })
        session.advance(55)
        assertEquals(TrackState.STALE, session.tracker.snapshots.value.targets.getValue(key).state)
        session.advance(81)
        assertEquals(TrackState.LOST, session.tracker.snapshots.value.targets.getValue(key).state)
        assertEquals(fixes, session.tracker.snapshots.value.history.tracks.getValue(key))
        session.advance(111)
        assertTrue(session.tracker.snapshots.value.history.tracks.isEmpty())

        val long = Session(retain = 1200)
        long.send(0, long.fix(0))
        long.send(500, long.fix(500))
        long.advance(900)
        assertEquals(listOf(0L, 500L), long.tracker.snapshots.value.history.tracks.getValue(key).seconds())
        long.advance(901)
        assertEquals(listOf(500L), long.tracker.snapshots.value.history.tracks.getValue(key).seconds())
    }

    @Test
    fun migratesAnUnambiguousAircraftAndIsolatesOtherTracksAndSources() = runTest {
        val session = Session()
        session.send(0, session.fix(0), session.fix(0, id = "b", longitude = 1.0))
        val stable = session.tracker.snapshots.value.history.tracks.getValue(key.copy(value = "b"))
        session.send(4, session.fix(4, icao = "abcdef"))
        val result = session.tracker.snapshots.value.history.tracks
        val canonical = key.copy(kind = TrackKeyKind.ICAO24, value = "abcdef")
        assertFalse(key in result)
        assertEquals(listOf(0L, 4L), result.getValue(canonical).seconds())
        assertSame(stable, result.getValue(key.copy(value = "b")))
        val other = Session(source = "other")
        other.send(4, other.fix(4, icao = "abcdef", longitude = 2.0))
        assertEquals(1, other.tracker.snapshots.value.history.tracks.size)
        assertEquals(2.0, other.tracker.snapshots.value.history.tracks.getValue(canonical.copy(sourceId = "other"))
            .single().coordinates.longitudeDegrees, 0.0)
    }

    @Test
    fun reusesGeographicProjectionAtDifferentScalesAndClipsATallOrWideRectangle() = runTest {
        val counter = CountingGeodesy()
        val center = GeoPoint(83.0, 179.0)
        val geometry = RadarGeometry(center, 1340.0, 800.0, 100_000.0, counter)
        val edge = geometry.toGeographic(ScreenPoint(1260.0, 400.0))!!
        val outside = geometry.toGeographic(ScreenPoint(1350.0, 400.0))!!
        assertTrue(edge.longitudeDegrees < 0)
        val history = TrackHistorySnapshot(epoch.plusSeconds(5), mapOf(key to listOf(
            HistoricalFix(edge, epoch), HistoricalFix(outside, epoch.plusSeconds(5)))))
        val first = geometry.prepareTrails(history)
        assertEquals(2, counter.calls)
        val mark = first.marksFor(geometry, history).single()
        assertTrue(mark.point.xPixels > geometry.viewport.center.xPixels + geometry.viewport.outerRadiusPixels)
        val enlarged = RadarGeometry(center, 1800.0, 800.0, 100_000.0, counter)
        val second = enlarged.prepareTrails(history, first)
        assertEquals(2, counter.calls)
        assertEquals(2, second.marksFor(enlarged, history).size)
        assertTrue(first.marksFor(enlarged, history).isEmpty())
        val changed = TrackHistorySnapshot(epoch.plusSeconds(6), mapOf(key to history.tracks.getValue(key) +
            HistoricalFix(center, epoch.plusSeconds(6))))
        val third = enlarged.prepareTrails(changed, second)
        assertEquals(3, counter.calls)
        assertTrue(third.marksFor(enlarged, history).isEmpty())
        val moved = RadarGeometry(GeoPoint(83.1, 179.0), 1800.0, 800.0, 100_000.0, counter)
        moved.prepareTrails(changed, third)
        assertEquals(6, counter.calls)
    }

    @Test
    fun modesFadeAndCancelledPreparationDoesNotReturnAnIncompatibleFrame() = runTest {
        assertEquals(0f, RadarTrailMode.OFF.opacity(0.0))
        for (mode in RadarTrailMode.entries.drop(1)) {
            assertTrue(mode.opacity(0.0) > mode.opacity(mode.seconds.toDouble()))
            assertEquals(0f, mode.opacity(mode.seconds + 0.1))
            assertEquals(0f, mode.opacity(-0.1))
        }
        val geometry = RadarGeometry(GeoPoint(0.0, 0.0), 800.0, 500.0, 100_000.0)
        val history = TrackHistorySnapshot(epoch, mapOf(key to listOf(HistoricalFix(GeoPoint(0.0, 0.0), epoch))))
        var published: PreparedRadarTrails? = null
        val task = launch(start = CoroutineStart.UNDISPATCHED) {
            coroutineContext.cancel()
            published = geometry.prepareTrails(history)
        }
        task.join()
        assertNull(published)
    }

    @Test
    fun spatialFilterKeepsPreciselyProjectedVisiblePointsAcrossPolesAndDateLine() = runTest {
        val random = kotlin.random.Random(91)
        for (center in listOf(GeoPoint(90.0, 170.0), GeoPoint(-90.0, -170.0), GeoPoint(83.0, 179.0),
            GeoPoint(0.0, -179.9), GeoPoint(45.0, 55.0))) {
            val geometry = RadarGeometry(center, 1340.0, 800.0, 150_000.0)
            val around = List(750) {
                val point = ScreenPoint(random.nextDouble(-200.0, 1540.0), random.nextDouble(-200.0, 1000.0))
                geometry.toGeographic(point)!!
            } + listOf(ScreenPoint(-1.5, -1.5), ScreenPoint(1341.5, 801.5), ScreenPoint(1340.0, 0.0))
                .map { geometry.toGeographic(it)!! }
            val far = List(250) { GeoPoint(random.nextDouble(-90.0, 90.0), random.nextDouble(-180.0, 180.0)) }
            val history = TrackHistorySnapshot(epoch, mapOf(key to (around + far).map { HistoricalFix(it, epoch) }))
            val exact = geometry.prepareTrails(history, paddingPixels = 1.6, spatialFilter = false)
            val filtered = geometry.prepareTrails(history, paddingPixels = 1.6)
            assertEquals(exact.marksFor(geometry, history).toSet(), filtered.marksFor(geometry, history).toSet())
            assertTrue(filtered.stats.outside > 200)
        }
    }

    @Test
    fun detailKeepsActualLatestPointInCellAndDistinctPathFeatures() = runTest {
        val geometry = RadarGeometry(GeoPoint(0.0, 0.0), 800.0, 500.0, 10_000.0)
        val points = listOf(ScreenPoint(100.2, 100.2), ScreenPoint(100.4, 100.4),
            ScreenPoint(120.0, 100.0), ScreenPoint(120.0, 170.0), ScreenPoint(400.0, 300.0))
        val fixes = points.mapIndexed { index, point ->
            HistoricalFix(geometry.toGeographic(point)!!, epoch.plusSeconds(index.toLong()))
        }
        val history = TrackHistorySnapshot(epoch.plusSeconds(5), mapOf(key to fixes))
        val output = geometry.prepareTrails(history, cellPixels = 2.0)
        val marks = output.marksFor(geometry, history)
        assertEquals(fixes.drop(1).map { it.observedAt }.toSet(), marks.map { it.observedAt }.toSet())
        assertEquals(fixes, history.tracks.getValue(key))
        assertSame(output, geometry.prepareTrails(history, output, cellPixels = 2.0))
        val other = TrackHistorySnapshot(epoch, emptyMap())
        assertTrue(output.marksFor(geometry, other).isEmpty())
        assertEquals(0, geometry.prepareTrails(other, output).stats.cached)
    }

    private class CountingGeodesy : Geodesy by SphericalGeodesy {
        var calls = 0
        override fun inverse(start: GeoPoint, end: GeoPoint) = SphericalGeodesy.inverse(start, end).also { calls++ }
    }

    private class Session(cap: Int = 256, fresh: Long = 10, lost: Long = 20, retain: Long = 40,
        private val source: String = "test") {
        var clock = 0L
        val tracker = AircraftTracker(source, TrackingPolicy(Duration.ofSeconds(fresh), Duration.ofSeconds(lost),
            Duration.ofSeconds(retain), 1000, maxTrailPointsPerTrack = cap),
            TrackingClock { TrackingTime(epoch.plusSeconds(clock), Duration.ofSeconds(clock)) })

        suspend fun send(time: Long, vararg observations: Aircraft) {
            clock = time
            tracker.accept(DataSourceEvent.Snapshot(AircraftSnapshot(source, AircraftQuery(0.0, 0.0, 100_000.0),
                observations.toList(), epoch.plusSeconds(time))))
        }

        suspend fun advance(time: Long) {
            clock = time
            tracker.advanceTime()
        }

        fun fix(time: Long?, id: String = "a", icao: String? = null, longitude: Double = 0.0) =
            Aircraft(AircraftIdentity(id, icao), AircraftPosition(0.0, longitude, updatedAt = time?.let(epoch::plusSeconds)),
                AircraftMotion(100.0, 90.0), sourceId = source, receivedAt = epoch.plusSeconds(time ?: clock))
    }

    private fun List<HistoricalFix>.seconds() = map { Duration.between(epoch, it.observedAt).seconds }

    private companion object {
        val epoch: Instant = Instant.parse("2026-01-01T00:00:00Z")
        val key = TrackKey("test", TrackKeyKind.SOURCE_LOCAL, "a")
    }
}
