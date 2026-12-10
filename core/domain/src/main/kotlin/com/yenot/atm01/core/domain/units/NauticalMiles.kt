package com.yenot.atm01.core.domain.units

const val METERS_PER_NAUTICAL_MILE = 1_852.0

fun nauticalMilesToMeters(nauticalMiles: Double): Double = nauticalMiles * METERS_PER_NAUTICAL_MILE

fun metersToNauticalMiles(meters: Double): Double = meters / METERS_PER_NAUTICAL_MILE
