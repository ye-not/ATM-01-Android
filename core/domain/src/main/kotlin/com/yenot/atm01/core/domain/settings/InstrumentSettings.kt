package com.yenot.atm01.core.domain.settings

import com.yenot.atm01.core.domain.control.RadarRanges
import java.time.Duration

data class ObservationCenter(val latitudeDegrees: Double, val longitudeDegrees: Double) {
    init {
        require(latitudeDegrees in -90.0..90.0)
        require(longitudeDegrees in -180.0..180.0)
    }
}

enum class DistanceUnit { NM, KM }
enum class AltitudeUnit { FT, M }
enum class SpeedUnit { KT, KMH }
enum class VerticalSpeedUnit { FPM, MPS }

data class InstrumentSettings(
    val observationCenter: ObservationCenter? = null,
    val initialRangeMeters: Double = RadarRanges.DEFAULT_METERS,
    val distanceUnit: DistanceUnit = DistanceUnit.NM,
    val altitudeUnit: AltitudeUnit = AltitudeUnit.FT,
    val speedUnit: SpeedUnit = SpeedUnit.KT,
    val verticalSpeedUnit: VerticalSpeedUnit = VerticalSpeedUnit.FPM,
    val historyRetention: Duration = Duration.ofDays(7),
    val immersiveMode: Boolean = true,
    val keepScreenOn: Boolean = true
) {
    init {
        require(initialRangeMeters in RadarRanges)
        require(!historyRetention.isNegative && !historyRetention.isZero)
    }
}
