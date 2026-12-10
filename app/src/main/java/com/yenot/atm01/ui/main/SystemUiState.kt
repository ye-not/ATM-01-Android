package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.data.diagnostics.NetworkDiagnostics

enum class ConnectionState {
    UNKNOWN,
    CONNECTING,
    CONNECTED,
    DISCONNECTED
}

internal fun SystemUiState.withNetwork(network: NetworkDiagnostics): SystemUiState = copy(
    internet = when (network.connected) {
        null -> ConnectionState.UNKNOWN
        false -> ConnectionState.DISCONNECTED
        true -> if (network.validated == null) ConnectionState.CONNECTING else ConnectionState.CONNECTED
    },
    internetValidated = network.validated
)

data class SystemUiState(
    val internet: ConnectionState = ConnectionState.UNKNOWN,
    val hardware: ConnectionState = ConnectionState.UNKNOWN,
    val sourceName: String? = null,
    val sourceStatus: DataSourceStatus? = null,
    val brightnessPercent: Int? = null,
    val internetValidated: Boolean? = null
) {
    init {
        require(
            brightnessPercent == null ||
                brightnessPercent in 0..100
        )
    }
}
