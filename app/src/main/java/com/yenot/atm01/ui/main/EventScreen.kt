package com.yenot.atm01.ui.main

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.domain.control.*
import com.yenot.atm01.core.domain.control.ControlCommand.Radar
import com.yenot.atm01.core.domain.events.*
import com.yenot.atm01.core.domain.settings.*
import com.yenot.atm01.data.EventDesk
import com.yenot.atm01.data.Record
import com.yenot.atm01.data.Sample
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val LocalEventActions = staticCompositionLocalOf<((Radar) -> Unit)?> { null }
internal val LocalEventDesk = staticCompositionLocalOf<EventDesk?> { null }

@Composable internal fun EventHost(vm: MainScreenViewModel, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val send = remember(vm) {
        { command: Radar ->
            scope.launch { vm.dispatch(CommandRequest(command, InputOrigin.TOUCHSCREEN, Instant.now())) }
            Unit
        }
    }
    CompositionLocalProvider(LocalEventActions provides send, LocalEventDesk provides vm.events, content = content)
}

@Composable internal fun EventButton(label: String) {
    val desk = LocalEventDesk.current ?: return
    val send = LocalEventActions.current ?: return
    val alert = if (label == "EVENTS") desk.banner.collectAsState().value else null
    if (label == "EVENTS") {
        val seen by desk.seen.collectAsState()
        val live = desk.live.collectAsState().value.filter { (seen[it.id] ?: -1) < it.revision }.distinctBy { it.id }.size
        val counts by desk.counts.collectAsState()
        val synthetic = counts.values.sum()
        if (live + synthetic > 0) Text("NEW · LIVE $live · SIM/RPL $synthetic",color = AtmColors.Caution, style = com.yenot.atm01.core.designsystem.theme.AtmTypography.InstrumentLabel)
    }
    val fault = desk.fault.collectAsState().value
    TextButton(onClick = { send(Radar.Events(label)) },contentPadding = PaddingValues(horizontal = 6.dp)) {
        Text(when {
            alert != null -> "EVENTS · ${alert.reason.take(16)} ${alert.aircraft?.flight?.callsign.orEmpty()}"
            fault.isNotBlank() -> "$label !"
            else -> label
        },color = when (alert?.topic) {
            Topic.EMERGENCY -> Color(0xFFFF4545)
            Topic.SPECIAL,Topic.WATCHLIST -> Color(0xFFFFD740)
            else -> AtmColors.Primary
        },maxLines = 1)
    }
}

private fun utc(ms: Long) = Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString()
private fun Entry.record() = Record(id,session,mode.name,source,track,topic.name,reason,status,
    start.toEpochMilli(),updated.toEpochMilli(),listOfNotNull(aircraft?.flight?.callsign,
        aircraft?.identity?.registration,aircraft?.identity?.aircraftType).joinToString(" "),
    aircraft?.position?.barometricAltitudeMeters,aircraft?.position?.geometricAltitudeMeters,revision)

@Composable internal fun EventScreen(desk: EventDesk, initial: String, radar: RadarUiState,
                                    settings: InstrumentSettings, modifier: Modifier) {
    val send = LocalEventActions.current ?: return
    val tab = remember { mutableStateOf(if (initial == "RULES") "WATCHLIST" else initial) }
    val owner by desk.current.collectAsState()
    val options by desk.options.collectAsState()
    val error by desk.fault.collectAsState()
    val target = remember { radar.selectedAircraft.takeIf { initial in listOf("SPECIAL","WATCHLIST") } }
    val key = remember { radar.selectedTrackKey?.recordKey() }
    val session = remember { desk.current.value?.session }
    BackHandler { send(Radar.Events(null)) }
    Column(modifier.background(AtmColors.Background).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (name in listOf("EVENTS","HISTORY","SPECIAL","WATCHLIST","SOUND")) {
                TextButton(onClick = { tab.value = name }) {
                    Text(name,color = if (tab.value == name) AtmColors.Primary else AtmColors.TextSecondary)
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { send(Radar.Events(null)) }) { Text("CLOSE") }
        }
        Text("GLOBAL EMERGENCY · UNAVAILABLE — no approved feed     /     LIVE · memory only     /     SIM + REPLAY · synthetic",
            color = AtmColors.Caution)
        if (error.isNotBlank()) Text(error,color = AtmColors.Warning)
        when (tab.value) {
            "EVENTS" -> Events(desk,settings,key,radar,owner?.session,send)
            "HISTORY" -> if (owner?.persistent == true && session != null && key != null)
                History(desk,session,key,settings,owner?.mode?.name.orEmpty()) else Text("Select a SIM or REPLAY aircraft. LIVE storage unavailable.")
            else -> options?.let { Rules(tab.value,it,target,send) } ?: Text("Reading settings…")
        }
    }
}

