package com.yenot.atm01.core.domain.maps

import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.geo.Geodesy
import com.yenot.atm01.core.domain.geo.InverseGeodesic
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.radar.ScreenPoint
import com.yenot.atm01.core.domain.radar.projectTargets
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackKeyKind
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackedAircraft
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.core.model.GeoPoint
import java.time.Instant
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class MapProjectionTest {
    private val center = GeoPoint(55.591499, 37.261501)
    private fun radar(at: GeoPoint = center, range: Double = 18520.0) = RadarGeometry(at, 1340.0, 800.0, range)

    @Test
    fun mapAnchorAndAircraftUseTheSameProjectionAtEveryRangeAndCenter() = runTest {
        val point = GeoPoint(55.594, 37.271)
        val secondary = GeoPoint(55.589, 37.265)
        val map = listOf(MapFeature("anchor", MapGeometry.Points(listOf(point))))
        for (at in listOf(center, secondary, point)) {
            for (range in RadarRanges.optionsMeters(DistanceUnit.NM)) {
                val geometry = radar(at, range)
                val anchors = geometry.projectMap(map).single().geometry as ProjectedMapGeometry.Points
                assertEquals(geometry.projectTargets(airspace(point)).single().point, anchors.positions.single())
            }
        }
    }

    @Test
    fun clipsCrossingLinesRetainsPolygonHolesAndUsesCornersOutsideTheRangeRing() = runTest {
        val geometry = radar()
        fun point(x: Number, y: Number) = geometry.toGeographic(ScreenPoint(x.toDouble(), y.toDouble()))!!
        val corner = point(1250, 80)
        val projected = geometry.projectMap(listOf(
            MapFeature("far", MapGeometry.Points(listOf(point(-700, -100)))),
            MapFeature("corner", MapGeometry.Points(listOf(corner))),
            MapFeature("crossing", MapGeometry.Line(listOf(point(-50, 210), point(1400, 210)))),
            MapFeature("far", MapGeometry.Line(listOf(point(-200, 250), point(-30, 710)))),
            MapFeature("area", MapGeometry.Polygon(
                listOf(point(-100, -100), point(1400, -100), point(1400, 900), point(-100, 900), point(-100, -100)),
                listOf(listOf(point(100, 100), point(100, 200), point(200, 200), point(200, 100), point(100, 100)))
            )),
            MapFeature("far", MapGeometry.Polygon(
                listOf(point(-200, 50), point(-100, 50), point(-120, 110), point(-200, 50)), emptyList()
            ))
        ))
        assertEquals(listOf("corner", "crossing", "area"), projected.map { it.layer })
        assertEquals(geometry.projectTargets(airspace(corner)).single().point,
            (projected[0].geometry as ProjectedMapGeometry.Points).positions.single())
        val edge = (projected[1].geometry as ProjectedMapGeometry.Lines).segments.single()
        assertEquals(0.0, edge.start.xPixels, 1e-8)
        assertEquals(1340.0, edge.end.xPixels, 1e-8)
        assertEquals(210.0, edge.end.yPixels, 1e-8)
        assertEquals(1, (projected[2].geometry as ProjectedMapGeometry.Polygon).holes.size)
    }

    @Test
    fun aLocalLineCrossesTheDateLineButTheFarHemisphereDoesNotBridgeTheViewport() = runTest {
        val line = MapFeature("line", MapGeometry.Line(listOf(GeoPoint(82.0, 179.4), GeoPoint(82.0, -179.7))))
        val geometry = radar(GeoPoint(82.0, 179.9))
        val edge = (geometry.projectMap(listOf(line)).single().geometry as ProjectedMapGeometry.Lines).segments.single()
        assertTrue(edge.start.xPixels < geometry.viewport.center.xPixels)
        assertTrue(edge.end.xPixels > geometry.viewport.center.xPixels)
        val farSide = MapFeature("line", MapGeometry.Line(listOf(GeoPoint(0.0, 179.5), GeoPoint(0.0, -179.5))))
        assertTrue(radar(GeoPoint(0.0, 0.0)).projectMap(listOf(farSide)).isEmpty())
    }

    @Test
    fun emptyMapLeavesTargetsAvailable() = runTest {
        val geometry = radar()
        assertTrue(geometry.projectMap(emptyList()).isEmpty())
        assertEquals(geometry.viewport.center, geometry.projectTargets(airspace(center)).single().point)
    }

    @Test
    fun supersededProjectionStopsMidFeatureWithoutPublishing() = runTest {
        var inverses = 0
        var published = false
        val features = listOf(MapFeature("markers", MapGeometry.Points(List(40) { GeoPoint(55.6, 37.27) })))
        val oldProjection = launch {
            val job = coroutineContext[Job]!!
            val interruptible = object : Geodesy by SphericalGeodesy {
                override fun inverse(start: GeoPoint, end: GeoPoint): InverseGeodesic {
                    if (++inverses == 3) job.cancel(CancellationException("New CENTER and RANGE"))
                    return SphericalGeodesy.inverse(start, end)
                }
            }
            RadarGeometry(center, 1340.0, 800.0, 18520.0, interruptible).projectMap(features)
            published = true
        }
        oldProjection.join()
        assertTrue(oldProjection.isCancelled)
        assertFalse(published)
        assertEquals(3, inverses)
        assertEquals(1, radar(GeoPoint(55.58, 37.25), 37040.0).projectMap(features).size)
    }

    private fun airspace(point: GeoPoint): AirspaceSnapshot {
        val now = Instant.parse("2026-12-12T12:00:00Z")
        val source = "map-projection-test"
        val aircraft = Aircraft(
            identity = AircraftIdentity("MAP01"),
            position = AircraftPosition(point.latitudeDegrees, point.longitudeDegrees, updatedAt = now),
            sourceId = source,
            receivedAt = now
        )
        return AirspaceSnapshot(targets = mapOf(
            TrackKey(source, TrackKeyKind.SOURCE_LOCAL, "MAP01") to
                TrackedAircraft(aircraft, aircraft, now, now, TrackState.CURRENT)
        ))
    }
}
