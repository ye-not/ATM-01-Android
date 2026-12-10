package com.yenot.atm01.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.ObservationCenter
import com.yenot.atm01.core.domain.settings.SettingsRepository
import com.yenot.atm01.core.domain.settings.SettingsSnapshot
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen

private val Context.instrumentSettingsStore by preferencesDataStore(
    name = "instrument_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

internal class DataStoreSettingsRepository(
    private val store: DataStore<Preferences>,
    private val waitBeforeRetry: suspend (Long) -> Unit = { delay(it) }
) : SettingsRepository {
    constructor(context: Context) : this(context.applicationContext.instrumentSettingsStore)

    override val snapshots: Flow<SettingsSnapshot> = flow {
        var lastKnown = defaults
        var retryDelayMillis = INITIAL_RETRY_DELAY_MILLIS

        store.data
            .map {
                lastKnown = it.toSettings()
                retryDelayMillis = INITIAL_RETRY_DELAY_MILLIS
                SettingsSnapshot(lastKnown, available = true)
            }
            .retryWhen { failure, _ ->
                if (failure !is IOException) return@retryWhen false
                emit(SettingsSnapshot(lastKnown, available = false))
                waitBeforeRetry(retryDelayMillis)
                retryDelayMillis = (retryDelayMillis * 2).coerceAtMost(MAX_RETRY_DELAY_MILLIS)
                true
            }
            .collect { emit(it) }
    }.distinctUntilChanged()

    override suspend fun update(transform: (InstrumentSettings) -> InstrumentSettings) {
        store.edit { preferences ->
            val settings = transform(preferences.toSettings())
            val center = settings.observationCenter
            if (center == null) {
                preferences.remove(Keys.latitude)
                preferences.remove(Keys.longitude)
            } else {
                preferences[Keys.latitude] = center.latitudeDegrees
                preferences[Keys.longitude] = center.longitudeDegrees
            }
            preferences[Keys.range] = settings.initialRangeMeters
            preferences[Keys.distance] = settings.distanceUnit.name
            preferences[Keys.altitude] = settings.altitudeUnit.name
            preferences[Keys.speed] = settings.speedUnit.name
            preferences[Keys.verticalSpeed] = settings.verticalSpeedUnit.name
            preferences[Keys.retention] = settings.historyRetention.toString()
            preferences[Keys.immersive] = settings.immersiveMode
            preferences[Keys.keepOn] = settings.keepScreenOn
        }
    }

    override suspend fun resetToDefaults() {
        store.edit { it.clear() }
    }
}

private const val INITIAL_RETRY_DELAY_MILLIS = 250L
private const val MAX_RETRY_DELAY_MILLIS = 4_000L
private val defaults = InstrumentSettings()

private fun Preferences.toSettings(): InstrumentSettings {
    val latitude = this[Keys.latitude]
    val longitude = this[Keys.longitude]
    val center = if (latitude != null && longitude != null) {
        runCatching { ObservationCenter(latitude, longitude) }.getOrNull()
    } else {
        null
    }
    val retention = this[Keys.retention]?.let { runCatching { Duration.parse(it) }.getOrNull() }
    val distanceUnit = enumOrDefault(Keys.distance, defaults.distanceUnit)
    return InstrumentSettings(
        observationCenter = center,
        initialRangeMeters = RadarRanges.storedMeters(this[Keys.range], distanceUnit),
        distanceUnit = distanceUnit,
        altitudeUnit = enumOrDefault(Keys.altitude, defaults.altitudeUnit),
        speedUnit = enumOrDefault(Keys.speed, defaults.speedUnit),
        verticalSpeedUnit = enumOrDefault(Keys.verticalSpeed, defaults.verticalSpeedUnit),
        historyRetention = retention?.takeUnless { it.isZero || it.isNegative } ?: defaults.historyRetention,
        immersiveMode = this[Keys.immersive] ?: defaults.immersiveMode,
        keepScreenOn = this[Keys.keepOn] ?: defaults.keepScreenOn
    )
}

private inline fun <reified T : Enum<T>> Preferences.enumOrDefault(key: Preferences.Key<String>, default: T): T =
    enumValues<T>().firstOrNull { it.name == this[key] } ?: default

private object Keys {
    val latitude = doublePreferencesKey("center_latitude_degrees")
    val longitude = doublePreferencesKey("center_longitude_degrees")
    val range = doublePreferencesKey("initial_range_meters")
    val distance = stringPreferencesKey("distance_unit")
    val altitude = stringPreferencesKey("altitude_unit")
    val speed = stringPreferencesKey("speed_unit")
    val verticalSpeed = stringPreferencesKey("vertical_speed_unit")
    val retention = stringPreferencesKey("history_retention")
    val immersive = booleanPreferencesKey("immersive_mode")
    val keepOn = booleanPreferencesKey("keep_screen_on")
}
