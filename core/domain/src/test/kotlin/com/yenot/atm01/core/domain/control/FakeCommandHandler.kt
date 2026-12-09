package com.yenot.atm01.core.domain.control

import kotlinx.coroutines.delay

internal class FakeCommandHandler(
    private val predicate: (ControlCommand) -> Boolean,
    private val result: CommandResult = CommandResult.Executed,
    private val executionDelayMillis: Long = 0
) : CommandHandler {

    val started = mutableListOf<CommandRequest>()

    val completed = mutableListOf<CommandRequest>()

    override fun supports(
        command: ControlCommand
    ): Boolean = predicate(command)

    override suspend fun execute(
        request: CommandRequest
    ): CommandResult {

        started.add(request)

        delay(executionDelayMillis)

        completed.add(request)

        return result
    }
}
