package com.yenot.atm01.core.domain.control

sealed interface CommandResult {

    data object Executed : CommandResult

    data class Rejected(
        val reason: String
    ) : CommandResult {
        init {
            require(reason.isNotBlank())
        }
    }

    data object Unsupported : CommandResult

    data class Failed(
        val reason: String
    ) : CommandResult {
        init {
            require(reason.isNotBlank())
        }
    }
}
