package com.yenot.atm01.data.live

import android.util.AtomicFile
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.datasource.*
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.ui.sources.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.After
import org.junit.Test

class OperationalLiveTest {
    private val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir,
        UUID.randomUUID().toString()).apply { mkdirs() }
    private var time = System.currentTimeMillis()
    private val token = UUID.randomUUID().toString()
    private val query = AircraftQuery(55.0, 37.0, 75000.0)
    private val offline = AircraftHttp { _, _ -> error("Unexpected call") }
    private fun manager(http: AircraftHttp = offline) = LiveProviders(directory, http,
        ProviderConfig(Provider.FlyItaly(), PollPolicy(false, 20000, 10000, 500000.0))) { time }

    @After fun cleanup() {
        ProviderVault(directory, "flyitalyadsb").save(ProviderEdit(false, 20, remove = true))
        directory.deleteRecursively()
    }

    @Test fun savedReplacedDeletedAndDamaged() = runBlocking {
        val initial = manager()
        initial.load()
        assertNull(initial.session())
        assertTrue(unavailableProviders.size == 2 && unavailableProviders.none { it.enabled || it.available })
        initial.apply(ProviderEdit(true, 15, token))
        val fresh = manager()
        fresh.load()
        assertTrue(fresh.state.value.enabled && fresh.state.value.hasKey)
        assertEquals(15, fresh.state.value.seconds)
        assertFalse(fresh.state.value.toString().contains(token))
        val file = File(directory, "flyitalyadsb.settings")
        assertFalse(file.readBytes().decodeToString().contains(token))
        val vault = ProviderVault(directory, "flyitalyadsb")
        assertTrue(vault.read().replacement == token)
        assertEquals(0L, fresh.reserve())
        val other = UUID.randomUUID().toString()
        fresh.apply(ProviderEdit(true, 10, other))
        assertTrue(vault.read().replacement == other)
        assertEquals(1, fresh.state.value.used)
        assertEquals(15_000L, manager().also { it.load() }.reserve())
        file.writeBytes(file.readBytes().dropLast(1).toByteArray())
        fresh.load()
        assertNull(fresh.session())
        assertNotNull(fresh.state.value.fault)
        fresh.apply(ProviderEdit(false, 20, remove = true))
        assertFalse(fresh.state.value.hasKey)
        assertNull(vault.read().replacement)
        assertEquals(1, fresh.state.value.used)
    }

    @Test fun startStopAndDisableWithFakeTransport() = runBlocking {
        var calls = 0
        val providers = manager(AircraftHttp { _, key ->
            check(key == token)
            calls++
            HttpReply(200, """{"now":${System.currentTimeMillis() / 1000.0},"ac":[]}""")
        })
        providers.load()
        val owner = InstrumentSources(this, { error("unused") }, { GeoPoint(55.0, 37.0) },
            queries = MutableStateFlow(query), providers = providers) {}
        owner.execute(SourceAction.LaunchLive)
        assertNull(owner.controls.value.type)
        owner.configure(ProviderEdit(true, 20, token))
        owner.execute(SourceAction.LaunchLive)
        try {
            withTimeout(5000) { owner.controls.first { it.live.working == 1 } }
            assertEquals(1, calls)
            assertEquals(1, providers.state.value.used)
            assertEquals(1, owner.controls.value.live.enabled)
            owner.configure(ProviderEdit(false, 20))
            assertNull(owner.controls.value.type)
            assertNull(providers.session())
            owner.configure(ProviderEdit(true, 20))
            owner.execute(SourceAction.LaunchLive)
            delay(200)
            assertEquals(1, calls)
        } finally { owner.execute(SourceAction.Stop) }
        assertNull(owner.controls.value.type)
    }

    @Test fun lastAllowedAttemptAndPause() = runBlocking {
        val counts = LiveBudget()
        repeat(LOCAL_LIMIT - 1) { counts.reserve(time - (LOCAL_LIMIT - it) * 10000L, 10000) }
        AtomicFile(File(directory, "flyitalyadsb.attempts")).replace(counts::write)
        val providers = manager()
        providers.apply(ProviderEdit(true, 10, token))
        assertEquals(0L, providers.reserve())
        assertTrue(providers.reserve() > 0)
        assertNull(providers.session())
        assertEquals(LOCAL_LIMIT, providers.state.value.used)
        assertNotNull(providers.state.value.pause)
    }

    @Test fun refusalsAndServerDeadline() = runBlocking {
        for (code in listOf(401, 403, 429)) {
            val provider = manager(AircraftHttp { _, _ -> HttpReply(code, retryAfter = "600") })
            provider.apply(ProviderEdit(true, 20, token))
            val session = checkNotNull(provider.session())
            val event = withTimeout(4000) { session.live.observeAircraft(query).first() } as DataSourceEvent.Failure
            assertEquals(code, event.error.httpStatusCode)
            assertNull(event.error.message)
            assertEquals(if (code == 429) DataSourceErrorType.RATE_LIMIT else DataSourceErrorType.AUTHENTICATION, event.error.type)
            val restored = manager()
            restored.load()
            assertTrue(restored.reserve() >= 599000L)
            if (code != 429) assertTrue(provider.state.value.auth.contains(code.toString()))
            time += 700000
        }
        assertEquals(3, manager().also { it.load() }.state.value.used)
    }
}
