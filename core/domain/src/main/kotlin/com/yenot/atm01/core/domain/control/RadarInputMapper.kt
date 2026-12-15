package com.yenot.atm01.core.domain.control

object RadarInputMapper : InputMapper {
    const val PLACES = "radar.places"
    const val MAP = "radar.map"
    const val ZOOM = "radar.zoom"
    const val RECENTER = "radar.recenter"
    const val DATA_TAGS = "radar.data-tags"
    const val VECTORS = "radar.vectors"
    const val TRAILS = "radar.trails"
    const val FOLLOW = "radar.follow"
    const val CLEAR_SELECTION = "radar.clear-selection"
    const val ALERTS = "radar.alerts"
    const val FILTERS = "radar.filters"
    const val SURFACE = "radar.surface"

    override fun map(event: InputEvent): InputMappingResult {
        val action = event.action
        val command = when {
            event.controlId == PLACES && action is InputAction.Place -> action.command
            event.controlId == PLACES && (action == InputAction.Tap || action == InputAction.Press) ->
                ControlCommand.Radar.Place.Open()
            event.controlId == MAP && (action == InputAction.Tap || action == InputAction.Press) ->
                ControlCommand.Radar.CycleMap
            event.controlId == ZOOM && action is InputAction.Rotate -> ControlCommand.Radar.ChangeZoom(action.steps)
            event.controlId == RECENTER && (action == InputAction.Tap || action == InputAction.Press) ->
                ControlCommand.Radar.Recenter
            event.controlId == DATA_TAGS && (action == InputAction.Tap || action == InputAction.Press) ->
                ControlCommand.Radar.CycleDataTagMode
            event.controlId == VECTORS && (action == InputAction.Tap || action == InputAction.Press) ->
                ControlCommand.Radar.CycleVectorMode
            event.controlId == TRAILS && (action == InputAction.Tap || action == InputAction.Press) ->
                ControlCommand.Radar.CycleTrailMode
            event.controlId == FOLLOW && (action == InputAction.Tap || action == InputAction.Press) ->
                ControlCommand.Radar.ToggleFollow
            event.controlId == CLEAR_SELECTION && action == InputAction.Tap -> ControlCommand.Radar.ClearSelection
            event.controlId == ALERTS && (action == InputAction.Tap || action == InputAction.Press) ->
                ControlCommand.Radar.CycleAlertRadius
            event.controlId == FILTERS && action is InputAction.ClearFilter -> action.filter
            event.controlId == FILTERS && action is InputAction.SetFilters -> ControlCommand.Radar.SetFilters(action.filters)
            event.controlId == SURFACE && action is InputAction.SelectTrack ->
                action.key?.let { ControlCommand.Radar.SelectTrack(it) } ?: ControlCommand.Radar.ClearSelection
            event.controlId == SURFACE && action is InputAction.MoveRadar -> ControlCommand.Radar.Transform(action.gesture)
            else -> return InputMappingResult.Unmapped
        }
        return InputMappingResult.Mapped(CommandRequest(command, event.origin, event.occurredAt, event.controlId))
    }
}
