package com.yenot.atm01.core.domain.datasource

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Common contract for live, simulated and recorded
 * aircraft data sources.
 *
 * Only one active collector per source instance is
 * supported by this contract.
 *
 * Collecting the flow starts data acquisition.
 * Cancelling collection must stop data acquisition.
 *
 * Recoverable acquisition failures are emitted as
 * DataSourceEvent.Failure.
 *
 * Cancellation must propagate normally.
 */
interface AircraftDataSource {

    val info: DataSourceInfo

    val status: StateFlow<DataSourceStatus>

    fun observeAircraft(
        query: AircraftQuery
    ): Flow<DataSourceEvent>
}
