package com.yenot.atm01.core.domain.datasource

import java.time.Instant

enum class DataSourceErrorType {
    NETWORK,
    TIMEOUT,
    RATE_LIMIT,
    AUTHENTICATION,
    SERVER,
    INVALID_RESPONSE,
    UNSUPPORTED_QUERY,
    UNKNOWN
}

data class DataSourceError(
    val type: DataSourceErrorType,
    val message: String? = null,
    val httpStatusCode: Int? = null,
    val occurredAt: Instant,
    val retryAfter: Instant? = null
) {
    init {
        require(
            httpStatusCode == null ||
                httpStatusCode in 100..599
        )
        require(
            retryAfter == null ||
                !retryAfter.isBefore(occurredAt)
        )
    }
}
