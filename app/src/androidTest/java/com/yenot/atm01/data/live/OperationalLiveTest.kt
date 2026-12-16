package com.yenot.atm01.data.live

import android.util.AtomicFile
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.datasource.*
import com.yenot.atm01.core.domain.settings.*
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.ui.main.MainScreenState
import com.yenot.atm01.ui.main.MainScreenViewModel
import com.yenot.atm01.ui.sources.*
import java.io.File
import java.io.IOException
import java.time.Instant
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
    private fun manager(http: AircraftHttp = offline, writer: AtomicWriter = AtomicWriter.system) =
        LiveProviders(directory, http, ProviderConfig(Provider.FlyItaly(), PollPolicy(false, 20000, 10000, 500000.0)),
            writer, RetryClock(1) { time }) { time }

    @Test fun publicRetrySurvivesReopeningAndFailedWrites() = runBlocking {
        val url = java.net.URL("https://example.invalid")
        for (spec in standbyProviders) {
            for (mode in 0..3) {
                val file = AtomicFile(File(directory, spec.provider.id + mode))
                var calls = 0
                var tick = 100000L
                val clock = RetryClock(1) { tick }
                val ledger = AtomicWriter { f, bytes ->
                    if (mode > 0 && calls > 0) throw IOException()
                    AtomicWriter.system.commit(f, bytes)
                }
                val hold = AtomicWriter { f, bytes ->
                    if (mode == 3 || (mode == 2 && calls > 0)) throw IOException()
                    AtomicWriter.system.commit(f, bytes)
                }
                val gate = ProviderAdmission(spec, file, 500, { time }, ledger, hold, clock) { _,_ -> }
                assertEquals(0L, gate.reserve())
                val result = runCatching {
                    gate.transport(AircraftHttp { _,_ ->
                        calls++
                        HttpReply(429, retryAfter = "600")
                    }).get(url,null)
                }
                if (mode == 3) {
                    assertTrue(result.isFailure)
                    assertEquals(0, calls)
                    continue
                }
                result.getOrThrow()
                assertEquals(1, calls)
                assertFalse(gate.confirmRetry(1))
                var fault: String? = null
                fun reopen(boot: Long = 1) = ProviderAdmission(spec, file, 500, { time },
                    clock = RetryClock(boot) { tick }) { _,error -> fault = error }
                val reopened = reopen()
                if (mode == 2) {
                    assertTrue(reopened.reserve() > 0)
                    assertTrue(fault.orEmpty().contains("UNKNOWN"))
                    assertFalse(reopened.confirmRetry(0))
                    assertTrue(reopened.confirmRetry(600))
                }
                assertFalse(reopened.confirmRetry(1))
                assertEquals(600000L, reopened.reserve())
                val start = time
                time += 86400000
                tick += 100000
                assertEquals(500000L, reopened.reserve())
                assertEquals(500000L, reopen().reserve())
                time = start - 86400000
                assertTrue(reopen().reserve() >= 500000L)
                time = start + 86400000
                tick = 1234
                assertEquals(600000L, reopen(2).reserve())
                tick += 599999
                assertEquals(1L, reopen(2).reserve())
                tick++
                assertEquals(0L, reopen(2).reserve())
            }
        }
    }

    @Test fun failedBothWritesRecoverFromMemoryWithoutLettingOtherChannelsWait() = runBlocking {
        val spec = standbyProviders.single { it.provider == Provider.AdsbLol }
        var fail = false
        val writer = AtomicWriter { f, bytes ->
            if (fail) throw IOException()
            AtomicWriter.system.commit(f, bytes)
        }
        val clock = RetryClock(1) { 0 }
        val file = AtomicFile(File(directory, spec.provider.id + ".attempts"))
        val gate = ProviderAdmission(spec, file, 500, { time }, writer, writer, clock) { _,_ -> }
        assertEquals(0L, gate.reserve())
        gate.transport(AircraftHttp { _,_ ->
            fail = true
            HttpReply(429, retryAfter = "600")
        }).get(java.net.URL("https://example.invalid"),null)
        assertTrue(gate.reserve() > 0)
        val called = CompletableDeferred<String>()
        val providers = manager(AircraftHttp { url,_ ->
            called.complete(url.host)
            HttpReply(200,"""{"now":$time,"ac":[]}""")
        })
        providers.load()
        providers.apply(ProviderEdit(false,15,public = PublicOptions(true,2,true),editFly = false))
        assertTrue(providers.state.value.channels.single { it.name == spec.provider.name }.needsRetryConfirmation)
        withTimeout(5000) { checkNotNull(providers.session()).live.observeAircraft(query).first() }
        assertTrue(called.await().endsWith(".fi"))
        assertFalse(gate.confirmRetry(1))
        fail = false
        gate.refresh()
        time += 86400000
        assertEquals(600000L, gate.reserve())
        assertEquals(600000L, ProviderAdmission(spec,file,500,{ time },clock = clock) { _,_ -> }.reserve())
    }

    @Test fun switchingChannelsAndChangingIntervalCannotReleaseRetry() = runBlocking {
        val spec = standbyProviders.single { it.provider == Provider.AdsbFi }
        val file = AtomicFile(File(directory, spec.provider.id + ".attempts"))
        val clock = RetryClock(5) { 100L }
        val gate = ProviderAdmission(spec,file,86400,{ time },clock = clock) { _,_ -> }
        assertEquals(0L,gate.reserve())
        val server = Instant.parse("2026-12-12T10:00:00Z").toEpochMilli()
        gate.transport(AircraftHttp { _,_ ->
            HttpReply(429,retryAfter = "Sat, 12 Dec 2026 10:10:00 GMT", date = server)
        }).get(java.net.URL("https://example.invalid"),null)
        val providers = LiveProviders(directory,offline,clock = clock) { time }
        providers.load()
        for (enabled in listOf(true,false,true)) {
            providers.apply(ProviderEdit(false,15,public = PublicOptions(enabled,1,true),editFly = false))
            providers.confirmRetry(spec.provider.name,1)
        }
        time += 86400000
        assertEquals(600000L,ProviderAdmission(spec,file,86400,{ time },clock = clock) { _,_ -> }.reserve())
    }

    @After fun cleanup() {
        ProviderVault(directory, "flyitalyadsb").save(ProviderEdit(false, 20, remove = true))
        directory.deleteRecursively()
    }

    // Simulate finishWrite returning normally without publishing its staged bytes.
    private val lostRename = AtomicWriter { file, bytes ->
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
        } finally {
            file.failWrite(stream)
        }
    }

    private fun assertBlocked(provider: LiveProviders) {
        assertNotNull(provider.state.value.fault)
        assertNull(provider.session())
        assertFalse(provider.state.value.toString().contains(token))
    }

    @Test fun unconfirmedReservationNeverReachesTransport() = runBlocking {
        val seed = manager()
        seed.apply(ProviderEdit(true, 20, token))
        assertEquals(0L, seed.reserve())
        time += 20_000
        for (writer in listOf(AtomicWriter { _, _ -> throw IOException() }, lostRename)) {
            var calls = 0
            val provider = manager(AircraftHttp { _, _ -> calls++; HttpReply(503) }, writer)
            provider.load()
            val session = checkNotNull(provider.session())
            val job = launch { session.live.observeAircraft(query).collect() }
            try {
                withTimeout(5000) { provider.state.first { it.fault != null } }
                assertBlocked(provider)
                assertTrue(provider.reserve() > 0)
                assertEquals(0, calls)
            } finally { job.cancelAndJoin() }
            assertEquals(1, manager().also { it.load() }.state.value.used)
        }
        val recovered = manager()
        recovered.load()
        assertEquals(0L, recovered.reserve())
        assertEquals(2, manager().also { it.load() }.state.value.used)
    }

    @Test fun failedDeadlineCommitCannotShortenRetryAfterOnReopen() = runBlocking {
        val seed = manager()
        seed.apply(ProviderEdit(true, 20, token))
        assertEquals(0L, seed.reserve())
        val broken = manager(writer = lostRename)
        broken.load()
        broken.defer(Instant.ofEpochMilli(time + 600_000))
        broken.defer(Instant.ofEpochMilli(time + 30_000))
        assertBlocked(broken)
        val stillBroken = manager(writer = lostRename)
        stillBroken.load()
        assertBlocked(stillBroken)
        val recovered = manager()
        recovered.load()
        assertEquals(600_000L, recovered.reserve())
        assertEquals(600_000L, manager().also { it.load() }.reserve())
        assertEquals(1, recovered.state.value.used)
    }

    @Test fun failedChangesCannotReactivateOldKey() = runBlocking {
        val replacement = UUID.randomUUID().toString()
        val cases = listOf(
            ProviderEdit(true, 20, replacement) to lostRename,
            ProviderEdit(false, 20, remove = true) to AtomicWriter { _, _ -> throw IOException() },
            ProviderEdit(false, 30) to AtomicWriter { file, _ ->
                // Commit valid but stale data instead of the requested settings.
                AtomicWriter.system.commit(file, file.readFully())
            }
        )
        for ((edit, writer) in cases) {
            manager().apply(ProviderEdit(true, 20, token))
            val provider = manager(writer = writer)
            provider.load()
            assertNotNull(provider.session())
            val failure = runCatching { provider.apply(edit) }.exceptionOrNull()
            assertTrue(failure is IOException && failure.message == null && failure.cause == null)
            assertBlocked(provider)
            val reopened = manager()
            reopened.load()
            assertBlocked(reopened)
            assertTrue(reopened.reserve() > 0)
            reopened.apply(ProviderEdit(true, 15, replacement))
            val vault = ProviderVault(directory, "flyitalyadsb")
            assertTrue(vault.read().replacement == replacement)
            assertNotNull(manager().also { it.load() }.session())
            reopened.apply(ProviderEdit(false, 15, remove = true))
            assertNull(vault.read().replacement)
            assertNull(manager().also { it.load() }.session())
        }
    }

    @Test fun homeAndStopBeforeConnectivity() = runBlocking {
        val provider = manager()
        provider.apply(ProviderEdit(true, 20, token))
        val repository = object : SettingsRepository {
            override val snapshots = flowOf(SettingsSnapshot(InstrumentSettings(
                mapProfile = com.yenot.atm01.core.domain.maps.MapProfile.OFF,
                observationCenter = ObservationCenter(1.0,1.0)), true))
            override suspend fun update(transform: (InstrumentSettings) -> InstrumentSettings) = error("unused")
            override suspend fun resetToDefaults() = error("unused")
        }
        val point = GeoPoint(51.5,0.2)
        val book = com.yenot.atm01.data.PlaceBook.at(directory.resolve("places.preferences_pb"))
        book.save(com.yenot.atm01.data.SavedPlaces(com.yenot.atm01.data.Home(point,com.yenot.atm01.data.HomeKind.MANUAL)))
        val model = withContext(Dispatchers.Main) {
            MainScreenViewModel(MainScreenState(), repository, providers = provider, book = book, readRecording = { error("unused") })
        }
        try {
            withTimeout(7000) {
                model.startup.first { it == "WAIT NETWORK" }
                assertEquals(point,model.state.value.radar.navigation.center)
                assertEquals(point,model.state.value.radar.navigation.reference)
                withContext(Dispatchers.Main) {
                    model.controlSource(SourceAction.Stop)
                    model.networkAvailable(true)
                    model.foreground()
                }
                assertEquals("MANUAL",model.startup.value)
                assertNull(model.sourceControls.value.type)
                assertEquals(0,provider.state.value.used)
            }
        } finally { model.viewModelScope.cancel() }
    }

    @Test fun coldStartupWaitsForNetworkAndCannotRestartAfterStop() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val count = java.util.concurrent.atomic.AtomicInteger()
        val provider = manager(AircraftHttp { _, _ ->
            count.incrementAndGet()
            started.complete(Unit)
            awaitCancellation()
        })
        provider.apply(ProviderEdit(true, 20, token))
        val repository = object : SettingsRepository {
            override val snapshots = flowOf(SettingsSnapshot(InstrumentSettings(
                observationCenter = ObservationCenter(1.0,1.0)), true))
            override suspend fun update(transform: (InstrumentSettings) -> InstrumentSettings) = error("unused")
            override suspend fun resetToDefaults() = error("unused")
        }
        val model = withContext(Dispatchers.Main) {
            MainScreenViewModel(MainScreenState(), repository, providers = provider, readRecording = { error("unused") })
        }
        try {
            withTimeout(7000) {
                model.startup.first { it == "WAIT NETWORK" }
                assertEquals(com.yenot.atm01.core.domain.radar.UUEE_REFERENCE,model.state.value.radar.navigation.center)
                assertEquals(0,count.get())
                withContext(Dispatchers.Main) { repeat(3) { model.networkAvailable(true) } }
                started.await()
                withContext(Dispatchers.Main) {
                    model.controlSource(SourceAction.Stop)
                    model.networkAvailable(false)
                    model.networkAvailable(true)
                }
                model.sourceControls.first { it.type == null }
                assertEquals(1,count.get())
                assertEquals(1,provider.state.value.used)
            }
        } finally { model.viewModelScope.cancel() }
    }

    @Test fun generalSettingsFailureCannotKeepDeletedKeyInUse() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val provider = manager(AircraftHttp { _, _ ->
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        })
        provider.apply(ProviderEdit(true, 20, token))
        val repository = object : SettingsRepository {
            override val snapshots = flowOf(SettingsSnapshot(InstrumentSettings(), true))
            override suspend fun update(transform: (InstrumentSettings) -> InstrumentSettings) = throw IOException()
            override suspend fun resetToDefaults() = error("unused")
        }
        val model = withContext(Dispatchers.Main) {
            MainScreenViewModel(MainScreenState(), repository, providers = provider, readRecording = { error("unused") })
        }
        try {
            withTimeout(5000) {
                model.settingsAvailable.first { it }
                model.controlSource(SourceAction.LaunchLive)
                started.await()
                withContext(Dispatchers.Main) {
                    model.openSettings()
                    model.applySettings(ProviderEdit(false, 20, remove = true))
                }
                val result = model.editor.first { it?.saveError != null }
                assertTrue(result?.saveError?.startsWith("Provider saved.") == true)
                assertTrue(cancelled.isCompleted)
                assertNull(model.sourceControls.value.type)
                val reopened = manager()
                reopened.load()
                assertFalse(reopened.state.value.hasKey)
                assertNull(reopened.session())
            }
        } finally { model.viewModelScope.cancel() }
    }

    @Test fun savedReplacedDeletedAndDamaged() = runBlocking {
        val initial = manager()
        initial.load()
        assertNull(initial.session())
        assertTrue(initial.state.value.channels.size == 2 && initial.state.value.channels.all { it.available && !it.enabled && !it.keyRequired })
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

    @Test fun viewportRequestUsesCenterNotDistantReference() = runBlocking {
        val sent = CompletableDeferred<String>()
        val provider = manager(AircraftHttp { url, _ -> sent.complete(url.path); awaitCancellation() })
        provider.load()
        provider.apply(ProviderEdit(false,15,public = PublicOptions(fi = true),editFly = false))
        val atl = GeoPoint(33.6367,-84.4281)
        val radar = com.yenot.atm01.ui.main.RadarUiState(rangeMeters = 10000.0,distanceUnit = DistanceUnit.KM,
            navigation = com.yenot.atm01.core.domain.radar.RadarNavigation(center = atl))
        val model = withContext(Dispatchers.Main) {
            MainScreenViewModel(MainScreenState(radar = radar),providers = provider,readRecording = { error("unused") })
        }
        try {
            withContext(Dispatchers.Main) {
                model.viewport(androidx.compose.ui.unit.IntSize(900,600))
                model.controlSource(SourceAction.LaunchLive)
            }
            assertEquals("/api/v3/lat/33.6367/lon/-84.4281/dist/10",withTimeout(5000) { sent.await() })
        } finally { model.viewModelScope.cancel() }
    }

    @Test fun publicProvidersReserveAndRecoverIndependently() = runBlocking {
        val calls = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val fake = AircraftHttp { url, key ->
            assertNull(key)
            calls.add(url.host)
            if (url.host.endsWith(".lol")) HttpReply(429,retryAfter = "600")
            else HttpReply(200,"""{"now":$time,"ac":[]}""")
        }
        val providers = manager(fake)
        providers.load()
        providers.apply(ProviderEdit(false,15,public = PublicOptions(true,2,true),editFly = false))
        val session = checkNotNull(providers.session())
        val responses = withTimeout(6000) { session.live.observeAircraft(query).take(2).toList() }
        assertEquals(2,calls.size)
        assertTrue(responses.any { it is DataSourceEvent.Snapshot } && responses.any { it is DataSourceEvent.Failure })
        val restored = manager(fake)
        restored.load()
        assertTrue(restored.state.value.channels.all { it.used == 1 })
        assertNotNull(restored.session())
        val day = LiveBudget(1,500)
        val start = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli()
        repeat(500) { assertEquals(0L,day.reserve(start+it*1000L,1000L)) }
        assertTrue(day.reserve(start+800000,1000)>0)
        assertEquals(0L,day.reserve(start+86400000,1000))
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
        // Before 06:00 UTC a 31.25-day fixture can straddle 33 calendar days.
        time = Instant.parse("2026-07-01T12:00:00Z").toEpochMilli()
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
