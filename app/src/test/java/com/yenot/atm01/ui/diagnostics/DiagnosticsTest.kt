package com.yenot.atm01.ui.diagnostics

import com.yenot.atm01.core.domain.datasource.DataSourceError
import com.yenot.atm01.core.domain.datasource.DataSourceErrorType
import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.data.diagnostics.NetworkDiagnostics
import com.yenot.atm01.ui.main.IndicatorStatus
import com.yenot.atm01.ui.main.SystemUiState
import com.yenot.atm01.ui.main.toIndicators
import com.yenot.atm01.ui.main.withNetwork
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DiagnosticsTest {
    @Test
    fun netIndicatorDistinguishesLinkFromAndroidValidationAndDoesNotActivateSource() {
        val system = SystemUiState()
        val samples = listOf(
            NetworkDiagnostics() to IndicatorStatus.UNKNOWN,
            NetworkDiagnostics(connected = false, validated = false) to IndicatorStatus.OFFLINE,
            NetworkDiagnostics(connected = true) to IndicatorStatus.CONNECTING,
            NetworkDiagnostics(true, "WI-FI", false) to IndicatorStatus.UNVALIDATED,
            NetworkDiagnostics(true, "WI-FI", true) to IndicatorStatus.CONNECTED
        )
        for ((network, expected) in samples) {
            val indicators = system.withNetwork(network).toIndicators()
            assertEquals(expected, indicators.net)
            assertEquals(IndicatorStatus.STANDBY, indicators.header)
        }
    }

    @Test
    fun settingsHealthDistinguishesTemporaryDefaultsLastKnownAndRecovery() {
        val temporary = SettingsReadHealth.LOADING.afterRead(false)
        assertEquals("DEFAULTS IN USE", settingsDiagnostics(temporary).toMap()["Temporary configuration"])
        val recovered = temporary.afterRead(true)
        assertEquals("RECOVERED", settingsDiagnostics(recovered).toMap()["Read recovery"])
        val laterFailure = recovered.afterRead(false)
        assertEquals(SettingsReadHealth.RETRYING_WITH_LAST_KNOWN, laterFailure)
        assertEquals("NO", settingsDiagnostics(laterFailure).toMap()["Temporary configuration"])
        assertEquals(SettingsReadHealth.READY, SettingsReadHealth.LOADING.afterRead(true))
    }

    @Test
    fun sourceDiagnosticSuppressesRawErrorsAndDoesNotInventValues() {
        val missing = sourceDiagnostics(SystemUiState()).toMap()
        assertEquals("NOT CONFIGURED", missing["Current source"])
        assertEquals("—", missing["Consecutive errors"])
        val status = DataSourceStatus(
            sourceId = "internal-source-id",
            state = DataSourceState.DEGRADED,
            lastSuccessAt = Instant.EPOCH,
            lastError = DataSourceError(DataSourceErrorType.AUTHENTICATION, "credential in raw error", occurredAt = Instant.EPOCH),
            consecutiveFailures = 2,
            lastResponseTimeMillis = 35
        )
        val report = sourceDiagnostics(SystemUiState(sourceName = "Receiver", sourceStatus = status)).toMap()
        assertEquals("AUTHENTICATION · 1970-01-01T00:00:00Z", report["Last error"])
        assertEquals("2", report["Consecutive errors"])
        assertEquals("35 ms", report["Response time"])
        assertFalse(report.values.any { "credential" in it || "internal-source-id" in it })
        assertEquals("25:01:02", formatUptime(90_062_000))
    }
}
