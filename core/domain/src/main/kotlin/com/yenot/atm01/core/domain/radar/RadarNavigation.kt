package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.model.GeoPoint
import kotlin.math.hypot

// UUEE aerodrome reference point (AIP Russia AD 2.1 UUEE-31).
val UUEE_REFERENCE = GeoPoint(55 + 58 / 60.0 + 21 / 3600.0, 37 + 24 / 60.0 + 47 / 3600.0)

data class RadarNavigation(
    val home: GeoPoint? = null,
    val reference: GeoPoint = UUEE_REFERENCE,
    val center: GeoPoint = reference
)

data class RadarGesture(
    val widthPixels: Double,
    val heightPixels: Double,
    val from: ScreenPoint,
    val to: ScreenPoint,
    val zoomSteps: Int = 0
)

private const val ANCHOR_TOLERANCE_PIXELS = 0.1
private const val MAX_CORRECTIONS = 6
private const val FALLBACK_RADII = 6
private val cardinalOffsets = listOf(
    ScreenPoint(1.0, 0.0), ScreenPoint(-1.0, 0.0),
    ScreenPoint(0.0, 1.0), ScreenPoint(0.0, -1.0)
)

/**
 * Invert the previous finger position, then reproject it as the north-up center changes.
 * Residual corrections are bounded and only accepted while the anchor error decreases.
 */
fun RadarNavigation.transform(
    gesture: RadarGesture,
    previousRange: Double,
    nextRange: Double
): RadarNavigation? {
    return try {
        val before = RadarGeometry(center, gesture.widthPixels, gesture.heightPixels, previousRange)
        val anchor = before.toGeographic(gesture.from) ?: return null
        var after = RadarGeometry(center, gesture.widthPixels, gesture.heightPixels, nextRange)
        var projected = after.toScreen(anchor) ?: return null
        val target = after.viewport.attainableTarget(gesture.to, anchor)
        var error = target.distanceFrom(projected)
        repeat(MAX_CORRECTIONS) { correction ->
            if (error == 0.0 || correction > 0 && error <= ANCHOR_TOLERANCE_PIXELS) {
                return copy(center = after.projection.center)
            }
            val middle = after.viewport.center
            val trial = after.evaluate(
                ScreenPoint(middle.xPixels + projected.xPixels - target.xPixels,
                    middle.yPixels + projected.yPixels - target.yPixels),
                anchor,
                target
            )
            if (trial == null || trial.error >= error) {
                val fallback = after.findPartialCenter(anchor, target, projected, error)
                return copy(center = fallback ?: after.projection.center)
            }
            after = trial.geometry
            projected = trial.projected
            error = trial.error
        }
        copy(center = after.projection.center)
    } catch (_: IllegalArgumentException) {
        null
    }
}

// From any non-antipodal center a polar anchor lies on the vertical meridian, on its own side.
private fun RadarViewport.attainableTarget(requested: ScreenPoint, anchor: GeoPoint): ScreenPoint {
    if (anchor.latitudeDegrees != 90.0 && anchor.latitudeDegrees != -90.0) return requested
    toPlane(requested) // Reject unrepresentable offsets before restricting the target to a meridian.
    val y = if (anchor.latitudeDegrees > 0) minOf(requested.yPixels, center.yPixels)
    else maxOf(requested.yPixels, center.yPixels)
    return ScreenPoint(center.xPixels, y)
}

private data class AnchorTrial(val geometry: RadarGeometry, val projected: ScreenPoint, val error: Double)

private fun RadarGeometry.evaluate(at: ScreenPoint, anchor: GeoPoint, target: ScreenPoint): AnchorTrial? {
    val candidate = toGeographic(at) ?: return null
    val geometry = RadarGeometry(candidate, viewport.widthPixels, viewport.heightPixels, viewport.rangeMeters)
    val screen = geometry.toScreen(anchor) ?: return null
    return AnchorTrial(geometry, screen, target.distanceFrom(screen))
}

/**
 * Near a pole the full residual step can cross a meridian where the projection basis rotates
 * sharply. Probe the residual direction and a local compass cross at decreasing radii.
 * The chosen step is at most half the remaining residual, in the current viewport's scale.
 */
private fun RadarGeometry.findPartialCenter(
    anchor: GeoPoint,
    target: ScreenPoint,
    projected: ScreenPoint,
    error: Double
): GeoPoint? {
    val direction = ScreenPoint((projected.xPixels - target.xPixels) / error, (projected.yPixels - target.yPixels) / error)
    val directions = listOf(direction) + cardinalOffsets
    val middle = viewport.center
    val current = projection.center
    val pole = GeoPoint(if (current.latitudeDegrees >= 0.0) 90.0 else -90.0, current.longitudeDegrees)
    val poleDistancePixels = SphericalGeodesy.inverse(current, pole).distanceMeters * viewport.pixelsPerMeter
    var radius = error / 2.0
    var best: AnchorTrial? = null
    repeat(FALLBACK_RADII) { probe ->
        // Include a genuinely local probe even when the finger step dwarfs the polar distance.
        val distance = if (probe == FALLBACK_RADII - 1 && poleDistancePixels > 0.0) {
            minOf(radius, poleDistancePixels / 4.0)
        } else radius
        for (offset in directions) {
            val candidate = evaluate(
                ScreenPoint(middle.xPixels + offset.xPixels * distance, middle.yPixels + offset.yPixels * distance),
                anchor, target
            ) ?: continue
            if (candidate.error < (best?.error ?: error)) best = candidate
        }
        radius /= 2.0
    }
    return best?.geometry?.projection?.center
}

private fun ScreenPoint.distanceFrom(other: ScreenPoint): Double =
    hypot(xPixels - other.xPixels, yPixels - other.yPixels)
