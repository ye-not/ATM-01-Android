package com.yenot.atm01.core.domain.control

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ControlModelsTest {

    private val now =
        Instant.parse("2026-12-09T12:00:00Z")

    private val mapper = FakeInputMapper()

    @Test
    fun acceptsSignedRotation() {
        assertEquals(3, InputAction.Rotate(3).steps)
        assertEquals(-3, InputAction.Rotate(-3).steps)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroRotation() {
        InputAction.Rotate(0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeSwitchPosition() {
        InputAction.SwitchPosition(-1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidLongPressDuration() {
        InputAction.LongPress(0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankControlId() {
        InputEvent(
            "",
            InputOrigin.HARDWARE,
            InputAction.Press,
            now
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroZoomChange() {
        ControlCommand.Radar.ChangeZoom(0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankAircraftId() {
        ControlCommand.Radar.SelectAircraft("")
    }

    @Test
    fun acceptsBrightnessBoundaries() {
        assertEquals(
            0,
            ControlCommand.System.SetBrightness(0).percent
        )
        assertEquals(
            100,
            ControlCommand.System.SetBrightness(100).percent
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidBrightness() {
        ControlCommand.System.SetBrightness(101)
    }

    @Test
    fun acceptsDirectCommandWithoutControlId() {
        val request = CommandRequest(
            ControlCommand.Radar.Recenter,
            InputOrigin.TOUCHSCREEN,
            now
        )

        assertNull(request.controlId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankRejectionReason() {
        CommandResult.Rejected("")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankFailureReason() {
        CommandResult.Failed("")
    }

    @Test
    fun mapsEncoderRotationAndPreservesMetadata() {
        val event = InputEvent(
            "test_zoom",
            InputOrigin.HARDWARE,
            InputAction.Rotate(-3),
            now
        )

        val result =
            mapper.map(event) as InputMappingResult.Mapped

        assertEquals(
            ControlCommand.Radar.ChangeZoom(-3),
            result.request.command
        )

        assertEquals(event.origin, result.request.origin)
        assertEquals(event.controlId, result.request.controlId)
        assertEquals(event.occurredAt, result.request.requestedAt)
    }

    @Test
    fun hardwareAndTouchProduceSameCommand() {
        val hardware = mapper.map(
            InputEvent(
                "test_recenter",
                InputOrigin.HARDWARE,
                InputAction.Press,
                now
            )
        ) as InputMappingResult.Mapped

        val touch = mapper.map(
            InputEvent(
                "test_recenter",
                InputOrigin.TOUCHSCREEN,
                InputAction.Tap,
                now
            )
        ) as InputMappingResult.Mapped

        assertEquals(
            hardware.request.command,
            touch.request.command
        )

        assertNotEquals(
            hardware.request.origin,
            touch.request.origin
        )
    }

    @Test
    fun distinguishesUnmappedAndIgnoredEvents() {
        val unmapped = mapper.map(
            InputEvent(
                "unknown",
                InputOrigin.HARDWARE,
                InputAction.Press,
                now
            )
        )

        val ignored = mapper.map(
            InputEvent(
                "test_recenter",
                InputOrigin.HARDWARE,
                InputAction.Release,
                now
            )
        )

        assertEquals(InputMappingResult.Unmapped, unmapped)
        assertEquals(InputMappingResult.Ignored, ignored)
    }
}
