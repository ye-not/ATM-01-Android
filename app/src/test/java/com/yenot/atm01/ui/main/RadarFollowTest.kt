package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.CommandRequest
import com.yenot.atm01.core.domain.control.ControlCommand.Radar
import com.yenot.atm01.core.domain.control.InputOrigin
import com.yenot.atm01.core.domain.radar.RadarGesture
import com.yenot.atm01.core.domain.radar.ScreenPoint
import com.yenot.atm01.core.domain.tracking.*
import com.yenot.atm01.core.model.*
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RadarFollowTest {
    private val now = Instant.EPOCH
    private val key = TrackKey("test", TrackKeyKind.SOURCE_LOCAL, "one")
    private val canonical = TrackKey("test", TrackKeyKind.ICAO24, "abcdef")

    @Test
    fun selectionDoesNotMoveAndExplicitFollowSurvivesZoomUntilPan() = runBlocking {
        val model = model()
        val previousCenter = model.radar.navigation.center
        model.send(Radar.SelectTrack(key))
        assertFalse(model.radar.followEnabled)
        assertEquals(previousCenter, model.radar.navigation.center)
        model.send(Radar.ToggleFollow)
        kotlinx.coroutines.delay(550)
        assertTrue(model.radar.followEnabled)
        assertEquals(GeoPoint(56.0, 38.0), model.radar.navigation.center)
        model.send(Radar.ChangeZoom(1))
        assertTrue(model.radar.followEnabled)
        model.send(Radar.Transform(RadarGesture(800.0, 400.0, ScreenPoint(20.0, 20.0), ScreenPoint(60.0, 20.0), 0)))
        assertFalse(model.radar.followEnabled)
        assertEquals(key, model.radar.selectedTrackKey)
        model.send(Radar.ToggleFollow)
        assertTrue(model.radar.followEnabled)
        model.send(Radar.Recenter)
        assertFalse(model.radar.followEnabled)
        assertEquals(model.radar.navigation.reference, model.radar.navigation.center)
        assertEquals(key, model.radar.selectedTrackKey)
        model.send(Radar.ClearSelection)
        assertNull(model.radar.selectedAircraft)
    }

    @Test
    fun promotionPreservesSelectionAndLossKeepsPanelAfterRemoval() = runBlocking {
        val model = model()
        val previousCenter = model.radar.navigation.center
        model.send(Radar.SelectTrack(key))
        assertFalse(model.radar.followEnabled)
        assertEquals(previousCenter, model.radar.navigation.center)
        model.send(Radar.ToggleFollow)
        kotlinx.coroutines.delay(550)
        val moved = track(longitude = 39.0).copy(promotedFrom = mapOf(key to now))
        model.updateAirspace(snapshot(canonical, moved))
        assertEquals(canonical, model.radar.selectedTrackKey)
        model.updateFollowCenter()
        assertEquals(GeoPoint(56.0, 39.0), model.radar.navigation.center)
        model.updateAirspace(snapshot(canonical, moved.copy(state = TrackState.LOST)))
        assertFalse(model.radar.followEnabled)
        assertTrue(model.radar.selectedLost)
        assertEquals(model.radar.navigation.reference, model.radar.navigation.center)
        model.updateAirspace(AirspaceSnapshot())
        assertNull(model.radar.selectedTrackKey)
        assertTrue(model.radar.selectedLost)
        assertEquals(39.0, requireNotNull(model.radar.selectedAircraft?.position).longitude, 0.0)
        model.send(Radar.ClearSelection)
        assertFalse(model.radar.selectedLost)
    }

    @Test
    fun providerHandoverPreservesSelectionAndFollow() = runBlocking {
        fun frame(provider: String, longitude: Double): AirspaceSnapshot {
            val track = track(longitude)
            val observation = track.latestObservation.copy(
                identity = AircraftIdentity(provider, canonical.value), providerId = provider
            )
            return snapshot(canonical, track.copy(latestObservation = observation, positionObservation = observation))
        }
        val model = model()
        model.updateAirspace(frame("a", 38.0))
        val previousCenter = model.radar.navigation.center
        model.send(Radar.SelectTrack(canonical))
        assertFalse(model.radar.followEnabled)
        assertEquals(previousCenter, model.radar.navigation.center)
        model.send(Radar.ToggleFollow)
        kotlinx.coroutines.delay(550)
        model.updateAirspace(frame("b", 39.0))
        model.updateFollowCenter()
        assertTrue(model.radar.followEnabled)
        assertEquals(canonical, model.radar.selectedTrackKey)
        assertEquals(GeoPoint(56.0, 39.0), model.radar.navigation.center)
    }

    @Test
    fun sourceChangeClearsSelectionAndStopsFollow() = runBlocking {
        val model = model()
        val previousCenter = model.radar.navigation.center
        model.send(Radar.SelectTrack(key))
        assertFalse(model.radar.followEnabled)
        assertEquals(previousCenter, model.radar.navigation.center)
        model.send(Radar.ToggleFollow)
        kotlinx.coroutines.delay(550)
        model.updateAirspace(AirspaceSnapshot(com.yenot.atm01.core.domain.datasource.DataSourceStatus("other")))
        assertNull(model.radar.selectedAircraft)
        assertFalse(model.radar.followEnabled)
        assertEquals(model.radar.navigation.reference, model.radar.navigation.center)
    }

    @Test
    fun tappingTagUsesItsTrackKeyBeforeAnOverlappingSymbol() {
        val mark = com.yenot.atm01.core.domain.radar.RadarTargetMark(ScreenPoint(10.0, 10.0),
            com.yenot.atm01.core.domain.radar.AircraftSymbol.AIRPLANE, null, TrackState.CURRENT, false, key)
        val label = TagText(listOf("ONE"), 35.0, 14.0)
        val placement = TagPlacement(TagInput(key, mark, label, label), label, true, 0, 38.0, 14.0)
        val other = mark.copy(point = ScreenPoint(42.0, 16.0), key = canonical)
        assertEquals(key, hitRadarTarget(androidx.compose.ui.geometry.Offset(42f, 16f),
            listOf(placement), listOf(mark, other), 18f))
    }

    @Test fun repeatedTapCyclesCoincidentAircraft() {
        val mark = com.yenot.atm01.core.domain.radar.RadarTargetMark(ScreenPoint(10.0, 10.0),
            com.yenot.atm01.core.domain.radar.AircraftSymbol.AIRPLANE, null, TrackState.CURRENT, false, key)
        val marks = listOf(mark, mark.copy(key = canonical))
        val tap = androidx.compose.ui.geometry.Offset(10f, 10f)
        assertEquals(canonical, hitRadarTarget(tap, emptyList(), marks, 18f, key))
        assertEquals(key, hitRadarTarget(tap, emptyList(), marks, 18f, canonical))
    }

    @Test fun changingSelectionCancelsApproach() = runBlocking {
        val model = model()
        model.updateAirspace(AirspaceSnapshot(targets = mapOf(key to track(),canonical to track(39.0))))
        model.send(Radar.SelectTrack(key))
        model.send(Radar.ToggleFollow)
        model.send(Radar.SelectTrack(canonical))
        val center = model.radar.navigation.center
        kotlinx.coroutines.delay(480)
        assertFalse(model.radar.followEnabled)
        assertEquals(canonical,model.radar.selectedTrackKey)
        assertEquals(center,model.radar.navigation.center)
    }

    private fun model() = MainScreenViewModel(MainScreenState(radar = RadarUiState(airspace = snapshot(key, track()))))
    private fun track(longitude: Double = 38.0): TrackedAircraft {
        val aircraft = Aircraft(AircraftIdentity("one"), AircraftPosition(56.0, longitude, updatedAt = now),
            sourceId = "test", receivedAt = now)
        return TrackedAircraft(aircraft, aircraft, now, now, TrackState.CURRENT)
    }

    private fun snapshot(id: TrackKey, aircraft: TrackedAircraft) = AirspaceSnapshot(targets = mapOf(id to aircraft))
    private val MainScreenViewModel.radar get() = state.value.radar
    private suspend fun MainScreenViewModel.send(command: Radar) =
        dispatch(CommandRequest(command, InputOrigin.TOUCHSCREEN, now))
}
