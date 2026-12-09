package com.yenot.atm01.core.domain.control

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
}
