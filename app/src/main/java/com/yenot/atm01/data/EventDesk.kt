package com.yenot.atm01.data

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.datastore.preferences.core.*
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.events.*
import com.yenot.atm01.core.domain.tracking.*
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

private object EventPreferences {
    private val key = stringPreferencesKey("options")
    @Volatile private var instance: androidx.datastore.core.DataStore<Preferences>? = null
    @Synchronized private fun store(context: Context) = instance ?: PreferenceDataStoreFactory.create {
        context.noBackupFilesDir.resolve("alerts.preferences_pb")
    }.also { instance = it }

    suspend fun read(context: Context): EventOptions {
        val raw = store(context).data.first()[key] ?: return EventOptions()
        val obj = JSONObject(raw)
        val rows = obj.getJSONArray("rules")
        return EventOptions(List(rows.length()) { n ->
            val r = rows.getJSONObject(n)
            Rule(MatchField.valueOf(r.getString("field")), r.getString("values").split(",").toSet(),
                r.getString("name"),r.optString("group").ifEmpty { null },r.getBoolean("on"))
        }, Topic.entries.filter { obj.optBoolean(it.name) }.toSet(),obj.getBoolean("sim"),obj.getBoolean("replay"))
            .also { require(it.valid()) }
    }

    suspend fun write(context: Context, value: EventOptions) {
        require(value.valid())
        val rows = JSONArray()
        for (r in value.rules) rows.put(JSONObject().put("name", r.name).put("field",r.field.name)
            .put("values",r.values.joinToString(",")).put("on",r.enabled).put("group",r.group))
        val obj = JSONObject().put("rules",rows).put("sim",value.simulatorSound).put("replay",value.replaySound)
        value.audible.forEach { obj.put(it.name,true) }
        store(context).edit { it[key] = obj.toString() }
    }
}

