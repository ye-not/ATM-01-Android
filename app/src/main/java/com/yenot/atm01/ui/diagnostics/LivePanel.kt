package com.yenot.atm01.ui.diagnostics

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.designsystem.theme.AtmTypography
import com.yenot.atm01.core.domain.datasource.LiveDiagnostics
import com.yenot.atm01.core.domain.datasource.ProviderStats
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.yenot.atm01.data.live.*

private val utc = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC)
private fun Instant?.stamp() = this?.let(utc::format) ?: "—"

@Composable
internal fun LivePanel(live: LiveDiagnostics, synthetic: Boolean = false, config: ProviderSetting? = null) {
    val color = when {
        live.enabled == 0 -> AtmColors.TextSecondary
        live.working == live.enabled -> AtmColors.Active
        else -> AtmColors.Caution
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val title = if (synthetic) "LIVE · TEST DATA" else "LIVE"
        val status = if (!synthetic && live.enabled > 0 && config?.pause != null && live.working == 0) "PAUSED" else live.state.name
        Text("$title / $status    IN SESSION ${live.enabled}    WORKING ${live.working}    TARGETS ${live.targets}",
            style = AtmTypography.InstrumentTitle, color = color)
        for ((id,response) in live.responses) {
            Text("$id · normalized ${response.received} · accepted ${response.accepted} · stale ${response.stale} · future ${response.future} · duplicate ${response.duplicates} · missing ${response.missing} · other ${response.other}",
                color = AtmColors.TextSecondary, style = AtmTypography.Status)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth >= 810.dp) 3 else if (maxWidth >= 540.dp) 2 else 1
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (line in live.providers.chunked(columns)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (provider in line) ProviderCard(provider, Modifier.weight(1f), config?.takeUnless { synthetic }?.let { root -> if (root.name == provider.name) root else root.channels.find { it.name == provider.name } })
                    }
                }
            }
        }
        Text("UTC   /   REQUEST RADIUS ONLY   ·   RECEIVER COVERAGE UNKNOWN",
            color = AtmColors.TextSecondary, style = AtmTypography.InstrumentLabel)
    }
}

@Composable
private fun ProviderCard(p: ProviderStats, modifier: Modifier, config: ProviderSetting?) {
    val (label, color) = when {
        config?.pause != null -> "PAUSED" to AtmColors.Caution
        !p.enabled && config?.enabled == true -> "READY" to AtmColors.Active
        !p.enabled -> "OFF" to AtmColors.TextInactive
        p.busy -> "REQUESTING" to AtmColors.Caution
        p.streak > 0 && p.httpCode == 429 -> "RATE LIMITED" to AtmColors.Caution
        p.streak > 0 -> "RETRY" to AtmColors.Warning
        p.working -> "ACTIVE" to AtmColors.Active
        else -> "WAITING" to AtmColors.TextSecondary
    }
    Column(modifier.background(AtmColors.Panel).border(1.dp, AtmColors.Border).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(p.name, color = AtmColors.TextPrimary, style = AtmTypography.InstrumentTitle)
            Text(label, color = color, style = AtmTypography.InstrumentTitle)
        }
        if (config != null) {
            Metric("Key", if (!config.keyRequired) "PUBLIC" else if (config.hasKey) "SAVED" else "NONE")
            Metric("Authorization", if (config.hasKey) config.auth else "—")
            Metric("Configured", "${if (config.enabled) "ON" else "OFF"} · ${config.seconds} s")
            if (config.name == "ADS-B.fi") Metric("Local today", "${config.used} · 1/s max")
            else Metric("Local attempts / limit", "${config.used} / ${config.limit}")
            config.pause?.let { Text(it, color = AtmColors.Caution, style = AtmTypography.Status) }
        }
        if (!p.enabled) return@Column
        Metric("Last request", p.attempted.stamp())
        Metric("Last success", p.succeeded.stamp())
        Metric("Duration", p.durationMs?.let { "$it ms" } ?: "—")
        Metric("Aircraft", p.count?.toString() ?: "—")
        Metric("Success / failed", "${p.successes} / ${p.failures}")
        Metric("Error streak", p.streak.toString())
        Metric("Last error", p.httpCode?.let { "HTTP $it" } ?: p.error?.name ?: "—")
        Metric("Interval", String.format(Locale.ROOT, "%.1f s", p.intervalMs / 1000.0))
        Metric("Next attempt", if (config?.pause != null) "—" else p.next.stamp())
        p.requested?.let { Metric("CENTER", String.format(Locale.ROOT,"%.4f %.4f",it.latitude,it.longitude)) }
        Metric("Radius", p.requested?.let {
            String.format(Locale.ROOT, "%.1f NM", it.radiusMeters / 1852) + if (p.partial) " · PARTIAL" else ""
        } ?: "—", p.partial)
    }
}

@Composable
private fun Metric(label: String, value: String, caution: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = AtmColors.TextSecondary, style = AtmTypography.Status)
        Text(value, color = if (caution) AtmColors.Caution else AtmColors.TextPrimary, style = AtmTypography.Status)
    }
}
