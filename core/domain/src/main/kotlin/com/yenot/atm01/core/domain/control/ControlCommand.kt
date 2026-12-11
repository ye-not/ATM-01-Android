package com.yenot.atm01.core.domain.control

import com.yenot.atm01.core.domain.radar.RadarFilters
import com.yenot.atm01.core.domain.radar.RadarGesture
import com.yenot.atm01.core.domain.tracking.TrackKey

sealed interface ControlCommand {

    enum class DataTagMode { OFF, BASIC, FULL }

    sealed interface Radar : ControlCommand {

        data class ChangeZoom(
            val steps: Int
        ) : Radar {
            init {
                require(steps != 0)
            }
        }

        data object Recenter : Radar

        data object CycleDataTagMode : Radar

        data object CycleVectorMode : Radar

        data object CycleTrailMode : Radar

        data class Transform(val gesture: RadarGesture) : Radar

        data class SelectAircraft(
            val aircraftId: String
        ) : Radar {
            init {
                require(aircraftId.isNotBlank())
            }
        }

        data class SelectTrack(val key: TrackKey) : Radar

        data class SetFilters(val filters: RadarFilters) : Radar

        data object CycleAlertRadius : Radar

        data object ToggleFollow : Radar

        data object ClearSelection : Radar
    }

    sealed interface System : ControlCommand {

        data class SetBrightness(
            val percent: Int
        ) : System {
            init {
                require(percent in 0..100)
            }
        }

        data object OpenServiceMenu : System

        data object CloseServiceMenu : System
    }
}