internal class EventDesk(private val context: Context, private val scope: CoroutineScope,
                         private val confirmedRetention: StateFlow<Duration?>,
                         private val radar: () -> com.yenot.atm01.ui.main.RadarUiState) {
    val frame = MutableStateFlow<com.yenot.atm01.ui.main.FrameReport?>(null)
    val panel = MutableStateFlow<String?>(null)
    val options = MutableStateFlow<EventOptions?>(null)
    val fault = MutableStateFlow("")
    val banner = MutableStateFlow<Entry?>(null)
    val current = MutableStateFlow<Journal?>(null)
    val live = MutableStateFlow<List<Entry>>(emptyList())
    val counts = MutableStateFlow<Map<String,Int>>(emptyMap())
    val seen = MutableStateFlow<Map<String,Int>>(emptyMap())
    private val hidden = mutableSetOf<String>()

    fun mark(row: Record) {
        if (row.mode == "LIVE") {
            seen.update { it + (row.id to maxOf(row.revision,it[row.id] ?: -1)) }
        } else enqueue { db.read(row.id,row.revision); counts.value = db.unread() }
    }

    fun clear(mode: String, topic: Topic?) {
        if (mode == "LIVE") synchronized(this) {
            val remove = live.value.filter { topic == null || it.topic == topic }
            hidden += remove.filter { it.status == "ACTIVE" || it.status == "DATA_LOST" }.map { it.id }
            live.value = live.value - remove.toSet()
        } else enqueue { db.clear(mode,topic); counts.value = db.unread() }
    }

    private val db = EventStore(context.noBackupFilesDir)
    private val lock = Mutex()
    private val writes = Channel<() -> Unit>(16)
    private fun enqueue(action: () -> Unit) {
        if (!writes.trySend(action).isSuccess) incident("EVENT QUEUE FULL · GAP")
    }
    @Volatile var foreground = false
    private var scenarioHigh = Instant.MIN
    private var silentThrough = Instant.MIN
    private var last = Instant.EPOCH
    private var notice: Job? = null
    private val incidents = mutableSetOf<String>()

    @Synchronized private fun incident(reason: String) {
        fault.value = reason
        val owner = current.value ?: return
        if (!incidents.add(reason) || !owner.persistent) return
        val delta = owner.information(last,reason)
        writes.trySend { db.save(owner,delta,System.currentTimeMillis()); counts.value = db.unread() }
    }
    private suspend fun guarded(code: () -> Unit) {
        try { lock.withLock { code() } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { incident("EVENT STORAGE ERROR · DATA MAY BE INCOMPLETE") }
    }
    init {
        scope.launch(Dispatchers.IO) {
            try { options.value = EventPreferences.read(context) }
            catch (_: Exception) { fault.value = "EVENT SETTINGS UNAVAILABLE" }
            try {
                for (write in writes) guarded(write)
            } finally { withContext(NonCancellable) { lock.withLock { db.close() } } }
        }
        scope.launch(Dispatchers.IO) {
            confirmedRetention.collectLatest { duration ->
                if (duration == null) return@collectLatest
                while (isActive) {
                    guarded {
                        db.prune(System.currentTimeMillis(), confirmedRetention.value)
                        counts.value = db.unread()
                    }
                    delay(60000)
                }
            }
        }
    }

    suspend fun save(value: EventOptions): Boolean = withContext(Dispatchers.IO) {
        try {
            check(options.value != null)
            EventPreferences.write(context,value)
            options.value = value
            true
        } catch (_: Exception) { incident("RULES NOT SAVED"); false }
    }

    suspend fun rows(since: Long, topic: Topic?, track: String?, offset: Int = 0) = withContext(Dispatchers.IO) {
        var result = 0 to emptyList<Record>()
        guarded { result = db.list(since,topic,track,current.value?.session.orEmpty(),offset) }
        result
    }

    suspend fun points(session: String, track: String, before: Long, span: Long) = withContext(Dispatchers.IO) {
        var result = emptyList<Sample>()
        guarded {
            val cutoff = confirmedRetention.value?.let { System.currentTimeMillis() - it.toMillis() } ?: Long.MIN_VALUE
            result = db.history(session,track,cutoff,before,span)
        }
        result
    }

    @Synchronized fun bind(tracker: AircraftTracker, type: DataSourceType, restored: Boolean = false) {
        if (!restored) scenarioHigh = Instant.MIN
        silentThrough = if (restored) maxOf(scenarioHigh,tracker.motionTime().now) else Instant.MIN
        stop()
        val owner = Journal(type,requireNotNull(tracker.snapshots.value.status).sourceId)
        incidents.clear()
        current.value = owner
        last = tracker.motionTime().now
        var quiet = restored
        tracker.onPublished = { frame, now ->
            synchronized(this) {
                if (current.value === owner) {
                    last = now
                    val delta = owner.frame(frame,now,options.value?.rules.orEmpty())
                    if (type != DataSourceType.LIVE) scenarioHigh = maxOf(scenarioHigh,now)
                    val panel = radar()
                    publish(owner,delta.forAlerts(panel.alertRadius,panel.navigation.reference,frame),
                        quiet || now <= silentThrough)
                    quiet = false
                }
            }
        }
    }

    @Synchronized fun stop() {
        current.value?.let { publish(it,it.stop(last),true) }
        current.value = null
        frame.value = null
        live.value = emptyList()
        hidden.clear()
        seen.value = emptyMap()
        notice?.cancel()
        banner.value = null
    }

    private fun publish(owner: Journal, delta: Delta, quiet: Boolean) {
        if (delta.entries.isEmpty() && delta.fixes.isEmpty() && delta.promotions.isEmpty()) return
        if (owner.persistent) {
            enqueue {
                db.save(owner,delta,System.currentTimeMillis())
                if (delta.entries.isNotEmpty()) counts.value = db.unread()
            }
        } else if (delta.entries.isNotEmpty()) {
            live.value = (delta.entries.asReversed().filterNot { it.id in hidden } + live.value).distinctBy { it.id to it.revision }.take(200)
        }
        if (!owner.persistent) {
            for (row in delta.entries) if (row.status !in listOf("ACTIVE","DATA_LOST","CHANGED")) hidden.remove(row.id)
            if (seen.value.isNotEmpty()) seen.update { it.filterKeys(live.value.map { e -> e.id }.toSet()::contains) }
        }
        if (quiet) return
        val alert = delta.alerts.minByOrNull { it.topic.ordinal }
            ?: delta.entries.firstOrNull { it.topic == Topic.SYSTEM } ?: return
        if (banner.value?.topic == Topic.EMERGENCY && alert.topic != Topic.EMERGENCY) return
        notice?.cancel()
        banner.value = alert
        notice = scope.launch(Dispatchers.IO) {
            val audio = context.getSystemService(AudioManager::class.java)
            if (foreground && options.value?.sounds(alert) == true && audio.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
                audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION) > 0) {
                try {
                    val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION,70)
                    try {
                        tone.startTone(if (alert.topic == Topic.EMERGENCY) ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD
                            else ToneGenerator.TONE_PROP_BEEP,400)
                        delay(450)
                    } finally { tone.release() }
                } catch (_: RuntimeException) { incident("AUDIO UNAVAILABLE") }
            }
            delay(4500)
            banner.compareAndSet(alert,null)
        }
    }
}