@Composable private fun Events(desk: EventDesk, settings: InstrumentSettings, key: String?,
                               radar: RadarUiState, session: String?, send: (Radar) -> Unit) {
    val storageError by desk.fault.collectAsState()
    var topic by remember { mutableStateOf<Topic?>(null) }
    var period by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Record?>(null) }
    var one by remember { mutableStateOf(false) }
    var total by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf(emptyList<Record>()) }
    var page by remember(topic,period,one) { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf("SIMULATOR") }
    val modes = listOf("SIMULATOR","REPLAY","LIVE")
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Clear all periods · ${topic?.name ?: "ALL"}?") },
        text = { TextButton(onClick = { mode = modes[(modes.indexOf(mode)+1)%3] }) {
            Text("MODE · $mode · events only, keep tracks")
        } },
        confirmButton = { TextButton(onClick = {
            desk.clear(mode,topic); selected = null; confirm = false; page = 0
        }) { Text("CLEAR $mode") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("CANCEL") } })
    var more by remember { mutableStateOf(false) }
    LaunchedEffect(topic,period,one,page) {
        while (true) {
            val now = Instant.now()
            val since = when (period) {
                1 -> now.truncatedTo(ChronoUnit.DAYS)
                2 -> now.minus(7,ChronoUnit.DAYS)
                3 -> now.minus(90,ChronoUnit.DAYS)
                else -> now.minus(1,ChronoUnit.DAYS)
            }
            val saved = desk.rows(since.toEpochMilli(),topic,key.takeIf { one },page*200)
            val active = desk.live.value.filter { (topic == null || it.topic == topic) &&
                (!one || key == it.track) && it.updated >= since }.map { it.record().copy(unread = (desk.seen.value[it.id] ?: -1) < it.revision) }
            more = saved.second.size > 200
            rows = (if (page == 0) active else emptyList()) + saved.second.take(200)
            selected = selected?.let { old -> rows.firstOrNull { it.id == old.id && it.revision == old.revision } }
            total = active.distinctBy { it.id }.size + saved.first
            delay(1500)
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        for (t in listOf(null) + Topic.entries) TextButton(onClick = { topic = t; selected = null }) {
            Text(t?.let { "· " + it.name } ?: "ALL",color = if (topic == t) AtmColors.Primary else AtmColors.TextSecondary)
        }
        if (key != null) TextButton(onClick = { one = !one; selected = null }) { Text(if (one) "ONE AC" else "ALL AC") }
        listOf("24 H","TODAY UTC","7 DAYS","90 D").forEachIndexed { index, text ->
            TextButton(onClick = { period = index; selected = null }) {
                Text(text,color = if (period == index) AtmColors.Primary else AtmColors.TextSecondary)
            }
        }
    }
    Row {
        TextButton(onClick = { confirm = true }) { Text("CLEAR HISTORY") }
        Text("$total episodes · page ${page+1} · period by save time · scenario times UTC")
        if (page > 0) TextButton(onClick = { page--; selected = null }) { Text("NEWER EVENTS") }
        if (more) TextButton(onClick = { page++; selected = null }) { Text("OLDER EVENTS") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        LazyColumn(Modifier.weight(1f)) {
            if (rows.isEmpty()) item { Text(if (storageError.isBlank()) "No matching events" else "Archive unavailable or incomplete") }
            items(rows) { r ->
                Column(Modifier.fillMaxWidth().clickable { selected = r; desk.mark(r) }.padding(9.dp)) {
                    Text("${r.category}   ${r.reason}   ${r.label}", color = when (r.category) {
                        "EMERGENCY" -> AtmColors.Warning
                        "SYSTEM" -> AtmColors.TextSecondary
                        else -> AtmColors.Caution
                    })
                    Text((if (r.unread) "NEW · " else "") + "${r.mode}   ${utc(r.updated)}   ${r.status}")
                    HorizontalDivider()
                }
            }
        }
        val pick = selected
        if (pick != null) {
            val r = pick
            Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${r.mode} · ${r.source} · ${r.status}",color = AtmColors.Primary)
                Text("${r.track}   ${r.label}   ${r.reason}")
                Text("${utc(r.start)} — ${utc(r.updated)}")
                Text(eventHeight(r.baro,r.geo,settings.altitudeUnit))
                if (r.status == "ACTIVE" && session == r.session) {
                    radar.airspace.targets.keys.singleOrNull { it.recordKey() == r.track }?.let { track ->
                        TextButton(onClick = { send(Radar.SelectEventTrack(r.session,track)) }) {
                            Text("SELECT + FOLLOW")
                        }
                    }
                }
                if (r.track.isNotEmpty() && r.mode != "LIVE") History(desk,r.session,r.track,settings,r.mode)
            }
        }
    }
}

