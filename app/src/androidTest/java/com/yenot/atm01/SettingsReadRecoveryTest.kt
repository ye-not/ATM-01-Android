package com.yenot.atm01

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.data.settings.DataStoreSettingsRepository
import com.yenot.atm01.ui.main.MainScreenState
import com.yenot.atm01.ui.main.MainScreenViewModel
import java.io.IOException
import kotlinx.coroutines.CancellationException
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
                    assertTrue(reads.attempts.tryReceive().isFailure)
                    reads.allowRetry()
                    reads.attempts.receive()
                }

                val restored = InstrumentSettings(initialRangeMeters = 37_040.0, keepScreenOn = false)
                reads.publish(restored)
                assertEquals(restored, model.settings.first { it == restored })
                val changed = restored.copy(keepScreenOn = true)
                reads.publish(changed)
                assertEquals(changed, model.settings.first { it == changed })
            } finally {
                model.viewModelScope.cancel()
            }
        }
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
                        doublePreferencesKey("initial_range_meters") to settings.initialRangeMeters,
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
