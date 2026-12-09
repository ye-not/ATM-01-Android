package com.yenot.atm01.core.domain.control

/**
 * Central entry point for functional commands.
 *
 * Commands must be processed sequentially.
 * Expected execution failures must be returned
 * as CommandResult values.
 *
 * Coroutine cancellation must propagate normally.
 */
fun interface CommandDispatcher {

    suspend fun dispatch(
        request: CommandRequest
    ): CommandResult
}
