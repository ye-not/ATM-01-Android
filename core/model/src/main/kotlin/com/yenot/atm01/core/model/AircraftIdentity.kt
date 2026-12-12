package com.yenot.atm01.core.model

data class AircraftIdentity(
    val id: String,
    /** Verified ICAO address only. Provider-local and non-ICAO addresses belong in id. */
    val icao24: String? = null,
    val registration: String? = null,
    val aircraftType: String? = null,
    val operator: String? = null,
    val category: String? = null
) {
    init {
        require(id.isNotBlank())
        require(
            icao24 == null ||
                icao24.matches(Regex("[0-9a-fA-F]{6}"))
        )
    }
}
