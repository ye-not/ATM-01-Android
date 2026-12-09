package com.yenot.atm01.core.domain.datasource

import java.time.Instant

enum class DataSourceState {
    IDLE,
    CONNECTING,
    ACTIVE,
    DEGRADED,
    UNAVAILABLE
}

data class DataSourceStatus(
    val sourceId: String,
    val state: DataSourceState = DataSourceState.IDLE,
    val lastAttemptAt: Instant? = null,
    val lastSuccessAt: Instant? = null,
    val lastError: DataSourceError? = null,
    val consecutiveFailures: Int = 0,
    val lastResponseTimeMillis: Long? = null
) {
    init {
        require(sourceId.isNotBlank())
        require(consecutiveFailures >= 0)
        require(
            lastResponseTimeMillis == null ||
                lastResponseTimeMillis >= 0
        )
    }
}
