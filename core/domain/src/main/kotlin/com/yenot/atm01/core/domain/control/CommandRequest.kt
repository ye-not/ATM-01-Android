package com.yenot.atm01.core.domain.control

import java.time.Instant

data class CommandRequest(
    val command: ControlCommand,
    val origin: InputOrigin,
    val requestedAt: Instant,
    val controlId: String? = null
) {
    init {
        require(controlId == null || controlId.isNotBlank())
    }
}
