package com.yenot.atm01.ui.main

import androidx.annotation.StringRes
import com.yenot.atm01.R
import com.yenot.atm01.core.domain.datasource.DataSourceState
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class IndicatorTone { ACTIVE, CAUTION, WARNING, INACTIVE }

internal enum class IndicatorStatus(@get:StringRes val label: Int, val tone: IndicatorTone) {
    UNKNOWN(R.string.status_unknown, IndicatorTone.INACTIVE),
    STANDBY(R.string.status_standby, IndicatorTone.INACTIVE),
    IDLE(R.string.status_idle, IndicatorTone.INACTIVE),
    CONNECTING(R.string.status_connecting, IndicatorTone.CAUTION),
    CONNECTED(R.string.status_connected, IndicatorTone.ACTIVE),
    UNVALIDATED(R.string.status_unvalidated, IndicatorTone.CAUTION),
    OFFLINE(R.string.status_offline, IndicatorTone.WARNING),
    DISCONNECTED(R.string.status_disconnected, IndicatorTone.INACTIVE),
    ACTIVE(R.string.status_active, IndicatorTone.ACTIVE),
    DEGRADED(R.string.status_degraded, IndicatorTone.CAUTION),
    UNAVAILABLE(R.string.status_unavailable, IndicatorTone.WARNING)
}

internal data class SystemIndicators(
    val net: IndicatorStatus,
    val hardware: IndicatorStatus,
    val source: IndicatorStatus,
    val sourceName: String?
) {
    val header: IndicatorStatus
        get() = when (source) {
            IndicatorStatus.UNKNOWN, IndicatorStatus.IDLE -> IndicatorStatus.STANDBY
            else -> source
        }
}

internal fun SystemUiState.toIndicators(): SystemIndicators = SystemIndicators(
    net = if (internet == ConnectionState.CONNECTED && internetValidated == false) {
        IndicatorStatus.UNVALIDATED
    } else internet.toIndicator(IndicatorStatus.OFFLINE),
    hardware = hardware.toIndicator(IndicatorStatus.DISCONNECTED),
    source = when (sourceStatus?.state) {
        null -> IndicatorStatus.UNKNOWN
        DataSourceState.IDLE -> IndicatorStatus.IDLE
        DataSourceState.CONNECTING -> IndicatorStatus.CONNECTING
        DataSourceState.ACTIVE -> IndicatorStatus.ACTIVE
        DataSourceState.DEGRADED -> IndicatorStatus.DEGRADED
        DataSourceState.UNAVAILABLE -> IndicatorStatus.UNAVAILABLE
    },
    sourceName = sourceName?.trim()?.takeIf { it.isNotEmpty() }
)

private fun ConnectionState.toIndicator(disconnectedStatus: IndicatorStatus): IndicatorStatus = when (this) {
    ConnectionState.UNKNOWN -> IndicatorStatus.UNKNOWN
    ConnectionState.CONNECTING -> IndicatorStatus.CONNECTING
    ConnectionState.CONNECTED -> IndicatorStatus.CONNECTED
    ConnectionState.DISCONNECTED -> disconnectedStatus
}

private val utcClockFormatter = DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'", Locale.ROOT)
    .withZone(ZoneOffset.UTC)

internal fun formatUtcClock(instant: Instant): String = utcClockFormatter.format(instant)
