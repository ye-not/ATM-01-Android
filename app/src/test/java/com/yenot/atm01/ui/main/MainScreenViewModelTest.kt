package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.CommandRequest
import com.yenot.atm01.core.domain.control.CommandResult
import com.yenot.atm01.core.domain.control.ControlCommand
import com.yenot.atm01.core.domain.control.InputOrigin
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
    fun startsWithDefaultScreenState() {
        val initial = MainScreenViewModel().state.value

        assertEquals(MainScreenState(), initial)
        assertEquals(74_080.0, initial.radar.rangeMeters, 0.0)
        assertTrue(initial.radar.aircraft.isEmpty())
        assertNull(initial.radar.selectedAircraftId)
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

        model.assertZoom(4, 9_260.0)
        model.assertZoom(1, 9_260.0)
        model.assertZoom(-7, 592_640.0)
        model.assertZoom(-1, 592_640.0)
    }

    @Test
    fun extremeStepsDoNotOverflow() = runBlocking {
        val model = MainScreenViewModel()

        model.assertZoom(Int.MIN_VALUE, 592_640.0)
        model.assertZoom(Int.MAX_VALUE, 9_260.0)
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
        assertNull(cleared.radar.selectedAircraftId)
        assertEquals(listOf(aircraft), cleared.radar.aircraft)
        assertEquals(CommandResult.Executed, model.dispatch(clear))
        assertEquals(cleared, model.state.value)
    }

    @Test
    fun unsupportedCommandsLeaveStateUnchanged() = runBlocking {
        val model = modelWithAircraft(selectedAircraftId = aircraft.identity.id)
        val before = model.state.value
        val unsupported = listOf(
            ControlCommand.Radar.Recenter,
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
        assertNull(model.state.value.radar.selectedAircraftId)
        assertEquals(37_040.0, model.state.value.radar.rangeMeters, 0.0)
    }

    private val aircraft = Aircraft(
        identity = AircraftIdentity(id = "test-aircraft"),
        sourceId = "test",
        receivedAt = Instant.EPOCH
    )

    private fun modelWithAircraft(selectedAircraftId: String? = null) = MainScreenViewModel(
        MainScreenState(
            radar = RadarUiState(aircraft = listOf(aircraft), selectedAircraftId = selectedAircraftId)
        )
    )

    private fun request(command: ControlCommand, origin: InputOrigin = InputOrigin.TOUCHSCREEN) =
        CommandRequest(command = command, origin = origin, requestedAt = Instant.EPOCH)

    private suspend fun MainScreenViewModel.assertZoom(steps: Int, expectedMeters: Double) {
        assertEquals(CommandResult.Executed, dispatch(request(ControlCommand.Radar.ChangeZoom(steps))))
        assertEquals(expectedMeters, state.value.radar.rangeMeters, 0.0)
    }
}
