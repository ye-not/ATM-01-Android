package com.yenot.atm01.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.domain.radar.RadarFilters
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.ObservationCenter
import com.yenot.atm01.core.domain.settings.RadarPreferences
import com.yenot.atm01.core.domain.settings.SettingsRepository
import com.yenot.atm01.core.domain.settings.SettingsSnapshot
import java.io.IOException
import com.yenot.atm01.core.domain.settings.MAX_HISTORY_RETENTION
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen

private val Context.instrumentSettingsStore by preferencesDataStore(
    name = "instrument_settings",
    corruptionHandler = ReplaceFileCorruptionHandler {
        // Preserve the distinction between first use and an unreadable retention policy.
        androidx.datastore.preferences.core.preferencesOf(Keys.retention to "unknown")
    }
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
                val retention = it.readRetention()
                lastKnown = it.toSettings(retention)
                retryDelayMillis = INITIAL_RETRY_DELAY_MILLIS
                SettingsSnapshot(lastKnown, available = true, retentionValid = retention != null)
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

    override suspend fun update(transform: (InstrumentSettings) -> InstrumentSettings) = save(false, transform)

    override suspend fun updateWithRetention(transform: (InstrumentSettings) -> InstrumentSettings) = save(true, transform)

    private suspend fun save(confirmRetention: Boolean, transform: (InstrumentSettings) -> InstrumentSettings) {
        store.edit { preferences ->
            val retention = preferences.readRetention()
            val settings = transform(preferences.toSettings(retention))
            val center = settings.observationCenter
            if (center == null) {
                preferences.remove(Keys.latitude)
                preferences.remove(Keys.longitude)
            } else {
                preferences[Keys.latitude] = center.latitudeDegrees
                preferences[Keys.longitude] = center.longitudeDegrees
            }
            preferences[Keys.navAirports] = settings.navAirports
            preferences[Keys.geoAirports] = settings.geoAirports
            preferences[Keys.mapProfile] = settings.mapProfile.name
            preferences[Keys.cache] = settings.cacheMiB
            preferences[Keys.auto] = settings.autoLive
            preferences[Keys.range] = settings.initialRangeMeters
            preferences[Keys.distance] = settings.distanceUnit.name
            preferences[Keys.animation] = settings.vectorAnimation
            preferences[Keys.altitude] = settings.altitudeUnit.name
            preferences[Keys.speed] = settings.speedUnit.name
            preferences[Keys.verticalSpeed] = settings.verticalSpeedUnit.name
            if (confirmRetention || retention != null) {
                preferences[Keys.retention] = settings.historyRetention.toString()
            }
            preferences[Keys.immersive] = settings.immersiveMode
            preferences[Keys.keepOn] = settings.keepScreenOn
            val radar = settings.radar
            preferences[Keys.tagMode] = radar.dataTagMode.name
            preferences[Keys.vectorMode] = radar.vectorMode.name
            preferences[Keys.trailMode] = radar.trailMode.name
            preferences[Keys.showAirborne] = radar.filters.showAirborne
            preferences[Keys.showGround] = radar.filters.showGround
            val minimum = radar.filters.minimumAltitudeMeters
            val maximum = radar.filters.maximumAltitudeMeters
            if (minimum == null) preferences.remove(Keys.minimumAltitude) else preferences[Keys.minimumAltitude] = minimum
            if (maximum == null) preferences.remove(Keys.maximumAltitude) else preferences[Keys.maximumAltitude] = maximum
            preferences[Keys.alertRadius] = radar.alertRadius.name
        }
    }

    override suspend fun resetToDefaults() {
        store.edit { it.clear() }
    }
}

private const val INITIAL_RETRY_DELAY_MILLIS = 250L
private const val MAX_RETRY_DELAY_MILLIS = 4_000L
private val defaults = InstrumentSettings()

private fun Preferences.readRetention(): Duration? {
    val raw = this[Keys.retention] ?: return defaults.historyRetention
    return runCatching { Duration.parse(raw) }.getOrNull()
        ?.takeIf { it >= Duration.ofMillis(1) }?.coerceAtMost(MAX_HISTORY_RETENTION)
}

