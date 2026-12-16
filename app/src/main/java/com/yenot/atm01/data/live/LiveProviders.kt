package com.yenot.atm01.data.live

import android.util.AtomicFile
import com.yenot.atm01.core.domain.datasource.*
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class ProviderSetting(
    val name: String,
    val available: Boolean = false,
    val enabled: Boolean = false,
    val seconds: Int = 15,
    val hasKey: Boolean = false,
    val used: Int = 0,
    val fault: String? = null,
    val auth: String = "NOT CHECKED",
    val public: PublicOptions = PublicOptions(),
    val channels: List<ProviderSetting> = emptyList(),
    val limit: Int = LOCAL_LIMIT,
    val keyRequired: Boolean = true
) {
    val pause get() = fault ?: if (used >= limit) "LOCAL LIMIT REACHED" else null
    val reason: String? get() = when {
        channels.any { it.reason == null } -> null
        channels.any { it.enabled && it.used >= it.limit } && !(enabled && hasKey && pause == null) -> "LOCAL LIMIT REACHED"
        channels.isNotEmpty() && !enabled && fault == null -> "ENABLE A DATA SOURCE"
        !available -> "TERMS NOT APPROVED"
        pause != null -> pause
        keyRequired && !hasKey -> "API KEY REQUIRED"
        !enabled -> "PROVIDER DISABLED"
        else -> null
    }
}

internal val fiIntervals = listOf(1,2,5,10,15)
internal data class PublicOptions(val fi: Boolean = false, val seconds: Int = 2, val lol: Boolean = false)

