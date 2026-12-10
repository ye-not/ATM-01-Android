package com.yenot.atm01.core.domain.control

import com.yenot.atm01.core.domain.settings.DistanceUnit
import kotlin.math.abs

const val METERS_PER_NAUTICAL_MILE = com.yenot.atm01.core.domain.units.METERS_PER_NAUTICAL_MILE

object RadarRanges {
    const val DEFAULT_METERS = 40 * METERS_PER_NAUTICAL_MILE
    private val nautical = listOf(1, 2, 5, 10, 20, 40, 80, 160, 320)
        .map { it * METERS_PER_NAUTICAL_MILE }
    private val metric = listOf(2, 4, 10, 20, 40, 80, 160, 320, 640).map { it * 1000.0 }

    fun optionsMeters(unit: DistanceUnit): List<Double> = when (unit) {
        DistanceUnit.NM -> nautical
        DistanceUnit.KM -> metric
    }

    /** Resolve equal physical distances in favor of the larger range. */
    fun closestMeters(rangeMeters: Double, unit: DistanceUnit): Double {
        require(rangeMeters.isFinite() && rangeMeters > 0.0)
        val values = optionsMeters(unit)
        if (rangeMeters >= values.last()) return values.last()
        return values.minWith(compareBy<Double> { abs(it - rangeMeters) }.thenByDescending { it })
    }

    fun storedMeters(rangeMeters: Double?, unit: DistanceUnit): Double =
        closestMeters(rangeMeters?.takeIf { it in nautical || it in metric } ?: DEFAULT_METERS, unit)

    fun canZoomIn(rangeMeters: Double, unit: DistanceUnit): Boolean = rangeMeters > optionsMeters(unit).first()

    fun canZoomOut(rangeMeters: Double, unit: DistanceUnit): Boolean = rangeMeters < optionsMeters(unit).last()

    fun change(rangeMeters: Double, steps: Int, unit: DistanceUnit): Double {
        val values = optionsMeters(unit)
        val index = values.indexOf(rangeMeters)
        require(index >= 0)
        val nextIndex = (index.toLong() - steps).coerceIn(0L, values.lastIndex.toLong())
        return values[nextIndex.toInt()]
    }
}
