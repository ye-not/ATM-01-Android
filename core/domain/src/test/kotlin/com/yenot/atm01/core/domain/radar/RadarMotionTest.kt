package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.AircraftSnapshot
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackKeyKind
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackedAircraft
import com.yenot.atm01.core.domain.tracking.TrackingClock
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import com.yenot.atm01.core.domain.tracking.TrackingPredictionTime
import com.yenot.atm01.core.domain.tracking.TrackingTime
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.core.model.GeoPoint
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

class RadarMotionTest {
    private val start = Instant.parse("2026-01-01T00:00:00Z")
    private val geodesy = SphericalGeodesy
    private val key = TrackKey("test", TrackKeyKind.SOURCE_LOCAL, "a")

    @Test
    fun usesTrackAndElapsedFractionInsteadOfHeading() {
        val sample = sampleRadarMotion(target(), time(2_500))!!
        assertEquals(250.0, geodesy.inverse(sample.observed, sample.displayed).distanceMeters, 1e-6)
        assertEquals(90.0, geodesy.inverse(sample.observed, sample.displayed).initialAzimuthDegrees!!, 1e-7)
        assertTrue(sample.canAdvance)
        assertEquals(GeoPoint(0.0, 0.0), sample.observed)
    }

    @Test
    fun handlesMissingStationaryFutureAndDegenerateInputs() {
        for (track in listOf(
            target(speed = 0.0), target(speed = null), target(track = null),
            target(at = null), target(at = start.plusSeconds(5)),
            target(point = GeoPoint(90.0, 0.0)), target(speed = Double.MAX_VALUE)
        )) {
            val result = sampleRadarMotion(track, time(2_000))!!
            assertEquals(result.observed, result.displayed)
            assertFalse(result.canAdvance)
        }
        assertNull(sampleRadarMotion(target().copy(positionObservation = null), time(2_000)))
        assertNull(predictRadarVector(sampleRadarMotion(target(track = null), time(2_000))!!, RadarVectorMode.MINUTE_1))
        assertNull(predictRadarVector(sampleRadarMotion(target(speed = 0.0), time(2_000))!!, RadarVectorMode.MINUTE_1))
    }

    @Test
    fun stopsAtTheSamePointAcrossLifecycleAndAcceptsANewFixImmediately() {
        val current = target()
        val frozen = sampleRadarMotion(current, time(10_000))!!
        assertEquals(1000.0, geodesy.inverse(frozen.observed, frozen.displayed).distanceMeters, 1e-6)
        assertFalse(frozen.canAdvance)
        for ((state, elapsed) in listOf(TrackState.STALE to 12_000L, TrackState.LOST to 24_000L)) {
            val rendered = sampleRadarMotion(current.copy(state = state), time(elapsed))!!
            assertEquals(frozen.displayed, rendered.displayed)
            assertFalse(rendered.canAdvance)
        }
        val freshPoint = GeoPoint(0.9, 0.9)
        val correction = sampleRadarMotion(target(freshPoint, track = 180.0, at = start.plusSeconds(20)), time(20_000))!!
        assertEquals(freshPoint, correction.displayed)
        val shifted = sampleRadarMotion(target(freshPoint, track = 180.0, at = start.plusSeconds(20)), time(21_000))!!
        assertTrue(shifted.displayed.latitudeDegrees < freshPoint.latitudeDegrees)
    }

    @Test
    fun crossesDateLineAndFollowsTheSphericalTangentAtHighLatitude() {
        val fix = GeoPoint(80.0, 179.99)
        val result = sampleRadarMotion(target(point = fix, speed = 230.0), time(9_000))!!
        assertTrue(result.displayed.longitudeDegrees < -179.9)
        assertEquals(2070.0, geodesy.inverse(fix, result.displayed).distanceMeters, 1e-6)
        val end = predictRadarVector(result, RadarVectorMode.MINUTES_5)!!
        val combined = geodesy.direct(fix, 90.0, 2070.0 + 230.0 * 300).destination
        assertEquals(0.0, geodesy.inverse(end, combined).distanceMeters, 1e-5)
    }

