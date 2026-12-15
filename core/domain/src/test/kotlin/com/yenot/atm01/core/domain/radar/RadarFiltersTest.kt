package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.tracking.HistoricalFix
import com.yenot.atm01.core.domain.tracking.TrackHistorySnapshot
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
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RadarFiltersTest {
    private val now = Instant.EPOCH
    private val center = GeoPoint(0.0, 0.0)

    @Test fun categoriesAreIndependentAndEmergenciesBypassAllRestrictions() {
        val targets = mapOf(key("ground") to track(null, true), key("air") to track(null, false),
            key("unknown") to track(null), key("alarm") to track(100.0, false))
        fun hidden(filters: RadarFilters) = filters.hiddenTracks(targets, null, setOf(key("alarm")))
        assertEquals(setOf(key("ground")), hidden(RadarFilters(showGround = false)))
        assertEquals(setOf(key("air"), key("unknown")), hidden(RadarFilters(showAirborne = false)))
        assertEquals(targets.keys - key("alarm"), hidden(RadarFilters(false, 500.0, null, false)))
        assertTrue(hidden(RadarFilters()).isEmpty())
    }

    @Test
    fun limitsAreIndependentInclusiveAndKeepUnknownAltitude() {
        val targets = mapOf(
            key("below") to track(-11.0),
            key("min") to track(-10.0, geometric = -20.0),
            key("max") to track(null, geometric = 100.0),
            key("above") to track(101.0),
            key("unknown") to track(null)
        )
        assertEquals(setOf(key("below"), key("above")), RadarFilters(
            minimumAltitudeMeters = -10.0, maximumAltitudeMeters = 100.0).hiddenTracks(targets, null, emptySet()))
        assertEquals(setOf(key("below")), RadarFilters(minimumAltitudeMeters = -10.0)
            .hiddenTracks(targets, null, emptySet()))
        assertEquals(setOf(key("above")), RadarFilters(maximumAltitudeMeters = 100.0)
            .hiddenTracks(targets, null, emptySet()))
        assertTrue(RadarFilters(minimumAltitudeMeters = 100.0, maximumAltitudeMeters = 100.0).isValid)
        assertFalse(RadarFilters(minimumAltitudeMeters = 101.0, maximumAltitudeMeters = 100.0).isValid)
        assertFalse(RadarFilters(minimumAltitudeMeters = Double.NaN).isValid)
    }

    @Test
    fun onlyConfirmedGroundTargetsHideAndSelectionAndEmergencyOverrideBothFilters() {
        val targets = mapOf(
            key("ground") to track(null, ground = true),
            key("unknown") to track(null),
            key("selected") to track(-5.0, ground = true),
            key("emergency") to track(-5.0, ground = true)
        )
        assertTrue(RadarFilters().hiddenTracks(targets, null, emptySet()).isEmpty())
        val filtered = RadarFilters(showGround = false, minimumAltitudeMeters = 0.0)
        assertEquals(setOf(key("ground")), filtered.hiddenTracks(targets, key("selected"), setOf(key("emergency"))))
        assertEquals(setOf(key("ground"), key("selected")),
            filtered.hiddenTracks(targets, null, setOf(key("emergency"))))
    }

    @Test
    fun hiddenTrailKeepsHistoryAndCannotDisplaceVisiblePointInSameCell() = runTest {
        val hidden = key("hidden")
        val visible = key("visible")
        val fixes = mapOf(hidden to listOf(HistoricalFix(center, now)),
            visible to listOf(HistoricalFix(center, now.minusSeconds(1))))
        val history = TrackHistorySnapshot(now, fixes)
        val geometry = RadarGeometry(center, 800.0, 400.0, 10_000.0)
        val all = geometry.prepareTrails(history, cellPixels = 3.0)
        assertEquals(now, all.marksFor(geometry, history).single().observedAt)
        val filtered = geometry.prepareTrails(history, all, cellPixels = 3.0, hiddenTracks = setOf(hidden))
        assertEquals(now.minusSeconds(1), filtered.marksFor(geometry, history).single().observedAt)
        assertEquals(fixes, history.tracks)
        val restored = geometry.prepareTrails(history, filtered, cellPixels = 3.0)
        assertEquals(now, restored.marksFor(geometry, history).single().observedAt)
        assertEquals(0, restored.stats.projections)
    }

    private fun key(value: String) = TrackKey("test", TrackKeyKind.SOURCE_LOCAL, value)

    private fun track(altitude: Double?, ground: Boolean? = null, geometric: Double? = null): TrackedAircraft {
        val aircraft = Aircraft(
            identity = AircraftIdentity("test"),
            position = AircraftPosition(0.0, 0.0, barometricAltitudeMeters = altitude, geometricAltitudeMeters = geometric),
            motion = AircraftMotion(onGround = ground),
            sourceId = "test",
            receivedAt = now
        )
        return TrackedAircraft(aircraft, aircraft, now, now, TrackState.CURRENT)
    }
}
