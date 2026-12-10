package com.yenot.atm01.core.domain.control

const val METERS_PER_NAUTICAL_MILE = com.yenot.atm01.core.domain.units.METERS_PER_NAUTICAL_MILE

object RadarRanges {
    const val DEFAULT_METERS = 40 * METERS_PER_NAUTICAL_MILE
    private val values = listOf(5, 10, 20, 40, 80, 160, 320)
        .map { it * METERS_PER_NAUTICAL_MILE }

    operator fun contains(rangeMeters: Double): Boolean = rangeMeters in values

    fun optionsMeters(): List<Double> = values.toList()

    fun canZoomIn(rangeMeters: Double): Boolean = rangeMeters > values.first()

    fun canZoomOut(rangeMeters: Double): Boolean = rangeMeters < values.last()

    fun change(rangeMeters: Double, steps: Int): Double {
        val index = values.indexOf(rangeMeters)
        require(index >= 0)
        val nextIndex = (index.toLong() - steps).coerceIn(0L, values.lastIndex.toLong())
        return values[nextIndex.toInt()]
    }
}