internal class LiveProviders(
    directory: File,
    private val http: AircraftHttp = AircraftHttps(),
    private val config: ProviderConfig = standbyProviders.single { it.provider is Provider.FlyItaly },
    private val writer: AtomicWriter = AtomicWriter.system,
    private val now: () -> Long = System::currentTimeMillis
) : PollAdmission {
    private val vault = ProviderVault(directory, config.provider.id, writer)
    private val ledger = AtomicFile(File(directory, config.provider.id + ".attempts"))
    private val mutable = MutableStateFlow(ProviderSetting(config.provider.name, true, fault = "LOADING"))
    val state = mutable.asStateFlow()

    private val preferences = AtomicFile(File(directory, "public-live"))
    private val publicSources = standbyProviders.filterNot { it.provider is Provider.FlyItaly }.map { spec ->
        val fi = spec.provider == Provider.AdsbFi
        PublicAdmission(spec, AtomicFile(File(directory, spec.provider.id + ".attempts")),
            if (fi) 86400 else 500, now, writer) { count, error ->
            mutable.update { root -> root.copy(channels = root.channels.map {
                if (it.name == spec.provider.name) it.copy(used = count, fault = error) else it
            }) }
        }
    }

    private fun loadPublic() {
        val options = try {
            if (!preferences.hasStoredData()) PublicOptions() else DataInputStream(preferences.openRead()).use {
                PublicOptions(it.readBoolean(), it.readInt(), it.readBoolean()).also { value ->
                    check(value.seconds in fiIntervals && it.read() == -1)
                }
            }
        } catch (_: Exception) {
            mutable.update { it.copy(public = PublicOptions(), channels = emptyList(), fault = "PUBLIC SETTINGS ERROR") }
            return
        }
        val channels = publicSources.map {
            val fi = it.spec.provider == Provider.AdsbFi
            it.interval = if (fi) options.seconds * 1000L else 180000L
            ProviderSetting(it.spec.provider.name,true,if (fi) options.fi else options.lol,
                if (fi) options.seconds else 180,limit = it.limit,keyRequired = false)
        }
        mutable.update { it.copy(public = options,channels = channels) }
        publicSources.forEach { it.refresh() }
    }

    // A failed post-response write must not lose the server deadline on restart.
    private val hold = AtomicFile(File(directory, config.provider.id + ".hold"))

    private fun budget(): LiveBudget {
        val counts = if (ledger.hasStoredData()) {
            DataInputStream(ledger.openRead().buffered()).use { LiveBudget.read(it) }
        } else LiveBudget()
        if (hold.hasStoredData()) {
            DataInputStream(hold.openRead()).use {
                val deadline = it.readLong()
                check(deadline > 0 && it.read() == -1)
                counts.defer(deadline)
            }
        }
        return counts
    }

    private fun persist(counts: LiveBudget) {
        ledger.replace(counts::write, writer)
        if (hold.hasStoredData()) {
            hold.delete()
            check(!hold.hasStoredData())
        }
    }

    private fun unavailable() {
        mutable.update { it.copy(enabled = false, hasKey = false, fault = "KEY UNAVAILABLE · DELETE OR REPLACE", auth = "UNAVAILABLE") }
    }

    private fun blocked() {
        mutable.update { it.copy(fault = "QUOTA STORAGE UNAVAILABLE") }
    }

    suspend fun load() = withContext(Dispatchers.IO) { restore() }

    @Synchronized
    private fun restore() {
        try { restoreFly() } finally { loadPublic() }
    }

    private fun restoreFly() {
        val saved = try { vault.read() } catch (_: Exception) {
            unavailable()
            return
        }
        try {
            val counts = budget()
            if (hold.hasStoredData()) persist(counts)
            counts.refresh(now())
            mutable.update { it.copy(enabled = saved.enabled,seconds = saved.seconds,
                hasKey = saved.replacement != null,used = counts.used,fault = null,auth = "NOT CHECKED") }
        } catch (_: Exception) { blocked() }
    }

    @Synchronized
    private fun refresh() {
        publicSources.forEach { it.refresh() }
        try {
            val counts = budget()
            counts.refresh(now())
            mutable.update { it.copy(used = counts.used) }
        } catch (_: Exception) { blocked() }
    }

    suspend fun refreshLimit() = withContext(Dispatchers.IO) { refresh() }

    suspend fun apply(edit: ProviderEdit) = withContext(Dispatchers.IO) {
        synchronized(this@LiveProviders) {
            edit.public?.takeIf { it != state.value.public || preferences.hasStoredData() && state.value.fault == "PUBLIC SETTINGS ERROR" }?.let { options ->
                require(options.seconds in fiIntervals)
                preferences.replace({ it.writeBoolean(options.fi); it.writeInt(options.seconds); it.writeBoolean(options.lol) },writer)
                loadPublic()
            }
            if (!edit.editFly) return@synchronized
            mutable.update { it.copy(enabled = false, fault = "SAVING") }
            try {
                vault.save(edit)
            } catch (_: Exception) {
                unavailable()
                throw IOException()
            }
            restore()
            if (state.value.fault != null) throw IOException()
        }
    }

    @Synchronized
    private fun admit(): Long {
        val setting = state.value
        if (!setting.enabled || setting.fault != null) return 60_000
        return try {
            val counts = budget()
            val wait = counts.reserve(now(), setting.seconds * 1000L)
            if (wait == 0L) persist(counts)
            mutable.update { it.copy(used = counts.used) }
            wait
        } catch (_: Exception) {
            blocked()
            60_000
        }
    }

    override suspend fun reserve() = withContext(Dispatchers.IO) { admit() }

    override suspend fun defer(until: Instant) = withContext(NonCancellable + Dispatchers.IO) {
        synchronized(this@LiveProviders) {
            var deadline = until.toEpochMilli()
            try {
                val counts = budget()
                counts.defer(deadline)
                deadline = counts.next
                persist(counts)
            } catch (_: Exception) {
                blocked()
                try {
                    // Preserve the longest hold even if a second defer follows this failure.
                    hold.replace({ it.writeLong(deadline) })
                } catch (_: Exception) {
                    vault.invalidate()
                }
            }
        }
    }

    fun session(): LivePolling? {
        val setting = state.value
        if (setting.reason != null) return null
        val transport = AircraftHttp { url, token ->
            val reply = http.get(url, token)
            when (reply.status) {
                200 -> mutable.update { it.copy(auth = "ACCEPTED") }
                401, 403 -> mutable.update { it.copy(auth = "DENIED · HTTP ${reply.status}") }
            }
            reply.retryAfter?.let { retryDeadline(it, Instant.ofEpochMilli(now())) }?.let { defer(it) }
            reply
        }
        val real = config.operational(setting.seconds, this, transport) {
            try {
                vault.read().takeIf { it.enabled }?.replacement.also { if (it == null) unavailable() }
            } catch (_: Exception) { unavailable(); null }
        }
        return LivePolling(standbyProviders.map { spec ->
            if (spec.provider is Provider.FlyItaly) {
                if (setting.enabled && setting.hasKey && setting.fault == null) real else spec.source()
            } else {
                val channel = setting.channels.find { it.name == spec.provider.name }
                if (channel == null || !channel.enabled || channel.fault != null) spec.source()
                else {
                    val admission = publicSources.single { it.spec == spec }
                    spec.operational(channel.seconds, admission, admission.transport(http)) { null }
                }
            }
        })
    }
}

