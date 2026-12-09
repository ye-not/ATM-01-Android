package com.yenot.atm01.core.domain.datasource

enum class DataSourceType {
    LIVE,
    SIMULATOR,
    REPLAY
}

data class DataSourceInfo(
    val id: String,
    val displayName: String,
    val type: DataSourceType,
    val requiresInternet: Boolean
) {
    init {
        require(id.isNotBlank())
        require(displayName.isNotBlank())
    }
}
