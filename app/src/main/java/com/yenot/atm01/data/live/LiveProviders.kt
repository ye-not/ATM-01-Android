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
    val seconds: Int = 20,
    val hasKey: Boolean = false,
    val used: Int = 0,
    val fault: String? = null,
    val auth: String = "NOT CHECKED"
) {
    val pause get() = fault ?: if (used >= LOCAL_LIMIT) "LOCAL LIMIT REACHED" else null
    val reason get() = when {
        !available -> "TERMS NOT APPROVED"
        pause != null -> pause
        !hasKey -> "API KEY REQUIRED"
        !enabled -> "PROVIDER DISABLED"
        else -> null
    }
}

internal val unavailableProviders = standbyProviders.filterNot { it.provider is Provider.FlyItaly }
    .map { ProviderSetting(it.provider.name) }

/** The only operational provider approved for this release. No key in observable state. */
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
        val saved = try { vault.read() } catch (_: Exception) {
            unavailable()
            return
        }
        try {
            val counts = budget()
            if (hold.hasStoredData()) persist(counts)
            counts.refresh(now())
            mutable.value = ProviderSetting(config.provider.name, true, saved.enabled, saved.seconds,
                saved.replacement != null, counts.used)
        } catch (_: Exception) { blocked() }
    }

    @Synchronized
    private fun refresh() {
        try {
            val counts = budget()
            counts.refresh(now())
            mutable.update { it.copy(used = counts.used) }
        } catch (_: Exception) { blocked() }
    }

    suspend fun refreshLimit() = withContext(Dispatchers.IO) { refresh() }

    suspend fun apply(edit: ProviderEdit) = withContext(Dispatchers.IO) {
        synchronized(this@LiveProviders) {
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
        return LivePolling(standbyProviders.map { if (it.provider is Provider.FlyItaly) real else it.source() })
    }
}
