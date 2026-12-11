package com.yenot.atm01.core.domain.settings

import com.yenot.atm01.core.domain.control.RadarRanges
import com.yenot.atm01.core.model.GeoPoint
import java.time.Duration

data class ObservationCenter(val latitudeDegrees: Double, val longitudeDegrees: Double) {
    val coordinates = GeoPoint(latitudeDegrees, longitudeDegrees)
}

enum class DistanceUnit { NM, KM }
enum class AltitudeUnit { FT, M }
enum class SpeedUnit { KT, KMH }
enum class VerticalSpeedUnit { FPM, MPS }

data class InstrumentSettings(
    val observationCenter: ObservationCenter? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.NM,
    val initialRangeMeters: Double = RadarRanges.closestMeters(RadarRanges.DEFAULT_METERS, distanceUnit),
    val altitudeUnit: AltitudeUnit = AltitudeUnit.FT,
    val speedUnit: SpeedUnit = SpeedUnit.KT,
    val verticalSpeedUnit: VerticalSpeedUnit = VerticalSpeedUnit.FPM,
    val historyRetention: Duration = Duration.ofDays(7),
    val immersiveMode: Boolean = true,
    val keepScreenOn: Boolean = true,
    val radar: RadarPreferences = RadarPreferences()
) {
    init {
        require(initialRangeMeters in RadarRanges.optionsMeters(distanceUnit))
        require(!historyRetention.isNegative && !historyRetention.isZero)
    }
}