@Composable private fun History(desk: EventDesk, session: String, key: String, settings: InstrumentSettings, mode: String) {
    var span by remember(session,key) { mutableLongStateOf(Long.MAX_VALUE) }
    var before by remember(session,key,span) { mutableLongStateOf(Long.MAX_VALUE) }
    var showing by remember(session,key,span,before) { mutableStateOf<List<Sample>?>(null) }
    val batch by produceState<List<Sample>>(emptyList(),session,key,span,before) {
        while (true) {
            value = desk.points(session,key,before,span)
            delay(2500)
        }
    }
    val samples = batch.take(500)
    val gap = historyGap(samples,mode)
    Text("HISTORY · $key · UTC · ${mode} · gap > ${gap} ms",color = AtmColors.Primary)
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        for ((label,time) in listOf("1 MIN" to 60000L,"15 MIN" to 900000L,"1 H" to 3600000L,"ALL" to Long.MAX_VALUE)) {
            TextButton(onClick = { span = time }) {
                Text(label,color = if (span == time) AtmColors.Primary else AtmColors.TextSecondary)
            }
        }
        TextButton(onClick = { showing = samples },enabled = samples.isNotEmpty()) { Text("PLOT") }
        if (batch.size > 500) TextButton(onClick = { before = samples.last().time }) { Text("OLDER") }
        if (before != Long.MAX_VALUE) TextButton(onClick = { before = Long.MAX_VALUE }) { Text("LATEST") }
    }
    showing?.let { HistoryRadar(it,key,settings.altitudeUnit,historyGap(it,mode)) { showing = null } }
    LazyColumn {
        if (samples.isEmpty()) item { Text("No retained observations") }
        items(samples.size) { i ->
            val p = samples[i]
            if (i > 0 && samples[i-1].time-p.time > gap) Text("— GAP —",color = AtmColors.Caution)
            Text("${utc(p.time)}   %.5f, %.5f   ".format(java.util.Locale.ROOT,p.lat,p.lon) +
                eventHeight(p.baro,p.geo,settings.altitudeUnit))
        }
    }
}

private fun eventHeight(baro: Double?, geo: Double?, unit: AltitudeUnit): String {
    return com.yenot.atm01.core.domain.units.height(baro,geo,unit)?.display() ?: "---"
}

