package com.yenot.atm01

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.radar.AlertRadius
import com.yenot.atm01.core.domain.radar.RadarFilters
import com.yenot.atm01.core.domain.radar.RadarTrailMode
import com.yenot.atm01.core.domain.radar.RadarVectorMode
import com.yenot.atm01.core.domain.settings.AltitudeUnit
import com.yenot.atm01.core.domain.settings.RadarPreferences
import com.yenot.atm01.core.domain.settings.DistanceUnit
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.ObservationCenter
import com.yenot.atm01.core.domain.settings.SpeedUnit
import com.yenot.atm01.core.domain.settings.VerticalSpeedUnit
import com.yenot.atm01.data.settings.DataStoreSettingsRepository
import com.yenot.atm01.core.domain.events.*
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.data.EventStore
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsRepositoryTest {
    @Test fun unrelatedWritesDoNotConfirmFallbackEvenAfterRestart() = runBlocking {
        withFile { file ->
            val owner = Journal(DataSourceType.REPLAY, "test")
            val now = System.currentTimeMillis()
            val point = Fix("track", AircraftPosition(50.0,37.0,updatedAt = java.time.Instant.EPOCH), owner.source)
            EventStore(file.parentFile!!).use {
                it.save(owner, Delta(emptyList(),listOf(point),emptyList()), now - Duration.ofDays(10).toMillis())
            }
            suspend fun checkHistory(repository: DataStoreSettingsRepository, expected: Int) {
                EventStore(file.parentFile!!).use {
                    it.prune(now, repository.snapshots.first().confirmedRetention)
                    assertEquals(expected, it.history(owner.session,"track",-1).size)
                }
            }
            val job = SupervisorJob()
            try {
                val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
                val key = stringPreferencesKey("history_retention")
                store.edit { it[key] = "malformed" }
                val repository = DataStoreSettingsRepository(store)
                repository.update { it.copy(mapProfile = com.yenot.atm01.core.domain.maps.MapProfile.OFF) }
                assertEquals("malformed", store.data.first()[key])
                assertEquals(false, repository.snapshots.first().retentionValid)
                checkHistory(repository, 1)
                repository.update { it.copy(keepScreenOn = !it.keepScreenOn) }
                assertEquals("malformed", store.data.first()[key])
            } finally { job.cancelAndJoin() }
            withStore(file) { repository ->
                assertEquals(false, repository.snapshots.first().retentionValid)
                checkHistory(repository, 1)
                repository.updateWithRetention { it.copy(historyRetention = Duration.ofDays(7)) }
            }
            withStore(file) { repository ->
                assertEquals(true, repository.snapshots.first().retentionValid)
                checkHistory(repository, 0)
                repository.update { it.copy(historyRetention = Duration.ofDays(30)) }
                repository.update { it.copy(keepScreenOn = !it.keepScreenOn) }
                assertEquals(Duration.ofDays(30), repository.snapshots.first().settings.historyRetention)
            }
        }
    }

    @Test
    fun mapsTheLegacyNauticalRangeToTheStoredMetricUnitWithoutDiscardingSettings() = runBlocking {
        withFile { file ->
            val job = SupervisorJob()
            try {
                val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
                store.edit {
                    it[doublePreferencesKey("center_latitude_degrees")] = 35.0
                    it[doublePreferencesKey("center_longitude_degrees")] = -150.0
                    it[doublePreferencesKey("initial_range_meters")] = 74_080.0
                    it[stringPreferencesKey("distance_unit")] = "KM"
                    it[booleanPreferencesKey("keep_screen_on")] = false
                }
                val migrated = DataStoreSettingsRepository(store).settings.first()
                assertEquals(InstrumentSettings(
                    observationCenter = ObservationCenter(35.0, -150.0),
                    initialRangeMeters = 80_000.0,
                    distanceUnit = DistanceUnit.KM,
                    keepScreenOn = false
                ), migrated)
                assertEquals(74_080.0, store.data.first()[doublePreferencesKey("initial_range_meters")])
            } finally {
                job.cancelAndJoin()
            }
        }
    }
    @Test
    fun defaultValuesAndEveryFieldSurviveReopeningTheStore() = runBlocking {
        val configured = InstrumentSettings(
            observationCenter = ObservationCenter(0.0, 22.0),
            initialRangeMeters = 40_000.0,
            distanceUnit = DistanceUnit.KM,
            altitudeUnit = AltitudeUnit.M,
            speedUnit = SpeedUnit.KMH,
            verticalSpeedUnit = VerticalSpeedUnit.MPS,
            historyRetention = Duration.ofDays(12),
            mapProfile = com.yenot.atm01.core.domain.maps.MapProfile.NAV,
            autoLive = false,
            cacheMiB = 5120,
            immersiveMode = false,
            keepScreenOn = false,
            radar = RadarPreferences(DataTagMode.FULL, RadarVectorMode.OFF, RadarTrailMode.MINUTES_15,
                RadarFilters(false, -30.48, 304.8), AlertRadius.NM_25)
        )
        withFile { file ->
            withStore(file) { repository ->
                assertEquals(InstrumentSettings(), repository.settings.first())
                repository.update { configured }
            }
            withStore(file) { repository ->
                assertEquals(configured, repository.settings.first())
                repository.update { configured.copy(mapProfile = com.yenot.atm01.core.domain.maps.MapProfile.OFF) }
            }
            withStore(file) { repository ->
                assertEquals(com.yenot.atm01.core.domain.maps.MapProfile.OFF,repository.settings.first().mapProfile)
            }
        }
    }

    @Test
    fun observesAtomicCoordinateChangesRemovalAndReset() = runBlocking {
        withFile { file ->
            withStore(file) { repository ->
                withTimeout(5_000) {
                    val changes = repository.settings.produceIn(this)
                    try {
                        assertEquals(InstrumentSettings(), changes.receive())
                        val firstCenter = ObservationCenter(12.0, 34.0)
                        val secondCenter = ObservationCenter(56.0, 78.0)
                        val first = InstrumentSettings(observationCenter = firstCenter, initialRangeMeters = 18_520.0)
                        val second = first.copy(observationCenter = secondCenter)
                        repository.update { it.copy(observationCenter = firstCenter, initialRangeMeters = 18_520.0) }
                        assertEquals(first, changes.receive())
                        repository.update { it.copy(observationCenter = secondCenter) }
                        assertEquals(second, changes.receive())
                        repository.update { it.copy(observationCenter = null) }
                        assertEquals(second.copy(observationCenter = null), changes.receive())
                        repository.resetToDefaults()
                        assertEquals(InstrumentSettings(), changes.receive())
                    } finally {
                        changes.cancel()
                    }
                }
            }
            withStore(file) { repository ->
                assertEquals(InstrumentSettings(), repository.settings.first())
            }
        }
    }

    @Test
    fun fallsBackForIncompleteCoordinatesAndInvalidStoredValues() = runBlocking {
        withFile { file ->
            val job = SupervisorJob()
            try {
                val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
                store.edit {
                    it[doublePreferencesKey("center_latitude_degrees")] = 35.0
                    it[doublePreferencesKey("initial_range_meters")] = 500.0
                    it[stringPreferencesKey("distance_unit")] = "invalid"
                    it[stringPreferencesKey("history_retention")] = "PT0S"
                    it[booleanPreferencesKey("keep_screen_on")] = false
                }
                assertEquals(
                    InstrumentSettings(keepScreenOn = false),
                    DataStoreSettingsRepository(store).settings.first()
                )
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun ignoresInvalidNewKeysAndRemovesDisabledBoundsWithoutResettingOtherSettings() = runBlocking {
        withFile { file ->
            val job = SupervisorJob()
            try {
                val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
                val key = stringPreferencesKey("history_retention")
                store.edit { it[key] = "PT9223372036854775807S" }
                val capped = DataStoreSettingsRepository(store).settings.first().historyRetention
                assertEquals(Long.MAX_VALUE / 86400000L, capped.toMillis() / 86400000L)
                store.edit { it[key] = "malformed" }
                assertEquals(false, DataStoreSettingsRepository(store).snapshots.first().retentionValid)
                val min = doublePreferencesKey("radar_min_altitude_meters")
                val max = doublePreferencesKey("radar_max_altitude_meters")
                store.edit {
                    it[min] = 100.0
                    it[max] = 50.0
                    it[stringPreferencesKey("radar_alert_radius")] = "unknown"
                    it[booleanPreferencesKey("radar_show_ground")] = false
                    it[booleanPreferencesKey("keep_screen_on")] = false
                }
                val repository = DataStoreSettingsRepository(store)
                val decoded = repository.settings.first()
                assertEquals(InstrumentSettings(keepScreenOn = false,
                    radar = RadarPreferences(filters = RadarFilters(showGround = false))), decoded)
                store.edit { it[booleanPreferencesKey("radar_show_ground")] = true }
                assertEquals(RadarFilters(), repository.settings.first().radar.filters)
                val groundOnly = RadarFilters(true, -30.48, null, showAirborne = false)
                repository.update { it.copy(radar = it.radar.copy(filters = groundOnly)) }
                assertEquals(groundOnly, DataStoreSettingsRepository(store).settings.first().radar.filters)
                assertEquals(-30.48, store.data.first()[min])
                assertEquals(null, store.data.first()[max])
                repository.resetToDefaults()
                assertEquals(InstrumentSettings(), repository.settings.first())
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    private suspend fun withStore(file: File, block: suspend (DataStoreSettingsRepository) -> Unit) {
        val job = SupervisorJob()
        try {
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
            block(DataStoreSettingsRepository(store))
        } finally {
            job.cancelAndJoin()
        }
    }

    private suspend fun withFile(block: suspend (File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File.createTempFile("settings", null, context.cacheDir)
        check(directory.delete() && directory.mkdir())
        try {
            block(File(directory, "test.preferences_pb"))
        } finally {
            directory.deleteRecursively()
        }
    }
}