private fun Preferences.toSettings(retention: Duration? = readRetention()): InstrumentSettings {
    val latitude = this[Keys.latitude]
    val longitude = this[Keys.longitude]
    val center = if (latitude != null && longitude != null) {
        runCatching { ObservationCenter(latitude, longitude) }.getOrNull()
    } else {
        null
    }
    val distanceUnit = enumOrDefault(Keys.distance, defaults.distanceUnit)
    val showGround = this[Keys.showGround] ?: defaults.radar.filters.showGround
    val showAirborne = this[Keys.showAirborne] ?: defaults.radar.filters.showAirborne
    val filters = RadarFilters(showGround,
        this[Keys.minimumAltitude]?.takeIf { it.isFinite() },
        this[Keys.maximumAltitude]?.takeIf { it.isFinite() }, showAirborne)
    return InstrumentSettings(
        observationCenter = center,
        navAirports = this[Keys.navAirports] ?: defaults.navAirports,
        geoAirports = this[Keys.geoAirports] ?: defaults.geoAirports,
        mapProfile = enumOrDefault(Keys.mapProfile, defaults.mapProfile),
        cacheMiB = this[Keys.cache]?.takeIf { it in setOf(256,512,1024,2048,5120) } ?: defaults.cacheMiB,
        autoLive = this[Keys.auto] ?: true,
        initialRangeMeters = RadarRanges.storedMeters(this[Keys.range], distanceUnit),
        distanceUnit = distanceUnit,
        vectorAnimation = this[Keys.animation] ?: true,
        altitudeUnit = enumOrDefault(Keys.altitude, defaults.altitudeUnit),
        speedUnit = enumOrDefault(Keys.speed, defaults.speedUnit),
        verticalSpeedUnit = enumOrDefault(Keys.verticalSpeed, defaults.verticalSpeedUnit),
        historyRetention = retention ?: defaults.historyRetention,
        immersiveMode = this[Keys.immersive] ?: defaults.immersiveMode,
        keepScreenOn = this[Keys.keepOn] ?: defaults.keepScreenOn,
        radar = RadarPreferences(
            dataTagMode = enumOrDefault(Keys.tagMode, defaults.radar.dataTagMode),
            vectorMode = enumOrDefault(Keys.vectorMode, defaults.radar.vectorMode),
            trailMode = enumOrDefault(Keys.trailMode, defaults.radar.trailMode),
            filters = filters.takeIf { it.isValid } ?: RadarFilters(showGround, showAirborne = showAirborne),
            alertRadius = enumOrDefault(Keys.alertRadius, defaults.radar.alertRadius)
        )
    )
}

private inline fun <reified T : Enum<T>> Preferences.enumOrDefault(key: Preferences.Key<String>, default: T): T =
    enumValues<T>().firstOrNull { it.name == this[key] } ?: default

private object Keys {
    val navAirports = booleanPreferencesKey("nav_airports")
    val geoAirports = booleanPreferencesKey("geo_airports")
    val mapProfile = stringPreferencesKey("map_profile")
    val cache = androidx.datastore.preferences.core.intPreferencesKey("map_cache_mib")
    val latitude = doublePreferencesKey("center_latitude_degrees")
    val longitude = doublePreferencesKey("center_longitude_degrees")
    val range = doublePreferencesKey("initial_range_meters")
    val distance = stringPreferencesKey("distance_unit")
    val auto = booleanPreferencesKey("auto_live")
    val animation = booleanPreferencesKey("vector_animation")
    val altitude = stringPreferencesKey("altitude_unit")
    val speed = stringPreferencesKey("speed_unit")
    val verticalSpeed = stringPreferencesKey("vertical_speed_unit")
    val retention = stringPreferencesKey("history_retention")
    val immersive = booleanPreferencesKey("immersive_mode")
    val keepOn = booleanPreferencesKey("keep_screen_on")
    val tagMode = stringPreferencesKey("radar_tag_mode")
    val vectorMode = stringPreferencesKey("radar_vector_mode")
    val trailMode = stringPreferencesKey("radar_trail_mode")
    val showAirborne = booleanPreferencesKey("radar_show_airborne")
    val showGround = booleanPreferencesKey("radar_show_ground")
    val minimumAltitude = doublePreferencesKey("radar_min_altitude_meters")
    val maximumAltitude = doublePreferencesKey("radar_max_altitude_meters")
    val alertRadius = stringPreferencesKey("radar_alert_radius")
}
