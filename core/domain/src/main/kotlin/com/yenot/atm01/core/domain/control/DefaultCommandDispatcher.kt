package com.yenot.atm01.core.domain.control

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DefaultCommandDispatcher(
    handlers: List<CommandHandler>
) : CommandDispatcher {

    private val handlers = handlers.toList()

    private val mutex = Mutex()

    override suspend fun dispatch(
        request: CommandRequest
    ): CommandResult = mutex.withLock {

        val matchingHandlers = handlers.filter {
            it.supports(request.command)
        }

        when (matchingHandlers.size) {
            0 -> CommandResult.Unsupported

            1 -> matchingHandlers.single()
                .execute(request)

            else -> CommandResult.Failed(
                reason = "Multiple handlers support the command"
            )
        }
    }
}
