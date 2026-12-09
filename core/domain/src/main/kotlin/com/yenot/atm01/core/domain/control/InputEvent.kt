package com.yenot.atm01.core.domain.control

import java.time.Instant

data class InputEvent(
    val controlId: String,
    val origin: InputOrigin,
    val action: InputAction,
    val occurredAt: Instant
) {
    init {
        require(controlId.isNotBlank())
    }
}
