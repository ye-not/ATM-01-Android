package com.yenot.atm01.core.domain.control

/**
 * Executes commands belonging to a functional area.
 */
interface CommandHandler {

    fun supports(command: ControlCommand): Boolean

    suspend fun execute(
        request: CommandRequest
    ): CommandResult
}
