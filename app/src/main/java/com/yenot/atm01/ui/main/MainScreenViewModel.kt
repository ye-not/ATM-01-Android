package com.yenot.atm01.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yenot.atm01.core.domain.control.CommandDispatcher
import com.yenot.atm01.core.domain.control.CommandHandler
import com.yenot.atm01.core.domain.control.CommandRequest
import com.yenot.atm01.core.domain.control.CommandResult
import com.yenot.atm01.core.domain.control.ControlCommand
import com.yenot.atm01.core.domain.control.DefaultCommandDispatcher
import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainScreenViewModel internal constructor(
    initialState: MainScreenState,
    settingsRepository: SettingsRepository? = null
) : ViewModel() {

    constructor() : this(MainScreenState())

    private val mutableState = MutableStateFlow(initialState)
    val state: StateFlow<MainScreenState> = mutableState.asStateFlow()

    private val mutableSettings = MutableStateFlow(if (settingsRepository == null) InstrumentSettings() else null)
    val settings: StateFlow<InstrumentSettings?> = mutableSettings.asStateFlow()

    private val dispatcher: CommandDispatcher = DefaultCommandDispatcher(listOf(RadarCommandHandler()))

    init {
        require(initialState.radar.rangeMeters in RadarRanges)
        if (settingsRepository != null) {
            viewModelScope.launch {
                settingsRepository.settings.collect { saved ->
                    if (mutableSettings.value == null) {
                        val current = mutableState.value
                        mutableState.value = current.copy(radar = current.radar.copy(rangeMeters = saved.initialRangeMeters))
                    }
                    mutableSettings.value = saved
                }
            }
        }
    }

    suspend fun dispatch(request: CommandRequest): CommandResult = dispatcher.dispatch(request)

    private inner class RadarCommandHandler : CommandHandler {

        override fun supports(command: ControlCommand): Boolean = command is ControlCommand.Radar

        override suspend fun execute(request: CommandRequest): CommandResult {
            val current = mutableState.value
            val radar = current.radar
            val updatedRadar = when (val command = request.command) {
                is ControlCommand.Radar.ChangeZoom -> {
                    radar.copy(rangeMeters = RadarRanges.change(radar.rangeMeters, command.steps))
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
