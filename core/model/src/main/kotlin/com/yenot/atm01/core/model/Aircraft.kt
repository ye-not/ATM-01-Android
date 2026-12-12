package com.yenot.atm01.core.model

import java.time.Instant

data class Aircraft(
    val identity: AircraftIdentity,
    val position: AircraftPosition? = null,
    val motion: AircraftMotion = AircraftMotion(),
    val flight: AircraftFlight = AircraftFlight(),
    val squawk: String? = null,
    val emergency: String? = null,
    val sourceId: String,
    val lastSeenAt: Instant? = null,
    val receivedAt: Instant,
    /** Original provider inside a composite source. */
    val providerId: String? = null,
    val nonIcao: Boolean? = null,
    val adsb: Boolean? = null,
    val mlat: Boolean? = null
) {
    init {
        require(sourceId.isNotBlank())
        require(providerId == null || providerId.isNotBlank())
        require(
            squawk == null ||
                squawk.matches(Regex("[0-7]{4}"))
        )
    }
}
