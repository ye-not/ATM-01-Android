package com.yenot.atm01

import androidx.lifecycle.viewModelScope
import com.yenot.atm01.core.domain.control.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.SettingsRepository
import com.yenot.atm01.core.domain.settings.SettingsSnapshot
import com.yenot.atm01.ui.main.MainScreenState
import com.yenot.atm01.ui.main.MainScreenViewModel
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsEditorTest {
    @Test
    fun keepsDraftAfterWriteFailureAndRejectsDuplicateApply() = withEditor { model, store ->
        onMain {
            model.openSettings()
            model.editSettings { it.copy(historyDays = "21") }
            model.applySettings()
            model.applySettings()
        }
        store.writes.receive()
        assertTrue(model.editor.value!!.saving)
        assertTrue(store.writes.tryReceive().isFailure)

        store.finishWrite.send(false)
        val failed = model.editor.first { it?.saveError != null }!!
        assertEquals("21", failed.draft?.historyDays)
        assertFalse(failed.saving)

        onMain { model.applySettings() }
        store.writes.receive()
        store.finishWrite.send(true)
        model.editor.first { it == null }
        assertEquals(21L, store.snapshots.value.settings.historyRetention.toDays())
    }

    @Test
    fun waitsForConfirmedReadAndRefusesToOverwriteExternalChanges() = withEditor(available = false) { model, store ->
        onMain {
            model.openSettings()
            model.applySettings()
        }
        assertNull(model.editor.value?.draft)
        assertTrue(store.writes.tryReceive().isFailure)

        val confirmed = InstrumentSettings(distanceUnit = DistanceUnit.KM)
        store.snapshots.value = SettingsSnapshot(confirmed, available = true)
        model.editor.first { it?.draft != null }
        onMain { model.editSettings { it.copy(historyDays = "21") } }
        store.snapshots.value = SettingsSnapshot(confirmed, available = false)
        model.settingsAvailable.first { !it }
        onMain { model.applySettings() }
        assertTrue(store.writes.tryReceive().isFailure)

        val newer = confirmed.copy(keepScreenOn = false)
        store.snapshots.value = SettingsSnapshot(newer, available = true)
        model.settingsAvailable.first { it }
        onMain { model.applySettings() }
        store.writes.receive()
        store.finishWrite.send(true)
        val conflicted = model.editor.first { it?.saveError != null }
        assertEquals("21", conflicted?.draft?.historyDays)
        assertEquals(newer, store.snapshots.value.settings)
    }

    @Test fun failedMapCommandUsesPreferenceNotification() = withEditor { model, store ->
        assertTrue(RadarInputMapper.MAP in radarPreferenceControls)
        kotlinx.coroutines.coroutineScope {
            val result = async {
                model.dispatch(CommandRequest(ControlCommand.Radar.CycleMap, InputOrigin.TOUCHSCREEN, java.time.Instant.now()))
            }
            store.writes.receive()
            store.finishWrite.send(false)
            assertEquals(CommandResult.Rejected("Map profile not saved"), result.await())
            assertEquals(InstrumentSettings().mapProfile, model.state.value.radar.mapProfile)
        }
    }

    @Test fun applyWinsOverDelayedStartup() = withEditor { model, store ->
        val sizes = mutableListOf<Int>()
        onMain {
            model.resizeTiles = { sizes.add(it) }
            model.openSettings()
            model.editSettings { it.copy(values = it.values.copy(cacheMiB = 256)) }
            model.applySettings()
        }
        store.writes.receive()
        store.finishWrite.send(true)
        model.editor.first { it == null }
        withContext(Dispatchers.Main) { model.applyStartupCacheSize() }
        assertEquals(listOf(256), sizes)
    }

    @Test fun partialApplyReportsEachFailureAndRetriesOnlyPendingWork() = withEditor { model, store ->
        var cleared = 0
        onMain {
            model.openSettings()
            model.editSettings { it.copy(values = it.values.copy(cacheMiB = 256), clearCache = true,
                homeAuto = false, homeLat = "0", homeLon = "0") }
            model.resizeTiles = { throw IOException() }
            model.clearTiles = { throw IOException() }
        }
        suspend fun attempt(expected: String) {
            onMain { model.applySettings() }
            store.writes.receive()
            store.finishWrite.send(true)
            val state = model.editor.first { it?.saveError != null }!!
            assertTrue(state.saveError!!.contains("General settings saved. $expected"))
            assertEquals(256, store.snapshots.value.settings.cacheMiB)
            assertFalse(state.saving)
        }
        attempt("Cache size")
        onMain { model.resizeTiles = { assertEquals(256, it) } }
        attempt("Cache clear")
        onMain { model.clearTiles = { cleared++ } }
        attempt("HOME not saved")
        assertFalse(model.editor.value!!.draft!!.clearCache)
        attempt("HOME not saved")
        assertEquals(1, cleared)
    }

    private fun withEditor(
        available: Boolean = true,
        test: suspend (MainScreenViewModel, TestSettingsRepository) -> Unit
    ) = runBlocking {
        withTimeout(5_000) {
            val store = TestSettingsRepository(available)
            val model = onMain { MainScreenViewModel(MainScreenState(), store) }
            try {
                model.settings.first { it != null }
                test(model, store)
            } finally {
                model.viewModelScope.cancel()
            }
        }
    }

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main.immediate) { block() }

    private class TestSettingsRepository(available: Boolean) : SettingsRepository {
        override val snapshots = MutableStateFlow(SettingsSnapshot(InstrumentSettings(), available))
        val writes = Channel<Unit>(Channel.UNLIMITED)
        val finishWrite = Channel<Boolean>(Channel.UNLIMITED)

        override suspend fun update(transform: (InstrumentSettings) -> InstrumentSettings) {
            writes.send(Unit)
            if (!finishWrite.receive()) throw IOException("Injected write failure")
            snapshots.value = SettingsSnapshot(transform(snapshots.value.settings), available = true)
        }

        override suspend fun resetToDefaults() = error("Reset must only edit the draft")
    }
}
