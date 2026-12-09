package com.yenot.atm01.core.domain.control

/**
 * Converts input events into functional commands.
 *
 * Mapping must not execute commands or modify
 * application state.
 */
fun interface InputMapper {

    fun map(event: InputEvent): InputMappingResult
}
