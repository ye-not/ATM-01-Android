package com.yenot.atm01.core.domain.datasource

sealed interface DataSourceEvent {

    data class Snapshot(
        val data: AircraftSnapshot
    ) : DataSourceEvent

    data class Failure(
        val sourceId: String,
        val error: DataSourceError
    ) : DataSourceEvent {
        init {
            require(sourceId.isNotBlank())
        }
    }
}
