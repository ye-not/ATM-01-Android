package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.datasource.DataSourceStatus

enum class ConnectionState {
    UNKNOWN,
    CONNECTING,
    CONNECTED,
    DISCONNECTED
}

data class SystemUiState(
    val internet: ConnectionState = ConnectionState.UNKNOWN,
    val hardware: ConnectionState = ConnectionState.UNKNOWN,
    val sourceName: String? = null,
    val sourceStatus: DataSourceStatus? = null,
    val brightnessPercent: Int? = null
) {
    init {
        require(
            brightnessPercent == null ||
                brightnessPercent in 0..100
        )
    }
}
