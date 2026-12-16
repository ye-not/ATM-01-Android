package com.yenot.atm01.core.domain.settings

import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.model.GeoPoint
import java.time.Duration

data class ObservationCenter(val latitudeDegrees: Double, val longitudeDegrees: Double) {
    val coordinates = GeoPoint(latitudeDegrees, longitudeDegrees)
}

enum class DistanceUnit { NM, KM }
enum class AltitudeUnit { AUTO, FL, FT, M;
    val filterUnit get() = if (this == M) M else FT
}
enum class SpeedUnit { KT, KMH }
enum class VerticalSpeedUnit { FPM, MPS }

const val MAX_HISTORY_DAYS = Long.MAX_VALUE / 86_400_000L
val MAX_HISTORY_RETENTION: Duration = Duration.ofDays(MAX_HISTORY_DAYS)

data class InstrumentSettings(
    val observationCenter: ObservationCenter? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.NM,
    val initialRangeMeters: Double = RadarRanges.closestMeters(RadarRanges.DEFAULT_METERS, distanceUnit),
    val altitudeUnit: AltitudeUnit = AltitudeUnit.AUTO,
    val speedUnit: SpeedUnit = SpeedUnit.KT,
    val verticalSpeedUnit: VerticalSpeedUnit = VerticalSpeedUnit.FPM,
    val historyRetention: Duration = Duration.ofDays(7),
    val immersiveMode: Boolean = true,
    val keepScreenOn: Boolean = true,
    val radar: RadarPreferences = RadarPreferences(filters = com.yenot.atm01.core.domain.radar.RadarFilters(showGround = false)),
    val navAirports: Boolean = true,
    val geoAirports: Boolean = false,
    val mapProfile: com.yenot.atm01.core.domain.maps.MapProfile = com.yenot.atm01.core.domain.maps.MapProfile.NAV,
    val cacheMiB: Int = 512,
    val autoLive: Boolean = true,
    val vectorAnimation: Boolean = true
) {
    init {
        require(cacheMiB in setOf(256,512,1024,2048,5120))
        require(initialRangeMeters in RadarRanges.optionsMeters(distanceUnit))
        require(historyRetention >= Duration.ofMillis(1) && historyRetention <= MAX_HISTORY_RETENTION)
    }
}
