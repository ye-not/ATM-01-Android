package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.CommandRequest
import com.yenot.atm01.core.domain.control.CommandResult
import com.yenot.atm01.core.domain.control.ControlCommand
import com.yenot.atm01.core.domain.control.InputOrigin
import com.yenot.atm01.core.domain.radar.RadarGesture
import com.yenot.atm01.core.domain.radar.ScreenPoint
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackKeyKind
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackedAircraft
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftIdentity
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainScreenViewModelTest {
    @Test
    fun gestureAndHardwareRecenterChangeOnlyTheLiveNavigationState() = runBlocking {
        val model = MainScreenViewModel()
        val initial = model.state.value.radar
        val gesture = RadarGesture(800.0, 400.0, ScreenPoint(300.0, 180.0), ScreenPoint(400.0, 220.0), 1)
        assertEquals(CommandResult.Executed, model.dispatch(request(ControlCommand.Radar.Transform(gesture))))
        val moved = model.state.value.radar
        assertTrue(moved.navigation.center != initial.navigation.center)
        assertEquals(initial.navigation.reference, moved.navigation.reference)
        assertNull(moved.navigation.home)
        assertEquals(37_040.0, moved.rangeMeters, 0.0)
        assertEquals(CommandResult.Executed, model.dispatch(request(ControlCommand.Radar.Recenter, InputOrigin.HARDWARE)))
        assertEquals(initial.navigation, model.state.value.radar.navigation)
        assertEquals(moved.rangeMeters, model.state.value.radar.rangeMeters, 0.0)
    }

    @Test
    fun pinchAccumulatesAndRequiresAFullOppositeStepToReverse() {
        val pinch = RadarPinchSteps()
        assertEquals(0, pinch.add(1.1))
        assertEquals(0, pinch.add(1.1))
        assertEquals(1, pinch.add(1.05))
        assertEquals(0, pinch.add(0.97))
        assertEquals(0, pinch.add(0.95))
        assertEquals(-1, pinch.add(0.8))
    }

    @Test
    fun startsWithDefaultScreenState() {
        val initial = MainScreenViewModel().state.value

        assertEquals(MainScreenState(), initial)
        assertEquals(74_080.0, initial.radar.rangeMeters, 0.0)
        assertTrue(initial.radar.airspace.targets.isEmpty())
        assertNull(initial.radar.selectedTrackKey)
    }

    @Test
    fun zoomsInAndOut() = runBlocking {
        val model = MainScreenViewModel()

        model.assertZoom(1, 37_040.0)
        model.assertZoom(-1, 74_080.0)
        model.assertZoom(-1, 148_160.0)
    }

    @Test
    fun zoomsByMultipleSteps() = runBlocking {
        val model = MainScreenViewModel()

        model.assertZoom(2, 18_520.0)
        model.assertZoom(-4, 296_320.0)
    }

    @Test
    fun clampsZoomAtBothEnds() = runBlocking {
        val model = MainScreenViewModel()

        model.assertZoom(5, 1_852.0)
        model.assertZoom(1, 1_852.0)
        model.assertZoom(-8, 592_640.0)
        model.assertZoom(-1, 592_640.0)
    }

    @Test
    fun extremeStepsDoNotOverflow() = runBlocking {
        val model = MainScreenViewModel()

        model.assertZoom(Int.MIN_VALUE, 592_640.0)
        model.assertZoom(Int.MAX_VALUE, 1_852.0)
    }

    @Test
    fun selectsAircraftPresentOnRadar() = runBlocking {
        val model = modelWithAircraft()

        val result = model.dispatch(request(ControlCommand.Radar.SelectAircraft(aircraft.identity.id)))

        assertEquals(CommandResult.Executed, result)
        assertEquals(aircraft, model.state.value.radar.selectedAircraft)
    }

    @Test
    fun rejectsUnknownAircraftAndPreservesCurrentSelection() = runBlocking {
        val model = modelWithAircraft(selectedAircraftId = aircraft.identity.id)
        val before = model.state.value

        val result = model.dispatch(request(ControlCommand.Radar.SelectAircraft("unknown")))

        assertTrue(result is CommandResult.Rejected)
        assertEquals(before, model.state.value)
    }

    @Test
    fun clearsSelectionIdempotently() = runBlocking {
        val model = modelWithAircraft(selectedAircraftId = aircraft.identity.id)
        val clear = request(ControlCommand.Radar.ClearSelection)

        assertEquals(CommandResult.Executed, model.dispatch(clear))
        val cleared = model.state.value
        assertNull(cleared.radar.selectedTrackKey)
        assertEquals(aircraft, cleared.radar.airspace.targets.getValue(aircraftKey).latestObservation)
        assertEquals(CommandResult.Executed, model.dispatch(clear))
        assertEquals(cleared, model.state.value)
    }

    @Test
    fun unsupportedCommandsLeaveStateUnchanged() = runBlocking {
        val model = modelWithAircraft(selectedAircraftId = aircraft.identity.id)
        val before = model.state.value
        val unsupported = listOf(
            ControlCommand.System.SetBrightness(30),
            ControlCommand.System.OpenServiceMenu,
            ControlCommand.System.CloseServiceMenu
        )

        for (command in unsupported) {
            assertEquals(CommandResult.Unsupported, model.dispatch(request(command)))
            assertEquals(before, model.state.value)
        }
    }

    @Test
    fun commandsFromDifferentOriginsApplyInSequence() = runBlocking {
        val model = modelWithAircraft()

        val select = request(
            ControlCommand.Radar.SelectAircraft(aircraft.identity.id),
            InputOrigin.TOUCHSCREEN
        )
        val zoom = request(ControlCommand.Radar.ChangeZoom(1), InputOrigin.HARDWARE)
        val clear = request(ControlCommand.Radar.ClearSelection, InputOrigin.DIAGNOSTICS)

        assertEquals(CommandResult.Executed, model.dispatch(select))
        assertEquals(CommandResult.Executed, model.dispatch(zoom))
        assertEquals(aircraft, model.state.value.radar.selectedAircraft)
        assertEquals(37_040.0, model.state.value.radar.rangeMeters, 0.0)
        assertEquals(CommandResult.Executed, model.dispatch(clear))
        assertNull(model.state.value.radar.selectedTrackKey)
        assertEquals(37_040.0, model.state.value.radar.rangeMeters, 0.0)
    }

    @Test
    fun tagModeCommandCyclesWithoutChangingTheNavigationOrAirspace() = runBlocking {
        val model = modelWithAircraft()
        val before = model.state.value.radar
        assertEquals(ControlCommand.DataTagMode.BASIC, before.dataTagMode)
        for (next in listOf(ControlCommand.DataTagMode.FULL, ControlCommand.DataTagMode.OFF, ControlCommand.DataTagMode.BASIC)) {
            assertEquals(CommandResult.Executed, model.dispatch(request(ControlCommand.Radar.CycleDataTagMode, InputOrigin.HARDWARE)))
            assertEquals(before.copy(preferences = before.preferences.copy(dataTagMode = next)), model.state.value.radar)
        }
    }

    private val aircraft = Aircraft(
        identity = AircraftIdentity(id = "test-aircraft"),
        sourceId = "test",
        receivedAt = Instant.EPOCH
    )

    private val aircraftKey = TrackKey("test", TrackKeyKind.SOURCE_LOCAL, "test-aircraft")

    private fun modelWithAircraft(selectedAircraftId: String? = null) = MainScreenViewModel(
        MainScreenState(
            radar = RadarUiState(
                airspace = AirspaceSnapshot(reportedCount = 1, targets = mapOf(
                    aircraftKey to TrackedAircraft(aircraft, null, null, Instant.EPOCH, TrackState.STALE)
                )),
                selectedTrackKey = aircraftKey.takeIf { selectedAircraftId == aircraft.identity.id }
            )
        )
    )

    private fun request(command: ControlCommand, origin: InputOrigin = InputOrigin.TOUCHSCREEN) =
        CommandRequest(command = command, origin = origin, requestedAt = Instant.EPOCH)

    private suspend fun MainScreenViewModel.assertZoom(steps: Int, expectedMeters: Double) {
        assertEquals(CommandResult.Executed, dispatch(request(ControlCommand.Radar.ChangeZoom(steps))))
        assertEquals(expectedMeters, state.value.radar.rangeMeters, 0.0)
    }
}
