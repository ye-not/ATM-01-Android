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
    val needsRetryConfirmation get() = fault == UNKNOWN_RETRY
    val pause get() = fault ?: if (used >= limit) "LOCAL LIMIT REACHED" else null
    val reason: String? get() = when {
        channels.any { it.reason == null } -> null
        channels.any { it.enabled && it.used >= it.limit } && !(enabled && hasKey && pause == null) -> "LOCAL LIMIT REACHED"
        channels.any { it.enabled && it.needsRetryConfirmation } && !(enabled && hasKey && pause == null) -> UNKNOWN_RETRY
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
    private val clock: RetryClock = RetryClock(),
    private val now: () -> Long = System::currentTimeMillis
) : PollAdmission {
    private val vault = ProviderVault(directory, config.provider.id, writer)
    private val ledger = AtomicFile(File(directory, config.provider.id + ".attempts"))
    private val mutable = MutableStateFlow(ProviderSetting(config.provider.name, true, fault = "LOADING"))
    val state = mutable.asStateFlow()

    private val preferences = AtomicFile(File(directory, "public-live"))
    private val publicSources = standbyProviders.filterNot { it.provider is Provider.FlyItaly }.map { spec ->
        val fi = spec.provider == Provider.AdsbFi
        ProviderAdmission(spec, AtomicFile(File(directory, spec.provider.id + ".attempts")),
            if (fi) 86400 else 500, now, writer, clock = clock) { count, error ->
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

    // Retain FlyItaly's existing ledger, backup path and 32-day quota.
    private val fly = ProviderAdmission(config, ledger, LOCAL_LIMIT, now, writer, clock = clock,
        hold = AtomicFile(File(directory, config.provider.id + ".hold"))) { count, error ->
        mutable.update { root ->
            if (root.fault != null && root.fault !in listOf(STORAGE_ERROR, UNKNOWN_RETRY)) root
            else root.copy(used = if (error == null) count else root.used, fault = error)
        }
    }

    private fun unavailable() {
        mutable.update { it.copy(enabled = false, hasKey = false, fault = "KEY UNAVAILABLE · DELETE OR REPLACE", auth = "UNAVAILABLE") }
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
        fly.interval = saved.seconds * 1000L
        mutable.update { it.copy(enabled = saved.enabled, seconds = saved.seconds,
            hasKey = saved.replacement != null, fault = "LOADING", auth = "NOT CHECKED") }
        val error = try {
            val counts = fly.read()
            counts.refresh(now())
            mutable.update { it.copy(used = counts.used, fault = null) }
            return
        } catch (_: UnknownRetry) { UNKNOWN_RETRY }
        catch (_: Exception) { STORAGE_ERROR }
        mutable.update { it.copy(fault = error) }
    }

    @Synchronized
    private fun refresh() {
        publicSources.forEach { it.refresh() }
        fly.refresh()
    }

    suspend fun confirmRetry(name: String, seconds: Int) = withContext(Dispatchers.IO) {
        (publicSources + fly).singleOrNull { it.spec.provider.name == name }?.confirmRetry(seconds)
        Unit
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
        return fly.reserveNow()
    }

    override suspend fun reserve() = withContext(Dispatchers.IO) { admit() }
    override suspend fun defer(until: Instant) = fly.defer(until)

    fun session(): LivePolling? {
        val setting = state.value
        if (setting.reason != null) return null
        val guarded = fly.transport(http)
        val transport = AircraftHttp { url, token ->
            val reply = guarded.get(url, token)
            when (reply.status) {
                200 -> mutable.update { it.copy(auth = "ACCEPTED") }
                401, 403 -> mutable.update { it.copy(auth = "DENIED · HTTP ${reply.status}") }
            }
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

private const val UNKNOWN_RETRY = "RETRY-AFTER UNKNOWN · STOP LIVE AND OPEN DIAGNOSTICS"
private const val STORAGE_ERROR = "QUOTA STORAGE UNAVAILABLE · RESTORE STORAGE AND RETRY"
private class UnknownRetry : IOException()

private fun readHold(file: AtomicFile, last: Long): RetryWindow = DataInputStream(file.openRead()).use {
    val utc = it.readLong()
    if (utc == -1L && it.available() == 0) throw UnknownRetry()
    // Legacy backup contained just the UTC deadline.
    if (it.available() == 0) RetryWindow(utc, (utc - last).coerceAtLeast(0), 0, Long.MIN_VALUE)
    else RetryWindow(utc, it.readLong(), it.readLong(), it.readLong()).also { _ -> check(it.read() == -1) }
}

private fun HttpReply.retryUntil(now: Long): Long? {
    val reference = if (date > 0) date else now
    val deadline = retryAfter?.let { retryDeadline(it, Instant.ofEpochMilli(reference)) } ?: return null
    return now + (deadline.toEpochMilli() - reference)
}

/** Per-provider counters. Count before dispatch and preserve holds across region/session changes. */
internal class ProviderAdmission(val spec: ProviderConfig, private val file: AtomicFile, val limit: Int,
    private val now: () -> Long, private val writer: AtomicWriter = AtomicWriter.system,
    private val holdWriter: AtomicWriter = AtomicWriter.system,
    private val clock: RetryClock = RetryClock(),
    private val hold: AtomicFile = AtomicFile(File(file.baseFile.path + ".hold")),
    private val publish: (Int,String?) -> Unit) : PollAdmission {
    @Volatile var interval = spec.policy.intervalMs
    private var pending: RetryWindow? = null
    private var dispatched = if (file.hasStoredData()) android.os.SystemClock.elapsedRealtime() else 0L
    private val days = if (spec.provider is Provider.FlyItaly) 32 else 1
    private var inFlight = false

    private fun readBase() = if (file.hasStoredData()) DataInputStream(file.openRead()).use {
        LiveBudget.read(it,days,limit)
    } else LiveBudget(days,limit)

    private fun clearHold() {
        hold.delete()
        check(!hold.hasStoredData())
    }

    @Synchronized fun read(): LiveBudget {
        val budget = readBase()
        if (!inFlight) {
            val saved = pending ?: if (hold.hasStoredData()) readHold(hold, budget.last) else null
            if (saved != null) budget.protect(saved, clock)
            if (budget.reanchor(clock) || saved != null) {
                file.replace(budget::write, writer)
                if (hold.hasStoredData()) clearHold()
                pending = null
            }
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
            publish(0, STORAGE_ERROR)
            throw IOException("Request guard unavailable", failure)
        }
    }

    @Synchronized private fun finish(window: RetryWindow?) {
        try {
            if (window != null) {
                pending = window
                val budget = readBase()
                budget.protect(window, clock)
                file.replace(budget::write, writer)
            }
            clearHold()
            pending = null
        } catch (_: Exception) {
            if (window != null) runCatching { hold.replace(window::write, holdWriter) }
            publish(0, STORAGE_ERROR)
        } finally {
            inFlight = false
        }
    }

    @Synchronized fun refresh() {
        try {
            val budget = read()
            budget.refresh(now())
            publish(budget.used,null)
        } catch (_: UnknownRetry) { publish(0, UNKNOWN_RETRY) }
        catch (_: Exception) { publish(0, STORAGE_ERROR) }
    }

    // Only an orphan marker, never a known window or a running request, is recoverable here.
    @Synchronized fun confirmRetry(seconds: Int): Boolean {
        if (seconds <= 0 || inFlight || pending != null || !hold.hasStoredData()) return false
        return try {
            val budget = readBase()
            try {
                readHold(hold, budget.last)
                return false
            } catch (_: UnknownRetry) {
                budget.reanchor(clock)
                val at = now()
                val wait = maxOf(interval, seconds * 1000L)
                budget.protect(clock.window(at, at + wait), clock)
                file.replace(budget::write, writer)
                clearHold()
                publish(budget.used, null)
                true
            }
        } catch (_: Exception) {
            publish(0, STORAGE_ERROR)
            false
        }
    }

    @Synchronized private fun update(deadline: Long?): Long {
        if (inFlight) return 60000L
        return try {
            val budget = read()
            val wait = if (deadline != null) {
                budget.protect(clock.window(now(), deadline), clock)
                0L
            } else {
                val remaining = budget.retry?.remaining(clock) ?: 0L
                if (remaining > 0) remaining else budget.reserve(now(),interval)
            }
            if (wait == 0L) file.replace(budget::write, writer)
            publish(budget.used,null)
            wait
        } catch (_: UnknownRetry) {
            publish(0, UNKNOWN_RETRY)
            60000L
        } catch (_: Exception) {
            if (deadline != null && pending == null && !hold.hasStoredData()) {
                pending = clock.window(now(), deadline)
                runCatching { hold.replace(checkNotNull(pending)::write, holdWriter) }
            }
            publish(0, STORAGE_ERROR)
            60000L
        }
    }

    fun reserveNow() = update(null)
    override suspend fun reserve() = withContext(Dispatchers.IO) { reserveNow() }
    override suspend fun defer(until: Instant) = withContext(NonCancellable + Dispatchers.IO) {
        update(until.toEpochMilli())
        Unit
    }

    fun transport(http: AircraftHttp) = AircraftHttp { url, token ->
        val spacing = spec.policy.minimumMs
        if (spec.provider == Provider.AdsbFi && dispatched != 0L) delay((dispatched + spacing - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
        currentCoroutineContext().ensureActive()
        withContext(Dispatchers.IO) {
            arm()
            var window: RetryWindow? = null
            try {
                currentCoroutineContext().ensureActive()
                dispatched = android.os.SystemClock.elapsedRealtime()
                http.get(url, if (spec.provider is Provider.FlyItaly) token else null).also { reply ->
                    val received = now()
                    window = reply.retryUntil(received)?.let { clock.window(received, it) }
                }
            } finally {
                finish(window)
            }
        }
    }
}
