package com.yenot.atm01

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yenot.atm01.core.domain.control.CommandRequest
import com.yenot.atm01.core.domain.control.CommandResult
import com.yenot.atm01.core.domain.control.ControlCommand
import com.yenot.atm01.core.domain.control.InputOrigin
import com.yenot.atm01.core.domain.control.METERS_PER_NAUTICAL_MILE
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.data.settings.DataStoreSettingsRepository
import com.yenot.atm01.ui.main.MainScreenState
import com.yenot.atm01.ui.main.MainScreenViewModel
import com.yenot.atm01.ui.main.RadarUiState
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.events.*
import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.data.EventStore
import java.time.Duration
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsReadRecoveryTest {
    @Test fun onlyConfirmedRetentionPrunesHistory() = runBlocking {
        withTimeout(10000) {
            val reads = ControlledReads()
            val model = withContext(Dispatchers.Main.immediate) {
                MainScreenViewModel(MainScreenState(), reads.repository)
            }
            val cache = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            val dir = java.nio.file.Files.createTempDirectory(cache.toPath(), "retention").toFile()
            try {
                EventStore(dir).use { db ->
                    val owner = Journal(DataSourceType.REPLAY, "test")
                    val now = System.currentTimeMillis()
                    for (days in listOf(10L,31L)) {
                        val point = Fix("track", AircraftPosition(50.0,37.0,updatedAt = Instant.ofEpochSecond(days)), owner.source)
                        db.save(owner, Delta(emptyList(),listOf(point),emptyList()), now - Duration.ofDays(days).toMillis())
                    }
                    fun checkSize(size: Int) {
                        db.prune(now, model.confirmedRetention.value)
                        assertEquals(size, db.history(owner.session,"track",-1).size)
                    }
                    reads.attempts.receive()
                    reads.fail(IOException())
                    reads.retryDelays.receive()
                    model.settings.first { it != null }
                    checkSize(2)
                    reads.allowRetry()
                    reads.attempts.receive()
                    reads.publish(InstrumentSettings(historyRetention = Duration.ofDays(30)))
                    model.confirmedRetention.first { it == Duration.ofDays(30) }
                    checkSize(1)
                    reads.fail(IOException())
                    reads.retryDelays.receive()
                    model.confirmedRetention.first { it == null }
                    checkSize(1)
                    reads.allowRetry()
                    reads.attempts.receive()
                    reads.publish(InstrumentSettings())
                    model.confirmedRetention.first { it == Duration.ofDays(7) }
                    checkSize(0)
                }
            } finally {
                model.viewModelScope.cancel()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun sameViewModelRecoversAfterRepeatedInitialFailuresAndObservesLaterChanges() = runBlocking {
        withTimeout(5_000) {
            val reads = ControlledReads()
            val model = withContext(Dispatchers.Main.immediate) {
                MainScreenViewModel(MainScreenState(), reads.repository)
            }
            try {
                reads.attempts.receive()
                for (delay in listOf(250L, 500L, 1_000L, 2_000L, 4_000L, 4_000L)) {
                    reads.fail(IOException("Read temporarily unavailable"))
                    assertEquals(delay, reads.retryDelays.receive())
                    assertEquals(InstrumentSettings(), model.settings.first { it != null })
                    assertRadarRange(40, model)
                    assertTrue(reads.attempts.tryReceive().isFailure)
                    reads.allowRetry()
                    reads.attempts.receive()
                }

                val restored = InstrumentSettings(initialRangeMeters = 80 * METERS_PER_NAUTICAL_MILE, keepScreenOn = false)
                reads.publish(restored)
                assertEquals(restored, model.settings.first { it == restored })
                assertRadarRange(80, model)
                val changed = restored.copy(keepScreenOn = true)
                reads.publish(changed)
                assertEquals(changed, model.settings.first { it == changed })
            } finally {
                model.viewModelScope.cancel()
            }
        }
    }

    @Test
    fun usesConfirmedStartupRangeOnlyOnceEvenAfterLaterReadFailure() = withModel { reads, model ->
        val saved = settingsAt(80)
        reads.publish(saved)
        model.settings.first { it == saved }
        assertRadarRange(80, model)

        assertEquals(CommandResult.Executed, model.dispatch(zoom(1, InputOrigin.TOUCHSCREEN)))
        assertRadarRange(40, model)
        reads.fail(IOException("Later read failed"))
        reads.retryDelays.receive()
        model.settingsAvailable.first { !it }
        assertRadarRange(40, model)
        reads.allowRetry()
        reads.attempts.receive()

        val updated = settingsAt(160)
        reads.publish(updated)
        model.settings.first { it == updated }
        assertRadarRange(40, model)
    }

    @Test
    fun effectiveZoomFromAnyOriginSurvivesFirstConfirmedRead() = runBlocking {
        for (origin in InputOrigin.entries) {
            runWithModel { reads, model ->
                reads.failFirstRead(model)
                assertRadarRange(40, model)
                assertEquals(CommandResult.Executed, model.dispatch(zoom(1, origin)))

                val saved = settingsAt(80)
                reads.publish(saved)
                model.settings.first { it == saved }
                assertRadarRange(20, model)
            }
        }
    }

    @Test
    fun rejectedCommandAndZoomAtLimitDoNotPreventStartupRange() =
        withModel(MainScreenState(radar = RadarUiState(rangeMeters = METERS_PER_NAUTICAL_MILE))) { reads, model ->
            reads.failFirstRead(model)
            val unknownAircraft = request(ControlCommand.Radar.SelectAircraft("unknown"), InputOrigin.TOUCHSCREEN)
            assertTrue(model.dispatch(unknownAircraft) is CommandResult.Rejected)
            assertEquals(CommandResult.Executed, model.dispatch(zoom(1, InputOrigin.HARDWARE)))
            assertRadarRange(1, model)

            val saved = settingsAt(80)
            reads.publish(saved)
            model.settings.first { it == saved }
            assertRadarRange(80, model)
        }

    @Test
    fun concurrentStartupReadAndZoomAreEquivalentToOneOfTheTwoSerialOrders() = runBlocking {
        repeat(12) {
            runWithModel { reads, model ->
                reads.failFirstRead(model)
                val saved = settingsAt(80)
                val start = CompletableDeferred<Unit>()
                val read = async(Dispatchers.Default) { start.await(); reads.publish(saved) }
                val zoom = async(Dispatchers.Default) {
                    start.await()
                    model.dispatch(zoom(1, InputOrigin.HARDWARE))
                }
                start.complete(Unit)
                read.await()
                assertEquals(CommandResult.Executed, zoom.await())
                model.settings.first { it == saved }
                val finalRange = model.state.value.radar.rangeMeters
                assertTrue("Unexpected range: $finalRange", finalRange == meters(20) || finalRange == meters(40))
            }
        }
    }

    private fun withModel(
        initial: MainScreenState = MainScreenState(),
        test: suspend (ControlledReads, MainScreenViewModel) -> Unit
    ) = runBlocking { runWithModel(initial, test) }

    private suspend fun runWithModel(
        initial: MainScreenState = MainScreenState(),
        test: suspend (ControlledReads, MainScreenViewModel) -> Unit
    ) = withTimeout(5_000) {
        val reads = ControlledReads()
        val model = withContext(Dispatchers.Main.immediate) { MainScreenViewModel(initial, reads.repository) }
        try {
            reads.attempts.receive()
            test(reads, model)
        } finally {
            model.viewModelScope.cancel()
        }
    }

    private suspend fun ControlledReads.failFirstRead(model: MainScreenViewModel) {
        fail(IOException("First read failed"))
        retryDelays.receive()
        assertEquals(InstrumentSettings(), model.settings.first { it != null })
        allowRetry()
        attempts.receive()
    }

    private fun request(command: ControlCommand, origin: InputOrigin) = CommandRequest(command, origin, Instant.EPOCH)

    private fun zoom(steps: Int, origin: InputOrigin) = request(ControlCommand.Radar.ChangeZoom(steps), origin)

    private fun meters(nm: Int) = nm * METERS_PER_NAUTICAL_MILE

    private fun settingsAt(nm: Int) = InstrumentSettings(initialRangeMeters = meters(nm))

    private fun assertRadarRange(nm: Int, model: MainScreenViewModel) {
        assertEquals(meters(nm), model.state.value.radar.rangeMeters, 0.0)
    }

    @Test
    fun retainsLastValuesDuringLaterFailuresAndRestartsBackoffAfterSuccessfulReads() = runBlocking {
        withTimeout(5_000) {
            val reads = ControlledReads()
            val updates = reads.repository.settings.produceIn(this)
            try {
                reads.attempts.receive()
                reads.fail(IOException("Initial failure"))
                assertEquals(InstrumentSettings(), updates.receive())
                assertEquals(250L, reads.retryDelays.receive())
                reads.allowRetry()
                reads.attempts.receive()
                reads.fail(IOException("Still unavailable"))
                assertEquals(500L, reads.retryDelays.receive())
                reads.allowRetry()
                reads.attempts.receive()

                val saved = InstrumentSettings(initialRangeMeters = 148_160.0, keepScreenOn = false)
                reads.publish(saved)
                assertEquals(saved, updates.receive())
                reads.fail(IOException("Failed after a successful read"))
                assertEquals(250L, reads.retryDelays.receive())
                assertTrue(updates.tryReceive().isFailure)
                reads.allowRetry()
                reads.attempts.receive()

                val restored = saved.copy(initialRangeMeters = 18_520.0)
                reads.publish(restored)
                assertEquals(restored, updates.receive())
            } finally {
                updates.cancel()
            }
        }
    }

    @Test
    fun cancellingCollectionCancelsPendingRetry() = runBlocking {
        withTimeout(5_000) {
            val reads = ControlledReads()
            val observer = launch { reads.repository.settings.collect {} }
            reads.attempts.receive()
            reads.fail(IOException("Read failed"))
            assertEquals(250L, reads.retryDelays.receive())

            observer.cancelAndJoin()
            reads.allowRetry()
            assertTrue(reads.attempts.tryReceive().isFailure)
        }
    }

    @Test
    fun unexpectedFailuresAndCancellationAreNotRetriedOrConvertedToDefaults() = runBlocking {
        withTimeout(5_000) {
            for (failure in listOf(IllegalStateException("Unexpected failure"), CancellationException("Read cancelled"))) {
                val reads = ControlledReads()
                val result = async { runCatching { reads.repository.settings.first() } }
                reads.attempts.receive()
                reads.fail(failure)
                assertSame(failure, result.await().exceptionOrNull())
                assertTrue(reads.retryDelays.tryReceive().isFailure)
                assertTrue(reads.attempts.tryReceive().isFailure)
            }
        }
    }

    @Test fun startupWaitsForConfirmedCacheSizeAndAppliesOnlyOnce() = runBlocking {
        withTimeout(5000) {
            for (failFirst in listOf(false, true)) {
                val reads = ControlledReads()
                val model = withContext(Dispatchers.Main) { MainScreenViewModel(MainScreenState(), reads.repository) }
                val sizes = Channel<Int>(Channel.UNLIMITED)
                model.resizeTiles = { sizes.trySend(it) }
                val startup = launch(Dispatchers.Main) { model.applyStartupCacheSize() }
                try {
                    reads.attempts.receive()
                    if (failFirst) {
                        reads.fail(IOException("Not available yet"))
                        reads.retryDelays.receive()
                        assertEquals(512, model.settings.first { it != null }!!.cacheMiB)
                        withContext(Dispatchers.Main) { assertTrue(sizes.tryReceive().isFailure) }
                        reads.allowRetry()
                        reads.attempts.receive()
                    }
                    reads.publish(InstrumentSettings(cacheMiB = 256))
                    startup.join()
                    assertEquals(256, sizes.receive())
                    withContext(Dispatchers.Main) { model.applyStartupCacheSize() }
                    assertTrue(sizes.tryReceive().isFailure)
                } finally {
                    startup.cancel()
                    model.viewModelScope.cancel()
                }
            }
        }
    }

    private class ControlledReads : DataStore<Preferences> {
        val attempts = Channel<Unit>(Channel.UNLIMITED)
        val retryDelays = Channel<Long>(Channel.UNLIMITED)
        private val events = Channel<Result<Preferences>>(Channel.UNLIMITED)
        private val retryPermission = Channel<Unit>(Channel.UNLIMITED)

        val repository = DataStoreSettingsRepository(this) { delay ->
            retryDelays.send(delay)
            retryPermission.receive()
        }

        override val data = flow {
            attempts.send(Unit)
            while (true) emit(events.receive().getOrThrow())
        }

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            error("Read recovery must not write to the store")

        suspend fun publish(settings: InstrumentSettings) {
            events.send(
                Result.success(
                    preferencesOf(
                        androidx.datastore.preferences.core.stringPreferencesKey("history_retention") to settings.historyRetention.toString(),
                        doublePreferencesKey("initial_range_meters") to settings.initialRangeMeters,
                        androidx.datastore.preferences.core.intPreferencesKey("map_cache_mib") to settings.cacheMiB,
                        booleanPreferencesKey("keep_screen_on") to settings.keepScreenOn
                    )
                )
            )
        }

        suspend fun fail(failure: Throwable) {
            events.send(Result.failure(failure))
        }

        suspend fun allowRetry() {
            retryPermission.send(Unit)
        }
    }
}
