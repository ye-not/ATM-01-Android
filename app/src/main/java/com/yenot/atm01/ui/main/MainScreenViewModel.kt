package com.yenot.atm01.ui.main

import androidx.lifecycle.ViewModel
import com.yenot.atm01.core.domain.control.CommandDispatcher
import com.yenot.atm01.core.domain.control.CommandHandler
import com.yenot.atm01.core.domain.control.CommandRequest
import com.yenot.atm01.core.domain.control.CommandResult
import com.yenot.atm01.core.domain.control.ControlCommand
import com.yenot.atm01.core.domain.control.DefaultCommandDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class MainScreenViewModel internal constructor(initialState: MainScreenState) : ViewModel() {

    constructor() : this(MainScreenState())

    init {
        require(initialState.radar.rangeMeters in RADAR_RANGES_METERS)
    }

    private val mutableState = MutableStateFlow(initialState)
    val state: StateFlow<MainScreenState> = mutableState.asStateFlow()

    private val dispatcher: CommandDispatcher = DefaultCommandDispatcher(listOf(RadarCommandHandler()))

    suspend fun dispatch(request: CommandRequest): CommandResult = dispatcher.dispatch(request)

    private inner class RadarCommandHandler : CommandHandler {

        override fun supports(command: ControlCommand): Boolean = command is ControlCommand.Radar

        override suspend fun execute(request: CommandRequest): CommandResult {
            val current = mutableState.value
            val radar = current.radar
            val updatedRadar = when (val command = request.command) {
                is ControlCommand.Radar.ChangeZoom -> {
                    val currentIndex = RADAR_RANGES_METERS.indexOf(radar.rangeMeters)
                    val nextIndex = (currentIndex.toLong() - command.steps)
                        .coerceIn(0L, RADAR_RANGES_METERS.lastIndex.toLong())
                        .toInt()
                    radar.copy(rangeMeters = RADAR_RANGES_METERS[nextIndex])
                }

                is ControlCommand.Radar.SelectAircraft -> {
                    if (radar.aircraft.none { it.identity.id == command.aircraftId }) {
                        return CommandResult.Rejected("Aircraft is not in the current radar state")
                    }
                    radar.copy(selectedAircraftId = command.aircraftId)
                }

                ControlCommand.Radar.ClearSelection -> radar.copy(selectedAircraftId = null)
                else -> return CommandResult.Unsupported
            }

            mutableState.value = current.copy(radar = updatedRadar)
            return CommandResult.Executed
        }
    }
}