/** Fixed Unix-day counters. Count before dispatch and preserve holds across region/session changes. */
internal class PublicAdmission(val spec: ProviderConfig, private val file: AtomicFile, val limit: Int,
    private val now: () -> Long, private val writer: AtomicWriter = AtomicWriter.system,
    private val holdWriter: AtomicWriter = AtomicWriter.system,
    private val publish: (Int,String?) -> Unit) : PollAdmission {
    @Volatile var interval = spec.policy.intervalMs
    private var blockedUntil = 0L
    private var dispatched = if (file.hasStoredData()) android.os.SystemClock.elapsedRealtime() else 0L
    private val hold = AtomicFile(File(file.baseFile.path + ".hold"))
    private var inFlight = false

    private fun readBase() = if (file.hasStoredData()) DataInputStream(file.openRead()).use {
        LiveBudget.read(it,1,limit)
    } else LiveBudget(1,limit)

    private fun clearHold() {
        hold.delete()
        check(!hold.hasStoredData())
    }

    private fun read(): LiveBudget {
        val budget = readBase()
        if (!inFlight && hold.hasStoredData()) {
            val deadline = DataInputStream(hold.openRead()).use {
                it.readLong().also { value -> check(value > 0 && it.read() == -1) }
            }
            budget.defer(deadline)
            file.replace(budget::write, writer)
            clearHold()
        }
        return budget
    }

    // A crash or loss of both writes after dispatch must not silently release the channel.
    @Synchronized private fun arm() {
        check(!inFlight && !hold.hasStoredData())
        try {
            hold.replace({ it.writeLong(-1L) }, holdWriter)
            inFlight = true
        } catch (failure: Exception) {
            publish(0, "QUOTA STORAGE UNAVAILABLE")
            throw IOException("Request guard unavailable", failure)
        }
    }

    @Synchronized private fun finish(deadline: Long?) {
        try {
            if (deadline != null) {
                blockedUntil = maxOf(blockedUntil, deadline)
                val budget = readBase()
                budget.defer(blockedUntil)
                file.replace(budget::write, writer)
            }
            clearHold()
        } catch (_: Exception) {
            if (deadline != null) runCatching { hold.replace({ it.writeLong(blockedUntil) }, holdWriter) }
            publish(0, "QUOTA STORAGE UNAVAILABLE")
        } finally {
            inFlight = false
        }
    }

    @Synchronized fun refresh() {
        try {
            val budget = read()
            budget.refresh(now())
            publish(budget.used,null)
        } catch (_: Exception) { publish(0,"QUOTA STORAGE UNAVAILABLE") }
    }

    @Synchronized private fun update(deadline: Long?): Long {
        if (inFlight) return 60000L
        if (deadline != null) blockedUntil = maxOf(blockedUntil,deadline)
        return try {
            val budget = read()
            budget.defer(blockedUntil)
            val wait = if (deadline == null) budget.reserve(now(),interval) else 0L
            if (wait == 0L) file.replace(budget::write, writer)
            publish(budget.used,null)
            wait
        } catch (_: Exception) {
            if (deadline != null && !hold.hasStoredData()) {
                runCatching { hold.replace({ it.writeLong(blockedUntil) }, holdWriter) }
            }
            publish(0,"QUOTA STORAGE UNAVAILABLE")
            60000L
        }
    }

    override suspend fun reserve() = withContext(Dispatchers.IO) { update(null) }
    override suspend fun defer(until: Instant) = withContext(NonCancellable + Dispatchers.IO) {
        update(until.toEpochMilli())
        Unit
    }

    fun transport(http: AircraftHttp) = AircraftHttp { url, _ ->
        val spacing = spec.policy.minimumMs
        if (spec.provider == Provider.AdsbFi && dispatched != 0L) delay((dispatched + spacing - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
        currentCoroutineContext().ensureActive()
        withContext(Dispatchers.IO) {
            arm()
            var deadline: Long? = null
            try {
                currentCoroutineContext().ensureActive()
                dispatched = android.os.SystemClock.elapsedRealtime()
                http.get(url,null).also { reply ->
                    deadline = reply.retryAfter?.let { retryDeadline(it, Instant.ofEpochMilli(now())) }?.toEpochMilli()
                }
            } finally {
                finish(deadline)
            }
        }
    }
}
