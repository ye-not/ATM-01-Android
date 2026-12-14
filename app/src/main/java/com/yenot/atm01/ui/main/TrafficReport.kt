package com.yenot.atm01.ui.main

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.domain.control.ControlCommand.Radar
import com.yenot.atm01.core.domain.datasource.LiveDiagnostics
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.tracking.*
import java.time.*
import java.time.temporal.ChronoUnit

internal data class FrameReport(val time: Instant, val rows: Map<TrackKey,String>)

@Composable internal fun TrafficReport(live: LiveDiagnostics, radar: RadarUiState, close: () -> Unit) {
    val desk = LocalEventDesk.current ?: return
    val send = LocalEventActions.current ?: return
    val frame by desk.frame.collectAsState()
    val now by produceState(Instant.now()) {
        while (true) { value = Instant.now(); kotlinx.coroutines.delay(1000) }
    }
    val tracks = radar.airspace.targets
    val sampled = remember(tracks) { Instant.now().truncatedTo(ChronoUnit.SECONDS) }
    var show by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((provider,r) in live.responses) {
            Text("RESPONSE · $provider · ${r.at.truncatedTo(ChronoUnit.SECONDS)}    RECEIVED ${r.received}    ACCEPTED ${r.accepted}")
            Text("REJECTED STALE ${r.stale}   REJECTED FUTURE ${r.future}   DUPLICATES ${r.duplicates}   MISSING POSITION ${r.missing}   OTHER ${r.other}")
            if (r.generated != null || r.server != null)
                Text("PAYLOAD UTC ${r.generated ?: "—"}    HTTP DATE ${r.server ?: "—"}",color = AtmColors.TextSecondary)
            if (r.clockError) Text("CLOCK SYNC ERROR · check device UTC against HTTP Date",color = AtmColors.Warning)
            else if (r.generated?.isBefore(r.at.minusSeconds(120)) == true) Text("OLD PROVIDER DATA",color = AtmColors.Caution)
        }
        Text("TRACKER · $sampled   " + TrackState.entries.joinToString("   ") { state ->
            "$state " + tracks.values.count { it.state == state }
        })
        val last = frame
        if (last == null) Text("FRAME · return to radar to sample")
        else {
            val rows = last.rows.values
            Text("FRAME · ${last.time.truncatedTo(ChronoUnit.SECONDS)}   FILTERED ${rows.count { it == "FILTERED" }}   OUTSIDE VIEW ${rows.count { it == "OUTSIDE VIEW" }}   MISSING ${rows.count { it == "MISSING POSITION" }}")
            Text("VISIBLE ${rows.count { it.startsWith("VISIBLE") }}    VISIBLE TAGS ${rows.count { it == "VISIBLE TAG" }}")
        }
        OutlinedButton(onClick = { show = !show }) { Text("RETAINED AIRCRAFT · ${tracks.size}") }
        if (show) LazyColumn(Modifier.fillMaxWidth().height(220.dp)) {
            items(tracks.entries.toList(), key = { it.key.toString() }) { (key,track) ->
                val ac = track.aircraftForDisplay()
                val p = ac.position
                val distance = p?.let { (SphericalGeodesy.inverse(radar.navigation.reference,it.coordinates).distanceMeters/1852).toInt() }
                fun age(at: Instant?) = at?.let { Duration.between(it,now).seconds.toString()+"s" } ?: "—"
                Row(Modifier.fillMaxWidth()) {
                    Text("${ac.flight.callsign ?: "—"}  ${ac.identity.registration ?: "—"}  ${ac.identity.aircraftType ?: "—"}  ${distance ?: "—"} NM   POS ${age(p?.updatedAt)}   CONTACT ${age(ac.lastSeenAt)}   ${track.state}   ${last?.rows?.get(key) ?: "NO FRAME"}",Modifier.weight(1f))
                    TextButton(onClick = {
                        desk.current.value?.let { send(Radar.SelectEventTrack(it.session,key)); close() }
                    },enabled = p != null && track.state != TrackState.LOST) { Text("SELECT + FOLLOW") }
                }
            }
        }
    }
}
