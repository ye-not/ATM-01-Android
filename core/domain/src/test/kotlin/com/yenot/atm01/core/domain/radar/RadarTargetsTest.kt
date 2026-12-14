package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.core.domain.geo.Geodesy
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackKeyKind
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackedAircraft
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.core.model.GeoPoint
import java.time.Instant
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RadarTargetsTest {
    private val geometry = RadarGeometry(GeoPoint(0.0, 0.0), 1200.0, 800.0, 100_000.0)

    @Test
    fun usesOnlyExplicitCategoriesAndKeepsAircraftOnGroundAnAirplane() = runTest {
        for (symbol in AircraftSymbol.entries.filterNot { it == AircraftSymbol.UNKNOWN }) {
            assertEquals(symbol, AircraftSymbol.fromCategory(" ${symbol.name.lowercase()} "))
        }
        assertEquals(AircraftSymbol.HELICOPTER, AircraftSymbol.classify(null," a7 "))
        assertEquals(AircraftSymbol.MEDIUM, AircraftSymbol.classify("B738",null))
        assertEquals(AircraftSymbol.HEAVY, AircraftSymbol.classify(null,"A5"))
        assertEquals(AircraftSymbol.UAV, AircraftSymbol.classify("B738","B6"))
        for (unknown in listOf(null, "SURFACE", "B738", "TEST123")) {
            assertEquals(AircraftSymbol.UNKNOWN, AircraftSymbol.fromCategory(unknown))
        }
        val result = geometry.projectTargets(snapshot(target("Airplane", motion = AircraftMotion(onGround = true))))
        assertEquals(AircraftSymbol.AIRPLANE, result.single().symbol)
    }

    @Test
    fun headingWinsOverTrackAndMissingDirectionStaysUnknown() = runTest {
        for ((motion, expected) in listOf(
            AircraftMotion(trackDegrees = 90.0, headingDegrees = 0.0) to 0.0,
            AircraftMotion(trackDegrees = 270.0) to 270.0,
            AircraftMotion() to null
        )) {
            val mark = geometry.projectTargets(snapshot(target(motion = motion))).single()
            if (expected == null) assertNull(mark.rotationDegrees)
            else assertAngle(expected, requireNotNull(mark.rotationDegrees))
        }
    }

    @Test
    fun retainsOutsideRingClipsOutsideViewportAndSkipsMissingPosition() = runTest {
        val outsideRing = requireNotNull(geometry.toGeographic(ScreenPoint(1100.0, 400.0)))
        val outsideViewport = requireNotNull(geometry.toGeographic(ScreenPoint(1201.0, 400.0)))
        val retained = target("GLIDER", point = outsideRing)
        val absent = target().copy(positionObservation = null)
        val state = snapshot(retained, target(point = outsideViewport), absent)
        val mark = geometry.projectTargets(state).single()
        assertEquals(AircraftSymbol.GLIDER, mark.symbol)
        assertEquals(1100.0, mark.point.xPixels, 1e-8)
        assertEquals(3, state.targets.size)
        assertTrue(ScreenPoint(1200.0, 800.0) in geometry.viewport)
        assertFalse(ScreenPoint(1200.001, 800.0) in geometry.viewport)
        assertTrue(geometry.projectTargets(AirspaceSnapshot.NO_SOURCE).isEmpty())
    }

    @Test
    fun northDirectionMatchesAnalyticSphericalProjectionAcrossLatitudesAndDateLine() = runTest {
        for ((center, point) in listOf(
            GeoPoint(15.0, 20.0) to GeoPoint(17.0, 23.0),
            GeoPoint(73.0, 179.0) to GeoPoint(75.0, -177.0),
            GeoPoint(-85.0, -175.0) to GeoPoint(-87.0, 177.0)
        )) {
            val view = RadarGeometry(center, 1340.0, 800.0, 640_000.0)
            val mark = view.projectTargets(snapshot(target(point = point, motion = AircraftMotion(headingDegrees = 0.0)))).single()
            val ahead = northReference(center, point.copy(latitudeDegrees = point.latitudeDegrees + 0.00001))
            val behind = northReference(center, point.copy(latitudeDegrees = point.latitudeDegrees - 0.00001))
            val expected = Math.toDegrees(atan2(ahead.first - behind.first, ahead.second - behind.second))
            val rotation = requireNotNull(mark.rotationDegrees)
            assertAngle(expected, rotation)
            assertTrue(absAngle(rotation) > 0.1)
        }
    }

    @Test
    fun geographicPoleHasNoIntrinsicBearingAndAntipodeCannotBePlotted() = runTest {
        val polar = RadarGeometry(GeoPoint(89.0, 20.0), 1200.0, 800.0, 200_000.0)
        val mark = polar.projectTargets(snapshot(target(point = GeoPoint(90.0, 20.0),
            motion = AircraftMotion(headingDegrees = 90.0)))).single()
        assertNull(mark.rotationDegrees)
        assertTrue(geometry.projectTargets(snapshot(target(point = GeoPoint(0.0, 180.0)))).isEmpty())
    }

    @Test
    fun carriesEveryLifecycleStateAndOnlyUsesExplicitEmergencyConfirmation() = runTest {
        val records = TrackState.entries.map { state ->
            val target = target(state = state)
            target.copy(latestObservation = target.latestObservation.copy(emergency = "UNCLASSIFIED"))
        }
        val airspace = snapshot(*records.toTypedArray())
        val confirmed = airspace.targets.keys.drop(1).toSet()
        val marks = geometry.projectTargets(airspace, confirmed)
        assertEquals(TrackState.entries, marks.map { it.state })
        assertEquals(listOf(false, true, true), marks.map { it.confirmedEmergency })
        assertTrue(geometry.projectTargets(airspace).none { it.confirmedEmergency })
    }

    @Test
    fun reprojectsTheSameTargetsWhenCenterAndRangeChange() = runTest {
        val state = snapshot(target(point = GeoPoint(0.25, 0.35)))
        val initial = geometry.projectTargets(state).single().point
        val moved = RadarGeometry(GeoPoint(0.15, 0.15), 1200.0, 800.0, 50_000.0).projectTargets(state).single().point
        assertNotEquals(initial, moved)
        assertEquals(1, state.targets.size)
        assertEquals(initial, geometry.projectTargets(state).single().point)
    }

    @Test
    fun reusesPositionsAndDirectionsAcrossStyleAndMetadataChanges() = runTest {
        val counter = CountingGeodesy()
        val view = view(counter)
        val record = directed()
        val original = snapshot(record, directed(GeoPoint(0.1, 0.1)))
        val first = view.prepareTargets(original)
        assertEquals(6 to 4, counter.takeCounts())
        val changed = record.copy(state = TrackState.STALE,
            latestObservation = record.latestObservation.copy(identity = AircraftIdentity("test-target", category = "GLIDER")))
        val styled = snapshot(changed, original.targets.values.last())
        val result = view.prepareTargets(styled, setOf(styled.targets.keys.first()), first)
        assertEquals(0 to 0, counter.takeCounts())
        val mark = result.marksFor(view, null).first()
        assertEquals(TrackState.STALE, mark.state)
        assertEquals(AircraftSymbol.GLIDER, mark.symbol)
        assertTrue(mark.confirmedEmergency)
    }

    @Test
    fun changesOnlyAffectedGeometryAndUsesEffectiveDirection() = runTest {
        val counter = CountingGeodesy()
        val view = view(counter)
        val fixed = directed(GeoPoint(0.2, 0.2))
        val first = view.prepareTargets(snapshot(directed(), fixed))
        counter.takeCounts()
        val moved = directed(GeoPoint(0.1, 0.1))
        val second = view.prepareTargets(snapshot(moved, fixed), previous = first)
        assertEquals(3 to 2, counter.takeCounts())
        val trackChanged = directed(GeoPoint(0.1, 0.1), track = 315.0)
        val third = view.prepareTargets(snapshot(trackChanged, fixed), previous = second)
        assertEquals(0 to 0, counter.takeCounts())
        val headingChanged = directed(GeoPoint(0.1, 0.1), heading = 90.0)
        val fourth = view.prepareTargets(snapshot(headingChanged, fixed), previous = third)
        assertEquals(2 to 2, counter.takeCounts())
        assertNotEquals(third.marksFor(view, null).first().rotationDegrees, fourth.marksFor(view, null).first().rotationDegrees)
        val noDirection = target(point = GeoPoint(0.1, 0.1))
        val fifth = view.prepareTargets(snapshot(noDirection, fixed), previous = fourth)
        assertEquals(0 to 0, counter.takeCounts())
        assertNull(fifth.marksFor(view, null).first().rotationDegrees)
    }

    @Test
    fun rangeAndSizeReuseProjectionAndOrientNewlyVisibleTargets() = runTest {
        val counter = CountingGeodesy()
        val narrow = view(counter, width = 800.0, range = 50_000.0)
        val wide = view(counter, width = 1600.0, range = 50_000.0)
        val wideZoomOut = view(counter, width = 1600.0, range = 100_000.0)
        val records = snapshot(directed(), directed(GeoPoint(0.0, 0.7)))
        val first = narrow.prepareTargets(records)
        assertEquals(4 to 2, counter.takeCounts())
        assertEquals(1, first.marksFor(narrow, null).size)
        val second = wide.prepareTargets(records, previous = first)
        assertEquals(2 to 2, counter.takeCounts())
        assertEquals(2, second.marksFor(wide, null).size)
        val third = wideZoomOut.prepareTargets(records, previous = second)
        assertEquals(0 to 0, counter.takeCounts())
        assertEquals(2, third.marksFor(wideZoomOut, null).size)
        assertEquals(second.marksFor(wide, null).map { it.rotationDegrees },
            third.marksFor(wideZoomOut, null).map { it.rotationDegrees })
        val hiddenAgain = narrow.prepareTargets(records, previous = third)
        val visibleAgain = wide.prepareTargets(records, previous = hiddenAgain)
        assertEquals(0 to 0, counter.takeCounts())
        assertEquals(second.marksFor(wide, null), visibleAgain.marksFor(wide, null))
    }

    @Test
    fun centerAndSourceInvalidateResultsAndViewportGuardsPublication() = runTest {
        val counter = CountingGeodesy()
        val view = view(counter)
        val records = snapshot(directed()).targets
        val source = AirspaceSnapshot(DataSourceStatus("test"), targets = records)
        val first = view.prepareTargets(source)
        counter.takeCounts()
        val moved = view(counter, center = GeoPoint(0.1, 0.1))
        assertTrue(first.marksFor(moved, "test").isEmpty())
        assertTrue(first.marksFor(view, "other").isEmpty())
        val second = moved.prepareTargets(source, previous = first)
        assertEquals(3 to 2, counter.takeCounts())
        assertEquals(view(SphericalGeodesy, center = GeoPoint(0.1, 0.1)).toScreen(GeoPoint(0.0, 0.0)),
            second.marksFor(moved, "test").single().point)
        val other = AirspaceSnapshot(DataSourceStatus("other"), targets = records)
        val third = moved.prepareTargets(other, previous = second)
        assertEquals(3 to 2, counter.takeCounts())
        assertEquals(1, third.cachedTargetCount)
    }

    @Test
    fun migrationRemovalAndMissingPositionKeepCacheBoundedBySnapshot() = runTest {
        val counter = CountingGeodesy()
        val view = view(counter)
        val record = directed()
        val first = view.prepareTargets(snapshot(record))
        counter.takeCounts()
        val migratedKey = TrackKey("test", TrackKeyKind.ICAO24, "abcdef")
        val lost = record.copy(state = TrackState.LOST)
        val migrated = view.prepareTargets(AirspaceSnapshot(targets = mapOf(migratedKey to lost)), previous = first)
        assertEquals(3 to 2, counter.takeCounts())
        assertEquals(setOf(migratedKey), migrated.positions.keys)
        assertEquals(TrackState.LOST, migrated.marksFor(view, null).single().state)
        val absent = AirspaceSnapshot(targets = mapOf(migratedKey to record.copy(positionObservation = null)))
        assertEquals(0, view.prepareTargets(absent, previous = migrated).cachedTargetCount)
        assertEquals(0, view.prepareTargets(AirspaceSnapshot.NO_SOURCE, previous = migrated).cachedTargetCount)
        var latest = migrated
        repeat(30) {
            val key = TrackKey("test", TrackKeyKind.SOURCE_LOCAL, it.toString())
            latest = view.prepareTargets(AirspaceSnapshot(targets = mapOf(key to record)), previous = latest)
            assertEquals(setOf(key), latest.positions.keys)
        }
    }

    @Test
    fun cancellationDuringLastTargetDoesNotPublishOrMutatePreviousResult() = runTest {
        val counter = CountingGeodesy()
        val view = view(counter)
        val first = view.prepareTargets(snapshot(directed()))
        val oldMarks = first.marksFor(view, null)
        var published: PreparedRadarTargets? = null
        val job = launch {
            val workerJob = coroutineContext[Job]!!
            counter.onInverse = { workerJob.cancel() }
            published = view.prepareTargets(snapshot(directed(GeoPoint(0.1, 0.1))), previous = first)
        }
        job.join()
        assertTrue(job.isCancelled)
        assertNull(published)
        counter.onInverse = {}
        counter.takeCounts()
        assertEquals(oldMarks, view.prepareTargets(snapshot(directed()), previous = first).marksFor(view, null))
        assertEquals(0 to 0, counter.takeCounts())
    }

    @Test
    fun cachedAnglesMatchOriginalScreenStencilOnDeterministicGeometries() = runTest {
        for (center in listOf(GeoPoint(0.0, 0.0), GeoPoint(80.0, 179.0), GeoPoint(-90.0, -179.0))) {
            val first = RadarGeometry(center, 1340.0, 800.0, 300_000.0)
            val resized = RadarGeometry(center, 1600.0, 900.0, 320_000.0)
            val records = (0..63).map { i ->
                val point = requireNotNull(first.toGeographic(ScreenPoint(180.0 + (i % 8) * 131.0, 120.0 + (i / 8) * 71.0)))
                directed(point, heading = (i * 47.0) % 360.0)
            }
            val airspace = snapshot(*records.toTypedArray())
            val initial = first.prepareTargets(airspace)
            val marks = resized.prepareTargets(airspace, previous = initial).marksFor(resized, null)
            assertEquals(records.size, marks.size)
            for ((record, mark) in records.zip(marks)) {
                val observation = requireNotNull(record.positionObservation)
                val point = requireNotNull(observation.position).coordinates
                val heading = requireNotNull(observation.motion.headingDegrees)
                assertEquals(resized.toScreen(point), mark.point)
                val ahead = requireNotNull(resized.toScreen(SphericalGeodesy.direct(point, heading, 10.0).destination))
                val behind = requireNotNull(resized.toScreen(SphericalGeodesy.direct(point, heading + 180.0, 10.0).destination))
                val oldAngle = Math.toDegrees(atan2(ahead.xPixels - behind.xPixels, behind.yPixels - ahead.yPixels))
                assertAngle(oldAngle, requireNotNull(mark.rotationDegrees))
            }
        }
    }

    private fun directed(point: GeoPoint = GeoPoint(0.0, 0.0), heading: Double = 45.0, track: Double = 180.0) =
        target(point = point, motion = AircraftMotion(headingDegrees = heading, trackDegrees = track))

    private fun view(geodesy: Geodesy, center: GeoPoint = GeoPoint(0.0, 0.0), width: Double = 1200.0,
        range: Double = 100_000.0): RadarGeometry = RadarGeometry(center, width, 800.0, range, geodesy)

    private class CountingGeodesy : Geodesy {
        var onInverse: () -> Unit = {}
        private var inverse = 0
        private var direct = 0

        override fun inverse(start: GeoPoint, end: GeoPoint) = SphericalGeodesy.inverse(start, end).also {
            inverse++
            onInverse()
        }

        override fun direct(start: GeoPoint, azimuthDegrees: Double, distanceMeters: Double) =
            SphericalGeodesy.direct(start, azimuthDegrees, distanceMeters).also { direct++ }

        fun takeCounts(): Pair<Int, Int> = (inverse to direct).also {
            inverse = 0
            direct = 0
        }
    }

    private fun snapshot(vararg records: TrackedAircraft): AirspaceSnapshot =
        AirspaceSnapshot(targets = records.mapIndexed { i, record ->
            TrackKey("test", TrackKeyKind.SOURCE_LOCAL, i.toString()) to record
        }.toMap())

    private fun target(
        category: String? = null,
        point: GeoPoint = GeoPoint(0.0, 0.0),
        motion: AircraftMotion = AircraftMotion(),
        state: TrackState = TrackState.CURRENT
    ): TrackedAircraft {
        val observation = Aircraft(
            AircraftIdentity("test-target", category = category),
            AircraftPosition(point.latitudeDegrees, point.longitudeDegrees, updatedAt = Instant.EPOCH),
            motion, sourceId = "test", receivedAt = Instant.EPOCH
        )
        return TrackedAircraft(observation, observation, Instant.EPOCH, Instant.EPOCH, state)
    }

    private fun assertAngle(expected: Double, actual: Double) =
        assertEquals(0.0, Math.IEEEremainder(actual - expected, 360.0), 0.0001)

    private fun absAngle(angle: Double) = kotlin.math.abs(Math.IEEEremainder(angle, 360.0))

    private fun northReference(center: GeoPoint, point: GeoPoint): Pair<Double, Double> {
        val centerLat = Math.toRadians(center.latitudeDegrees)
        val lat = Math.toRadians(point.latitudeDegrees)
        val lonDelta = Math.toRadians(point.longitudeDegrees - center.longitudeDegrees)
        val x = cos(lat) * sin(lonDelta)
        val y = cos(centerLat) * sin(lat) - sin(centerLat) * cos(lat) * cos(lonDelta)
        val sinDistance = hypot(x, y)
        val cosDistance = sin(centerLat) * sin(lat) + cos(centerLat) * cos(lat) * cos(lonDelta)
        val scale = atan2(sinDistance, cosDistance) / sinDistance
        return x * scale to y * scale
    }
}