    @Test
    fun vectorHorizonsAndRectangleClippingRespectTrackAndVisibility() = runTest {
        val sample = sampleRadarMotion(target(), time(5_000))!!
        for (mode in RadarVectorMode.entries) {
            val end = predictRadarVector(sample, mode)
            if (mode == RadarVectorMode.OFF) assertNull(end)
            else assertEquals(100.0 * mode.seconds, geodesy.inverse(sample.displayed, end!!).distanceMeters, 1e-5)
        }
        val geometry = RadarGeometry(GeoPoint(0.0, 0.0), 1200.0, 800.0, 5000.0)
        val prep = geometry.prepareTargets(AirspaceSnapshot(targets = mapOf(key to target())),
            motionTime = time(5_000), vectorMode = RadarVectorMode.MINUTES_5)
        val mark = prep.marksFor(geometry, null).single()
        assertEquals(0.0, mark.rotationDegrees!!, 1e-6)
        assertEquals(1200.0, mark.vectorEnd!!.xPixels, 1e-6)
        assertEquals(mark.point.yPixels, mark.vectorEnd.yPixels, 1e-6)
        assertTrue(mark.vectorEnd.xPixels > geometry.viewport.center.xPixels + geometry.viewport.outerRadiusPixels)
        val resized = RadarGeometry(GeoPoint(0.0, 0.0), 2000.0, 1000.0, 10_000.0)
        assertTrue(prep.marksFor(resized, null).isEmpty())
        assertNull(geometry.prepareTargets(AirspaceSnapshot(targets = mapOf(key to target().copy(state = TrackState.STALE))),
            motionTime = time(11_000), vectorMode = RadarVectorMode.MINUTE_1).marksFor(geometry, null).single().vectorEnd)
        val viewport = geometry.viewport
        for (end in listOf(ScreenPoint(-1.0, 400.0), ScreenPoint(1201.0, 400.0),
            ScreenPoint(600.0, -1.0), ScreenPoint(600.0, 801.0))) {
            val clipped = viewport.clipVectorEnd(viewport.center, end)!!
            assertTrue(clipped in viewport)
            assertTrue(clipped.xPixels in listOf(0.0, 1200.0) || clipped.yPixels in listOf(0.0, 800.0))
        }
    }

    @Test
    fun trackerTimeAndActualFixSurvivePredictionDuplicatesAndLateObservations() = runTest {
        var elapsed = Duration.ZERO
        var utc = start
        val tracker = AircraftTracker("test", TrackingPolicy(Duration.ofSeconds(10), Duration.ofSeconds(20),
            Duration.ofSeconds(40), 10), TrackingClock { TrackingTime(utc, elapsed) })
        val query = AircraftQuery(0.0, 0.0, 10_000.0)
        suspend fun ingest(track: TrackedAircraft, receivedAt: Instant) {
            tracker.accept(DataSourceEvent.Snapshot(AircraftSnapshot("test", query, listOf(track.latestObservation), receivedAt)))
        }
        ingest(target(), start)
        elapsed = Duration.ofSeconds(8)
        utc = start.plusSeconds(9000)
        val retained = tracker.snapshots.value.targets.getValue(key)
        val predicted = sampleRadarMotion(retained, tracker.motionTime())!!
        assertEquals(start.plusSeconds(8), tracker.motionTime().now)
        assertNotEquals(predicted.observed, predicted.displayed)
        ingest(target(), start.plusSeconds(8))
        ingest(target(point = GeoPoint(0.5, 0.5), at = start.minusSeconds(1)), start.plusSeconds(8))
        assertEquals(retained.positionObservation, tracker.snapshots.value.targets.getValue(key).positionObservation)
        elapsed = Duration.ofSeconds(25)
        tracker.advanceTime()
        assertEquals(TrackState.LOST, tracker.snapshots.value.targets.getValue(key).state)
        elapsed = Duration.ofSeconds(41)
        tracker.advanceTime()
        assertTrue(tracker.snapshots.value.targets.isEmpty())
    }

    @Test
    fun measuresChordDeviationAcrossRadarGeometries() {
        var worst = 0.0
        for (center in listOf(GeoPoint(0.0, 0.0), GeoPoint(55.0, 179.0), GeoPoint(87.0, -179.0))) {
            for (range in listOf(5_000.0, 74_080.0, 592_640.0)) {
                val radar = RadarGeometry(center, 1340.0, 800.0, range)
                for (p in listOf(ScreenPoint(120.0, 140.0), ScreenPoint(670.0, 400.0), ScreenPoint(1190.0, 630.0))) {
                    val origin = radar.toGeographic(p)!!
                    for (course in listOf(0.0, 55.0, 90.0, 157.0)) {
                        val mid = radar.toScreen(geodesy.direct(origin, course, 45_000.0).destination)!!
                        val end = radar.toScreen(geodesy.direct(origin, course, 90_000.0).destination)!!
                        val dx = end.xPixels - p.xPixels
                        val dy = end.yPixels - p.yPixels
                        val error = kotlin.math.abs(dx * (mid.yPixels - p.yPixels) - dy * (mid.xPixels - p.xPixels)) /
                            hypot(dx, dy)
                        assertTrue(error.isFinite())
                        worst = maxOf(worst, error)
                    }
                }
            }
        }
        println("AEQD chord 90 km, maximum sampled midpoint error: $worst px")
    }

    private fun time(ms: Long) = TrackingPredictionTime(start.plusMillis(ms), Duration.ofSeconds(10))

    private fun target(point: GeoPoint = GeoPoint(0.0, 0.0), speed: Double? = 100.0, track: Double? = 90.0,
        at: Instant? = start): TrackedAircraft {
        val a = Aircraft(AircraftIdentity("a"), AircraftPosition(point.latitudeDegrees, point.longitudeDegrees, updatedAt = at),
            AircraftMotion(speed, trackDegrees = track, headingDegrees = 0.0), sourceId = "test", receivedAt = at ?: start)
        return TrackedAircraft(a, a, at, start, TrackState.CURRENT)
    }
}
