package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.geo.PlanePoint
import kotlin.math.hypot

/** Screen coordinates in pixels relative to the top-left corner, with positive Y pointing down. */
data class ScreenPoint(val xPixels: Double, val yPixels: Double) {
    init {
        require(xPixels.isFinite() && yPixels.isFinite()) { "Screen coordinates must be finite" }
    }
}

/** Maps the radar plane to a rectangular screen area with a uniform scale. */
class RadarViewport(
    val widthPixels: Double,
    val heightPixels: Double,
    val rangeMeters: Double
) {
    init {
        require(widthPixels.isFinite() && widthPixels > 0.0) { "Viewport width must be finite and positive" }
        require(heightPixels.isFinite() && heightPixels > 0.0) { "Viewport height must be finite and positive" }
        require(rangeMeters.isFinite() && rangeMeters > 0.0) { "Radar range must be finite and positive" }
    }

    val center = ScreenPoint(widthPixels / 2.0, heightPixels / 2.0)
    val outerRadiusPixels = minOf(center.xPixels, center.yPixels)
    val pixelsPerMeter = outerRadiusPixels / rangeMeters

    init {
        require(pixelsPerMeter.isFinite() && pixelsPerMeter > 0.0) { "Radar scale must be finite and positive" }
    }

    val widthMeters = widthPixels / pixelsPerMeter
    val heightMeters = heightPixels / pixelsPerMeter
    val maxCornerDistanceMeters = hypot(center.xPixels / pixelsPerMeter, center.yPixels / pixelsPerMeter)

    init {
        require(widthMeters.isFinite() && heightMeters.isFinite() && maxCornerDistanceMeters.isFinite()) {
            "Radar coverage must be finite"
        }
    }

    fun toScreen(point: PlanePoint): ScreenPoint = ScreenPoint(
        xPixels = center.xPixels + point.eastMeters * pixelsPerMeter,
        yPixels = center.yPixels - point.northMeters * pixelsPerMeter
    )

    fun toPlane(point: ScreenPoint): PlanePoint = PlanePoint(
        eastMeters = (point.xPixels - center.xPixels) / pixelsPerMeter,
        northMeters = (center.yPixels - point.yPixels) / pixelsPerMeter
    )

    operator fun contains(point: ScreenPoint): Boolean =
        point.xPixels in 0.0..widthPixels && point.yPixels in 0.0..heightPixels
}
