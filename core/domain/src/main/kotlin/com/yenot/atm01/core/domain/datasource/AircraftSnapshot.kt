package com.yenot.atm01.core.domain.datasource

import com.yenot.atm01.core.model.Aircraft
import java.time.Instant

data class AircraftSnapshot(
    val sourceId: String,
    val query: AircraftQuery,
    val aircraft: List<Aircraft>,
    val receivedAt: Instant,
    val provider: String? = null,
    val generated: Instant? = null,
    val httpDate: Instant? = null
) {
    init {
        require(sourceId.isNotBlank())
        require(aircraft.all { it.sourceId == sourceId })
    }

    val aircraftCount: Int
        get() = aircraft.size

    val isEmpty: Boolean
        get() = aircraft.isEmpty()
}