@Composable internal fun Rules(tab: String, options: EventOptions, target: com.yenot.atm01.core.model.Aircraft?,
                              send: (Radar) -> Unit, draft: Boolean = false) {
    fun save(value: EventOptions) = send(Radar.EventPreferences(value))
    if (tab == "SOUND") {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(if (draft) "APPLY to save · SYSTEM silent" else "Save on toggle · system information is silent · LIVE enabled by category")
            for (topic in Topic.entries.filterNot { it == Topic.SYSTEM }) {
                TextButton(onClick = { save(options.copy(audible = if (topic in options.audible)
                    options.audible - topic else options.audible + topic)) }) {
                    Text("$topic · " + if (topic in options.audible) "ON" else "OFF")
                }
            }
            TextButton(onClick = { save(options.copy(simulatorSound = !options.simulatorSound)) }) {
                Text("SIM SOUND · " + if (options.simulatorSound) "ON" else "OFF")
            }
            TextButton(onClick = { save(options.copy(replaySound = !options.replaySound)) }) {
                Text("REPLAY SOUND · " + if (options.replaySound) "ON" else "OFF")
            }
        }
        return
    }
    val special = tab == "SPECIAL"
    var edit by remember(tab,options) { mutableStateOf<Rule?>(null) }
    var field by remember(tab,edit) { mutableStateOf(edit?.field ?: if (special) MatchField.TYPE else MatchField.CALLSIGN) }
    var name by remember(tab,edit) { mutableStateOf(edit?.name.orEmpty()) }
    var group by remember(tab,edit) { mutableStateOf(edit?.group ?: Rule.groups.first()) }
    var reset by remember(tab) { mutableStateOf(false) }
    var raw by remember(tab,edit,field) {
        mutableStateOf(edit?.values?.joinToString(",") ?: when (field) {
            MatchField.ICAO24 -> target?.identity?.icao24.takeUnless { target?.nonIcao == true }
            MatchField.REGISTRATION -> target?.identity?.registration
            MatchField.TYPE -> target?.identity?.aircraftType
            MatchField.CALLSIGN -> target?.flight?.callsign
        }.orEmpty())
    }
    val codes = raw.split(",").map { it.trim().uppercase() }
    val rule = Rule(field,codes.toSet(),name.trim().ifBlank { codes.first() },
        group.takeIf { special },edit?.enabled ?: true)
    val next = options.copy(rules = (options.rules - listOfNotNull(edit).toSet()) + rule)
    val valid = codes.size == rule.values.size && (special || codes.size == 1) && next.valid()
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (edit == null) "ADD $tab" else "EDIT $tab", color = AtmColors.Primary)
            if (special) {
                Text("Factory · 10 families · Mictronics · ODC-By 1.0")
                if (codes.any { code -> code.isNotBlank() && types.none { code in it.codes } })
                    Text("Unknown type · verify designator before saving",color = AtmColors.Caution)
                OutlinedButton(onClick = { group = Rule.groups[(Rule.groups.indexOf(group)+1)%Rule.groups.size] }) {
                    Text("Category · $group")
                }
            } else Row {
                for (f in MatchField.entries) TextButton(onClick = { field = f }) {
                    Text(f.name,color = if (f == field) AtmColors.Primary else AtmColors.TextSecondary)
                }
            }
            OutlinedTextField(raw,{ raw = it.take(128) },label = { Text(if (special) "Exact types, comma separated" else "Exact ${field.name}") },singleLine = true)
            OutlinedTextField(name,{ name = it.take(48) },label = { Text("Display name") },singleLine = true)
            if (!valid) Text("Enter a valid unique value",color = AtmColors.Caution)
            Row {
                Button(enabled = valid,onClick = { save(next) }) { Text(if (draft) "ADD TO DRAFT" else "SAVE RULE") }
                if (edit != null) TextButton(onClick = { edit = null }) { Text("CANCEL") }
            }
            if (special) OutlinedButton(onClick = { reset = true }) { Text("RESTORE FACTORY LIST") }
        }
        var query by remember(tab) { mutableStateOf("") }
        var activeOnly by remember(tab) { mutableStateOf(false) }
        var byGroup by remember(tab) { mutableStateOf(false) }
        val enabled = options.rules.filter { it.topic == Topic.SPECIAL && it.enabled }.flatMap { it.values }.toSet()
        val catalog = if (special) remember(query,activeOnly,enabled,byGroup) { types.filter { it.matches(query) && (!activeOnly || it.codes.any(enabled::contains)) }
                    .sortedBy { if (byGroup) it.group else it.maker.ifEmpty { "~" } } } else emptyList()
        LazyColumn(Modifier.weight(1f)) {
            if (special) {
                item {
                    OutlinedTextField(query,{ query = it.take(64) },label = { Text("Maker / model / type") },singleLine = true)
                    Row {
                        TextButton(onClick = { activeOnly = !activeOnly }) { Text(if (activeOnly) "SELECTED" else "ALL TYPES") }
                        TextButton(onClick = { byGroup = !byGroup }) { Text(if (byGroup) "CATEGORY" else "MAKER") }
                    }
                }
                items(catalog, key = { it.id }) { family ->
                    val all = family.codes.all(enabled::contains)
                    TextButton(onClick = { save(options.select(family,family.codes,!all)) }) {
                        Text((if (all) "✓ " else "+ ") + family.maker + " " + family.model + " · " + family.group)
                    }
                    Row { for (code in family.codes) TextButton(onClick = {
                        save(options.select(family,setOf(code),code !in enabled))
                    }) { Text(if (code in enabled) "✓ $code" else code) } }
                }
                item { Text("CUSTOM / ACTIVE RULES") }
            }
            items(options.rules.filter { it.topic.name == tab && (!activeOnly || it.enabled) &&
                (it.name.contains(query,true) || it.values.any { code -> code.contains(query,true) }) }) { r ->
                Text("${r.name} · ${r.group ?: r.field.name} · ${r.values.joinToString()}")
                Row {
                    TextButton(onClick = { edit = r }) { Text("EDIT") }
                    TextButton(onClick = { save(options.copy(rules = options.rules.map {
                        if (r == it) r.copy(enabled = !r.enabled) else it
                    })) }) { Text(if (r.enabled) "DISABLE" else "ENABLE") }
                    TextButton(onClick = { save(options.copy(rules = options.rules - r)) }) { Text("DELETE") }
                }
                HorizontalDivider()
            }
        }
    }
    if (reset) AlertDialog(onDismissRequest = { reset = false },
        title = { Text("Replace SPECIAL list?") },
        text = { Text("All custom SPECIAL rules will be removed. Watchlist and recorded events are kept.") },
        confirmButton = { TextButton(onClick = {
            save(options.copy(rules = options.rules.filter { it.topic == Topic.WATCHLIST } + EventOptions.factory))
            reset = false
        }) { Text("RESTORE") } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("CANCEL") } })
}
