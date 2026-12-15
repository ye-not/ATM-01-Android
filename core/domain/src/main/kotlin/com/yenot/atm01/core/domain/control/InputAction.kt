package com.yenot.atm01.core.domain.control

import com.yenot.atm01.core.domain.radar.RadarFilters
import com.yenot.atm01.core.domain.radar.RadarGesture
import com.yenot.atm01.core.domain.tracking.TrackKey

sealed interface InputAction {

    data object Press : InputAction

    data object Release : InputAction

    data class LongPress(
        val durationMillis: Long
    ) : InputAction {
        init {
            require(durationMillis > 0)
        }
    }

    data class Rotate(
        val steps: Int
    ) : InputAction {
        init {
            require(steps != 0)
        }
    }

    data class SwitchPosition(
        val position: Int
    ) : InputAction {
        init {
            require(position >= 0)
        }
    }

    data object Tap : InputAction

    data class Place(val command: ControlCommand.Radar.Place) : InputAction

    data class SelectTrack(val key: TrackKey?) : InputAction

    data class ClearFilter(val filter: ControlCommand.Radar.ClearFilter) : InputAction
    data class SetFilters(val filters: RadarFilters) : InputAction

    data class MoveRadar(val gesture: RadarGesture) : InputAction
}
