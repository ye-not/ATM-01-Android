package com.yenot.atm01.core.domain.control

sealed interface InputMappingResult {

    data class Mapped(
        val request: CommandRequest
    ) : InputMappingResult

    data object Unmapped : InputMappingResult

    data object Ignored : InputMappingResult
}
