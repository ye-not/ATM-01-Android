package com.yenot.atm01.core.domain.control

internal class FakeInputMapper : InputMapper {

    override fun map(
        event: InputEvent
    ): InputMappingResult {

        val command = when (event.controlId) {

            "test_zoom" -> when (val action = event.action) {
                is InputAction.Rotate ->
                    ControlCommand.Radar.ChangeZoom(action.steps)

                else -> return InputMappingResult.Ignored
            }

            "test_recenter" -> when (event.action) {
                InputAction.Press,
                InputAction.Tap ->
                    ControlCommand.Radar.Recenter

                else -> return InputMappingResult.Ignored
            }

            else -> return InputMappingResult.Unmapped
        }

        return InputMappingResult.Mapped(
            CommandRequest(
                command = command,
                origin = event.origin,
                requestedAt = event.occurredAt,
                controlId = event.controlId
            )
        )
    }
}
