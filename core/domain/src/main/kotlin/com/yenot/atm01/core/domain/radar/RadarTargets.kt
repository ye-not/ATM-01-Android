package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.geo.Geodesy
import com.yenot.atm01.core.domain.geo.PlanePoint
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.geo.normalizeAzimuth
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackingPredictionTime
import com.yenot.atm01.core.model.GeoPoint
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlinx.coroutines.ensureActive

enum class AircraftSymbol {
    LIGHT, MEDIUM, HEAVY, AIRPLANE, HELICOPTER, GLIDER, GROUND_VEHICLE, UAV, UNKNOWN;

    companion object {
        fun classify(type: String?, category: String?): AircraftSymbol {
            val kind = fromCategory(category)
            if (kind !in setOf(UNKNOWN, AIRPLANE)) return kind
            return when (type?.trim()?.uppercase()) {
                "B737","B738","A320" -> MEDIUM
                "B747","B777","A380","IL-76","ИЛ-76" -> HEAVY
                else -> {
                    val design = com.yenot.atm01.core.domain.events.designs[type?.trim()?.uppercase()] ?: return kind
                    when (design.first()) {
                        'H' -> HELICOPTER
                        'L','S','A' -> when (design.last()) {
                            'H' -> HEAVY
                            'M' -> MEDIUM
                            'L' -> LIGHT
                            else -> AIRPLANE
                        }
                        else -> kind
                    }
                }
            }
        }

        fun fromCategory(category: String?): AircraftSymbol = when (category?.trim()?.uppercase()) {
            "LIGHT", "A1" -> LIGHT
            "MEDIUM", "A2", "A3" -> MEDIUM
            "HEAVY", "A4", "A5" -> HEAVY
            "AIRPLANE", "A6" -> AIRPLANE
            "A7" -> HELICOPTER
            "B1" -> GLIDER
            "B6" -> UAV
            "C1", "C2" -> GROUND_VEHICLE
            "HELICOPTER" -> HELICOPTER
            "GLIDER" -> GLIDER
            "GROUND_VEHICLE" -> GROUND_VEHICLE
            "UAV" -> UAV
            else -> UNKNOWN
        }
    }
}

data class RadarTargetMark(
    val point: ScreenPoint,
    val symbol: AircraftSymbol,
    val rotationDegrees: Double?,
    val state: TrackState,
    val confirmedEmergency: Boolean,
    val key: TrackKey? = null,
    val vectorEnd: ScreenPoint? = null
)

/** A completed preparation. Its cache is derived solely from the current source snapshot. */
class PreparedRadarTargets internal constructor(
    private val geometry: RadarGeometry,
    private val sourceId: String?,
    internal val positions: Map<TrackKey, ProjectedTarget>,
    private val marks: List<RadarTargetMark>,
    val motionActive: Boolean
) {
    val cachedTargetCount: Int get() = positions.size

    fun marksFor(geometry: RadarGeometry?, sourceId: String?): List<RadarTargetMark> =
        if (this.geometry === geometry && this.sourceId == sourceId) marks else emptyList()

    internal fun reusablePositions(geometry: RadarGeometry, sourceId: String?): Map<TrackKey, ProjectedTarget> =
        if (this.sourceId == sourceId && this.geometry.projection.center == geometry.projection.center &&
            this.geometry.geodesy === geometry.geodesy
        ) positions else emptyMap()
}

internal data class ProjectedTarget(
    val position: GeoPoint,
    val plane: PlanePoint?,
    val orientation: ProjectedOrientation? = null,
    val vector: ProjectedVector? = null
)

internal data class ProjectedVector(val track: Double?, val speed: Double?, val mode: RadarVectorMode, val end: PlanePoint?)

// A non-null entry also remembers attempted directions whose orientation is undefined.
internal data class ProjectedOrientation(val direction: Double, val bearing: PlaneBearing?)
internal data class PlaneBearing(val degrees: Double, val separationMeters: Double) {
    fun degreesAt(viewport: RadarViewport): Double? =
        degrees.takeIf { separationMeters * viewport.pixelsPerMeter > 1e-9 }
}

/** Build a private replacement cache. Cancellation leaves the previous result intact. */
suspend fun RadarGeometry.prepareTargets(
    airspace: AirspaceSnapshot,
    confirmedEmergencies: Set<TrackKey> = emptySet(),
    previous: PreparedRadarTargets? = null,
    motionTime: TrackingPredictionTime? = null,
    vectorMode: RadarVectorMode = RadarVectorMode.OFF
): PreparedRadarTargets {
    val context = coroutineContext
    val sourceId = airspace.status?.sourceId
    val reusable = previous?.reusablePositions(this, sourceId).orEmpty()
    val positions = HashMap<TrackKey, ProjectedTarget>()
    var motionActive = false
    val marks = buildList {
        for ((key, target) in airspace.targets) {
            context.ensureActive()
            val observation = target.positionObservation ?: continue
            val sample = sampleRadarMotion(target, motionTime, geodesy) ?: continue
            motionActive = motionActive || sample.canAdvance
            val position = sample.displayed
            val direction = observation.motion.headingDegrees ?: observation.motion.trackDegrees
            val projected = reusable[key]?.takeIf { it.position == position }
                ?: ProjectedTarget(position, projection.project(position))
            val point = projected.plane?.let(viewport::toScreen)?.takeIf { it in viewport }
            val cachedOrientation = projected.orientation?.takeIf { it.direction == direction }
            val orientation = cachedOrientation ?: if (point != null && direction != null) {
                ProjectedOrientation(direction, planeBearing(position, requireNotNull(projected.plane), direction))
            } else null
            val vector = if (vectorMode != RadarVectorMode.OFF && target.state == TrackState.CURRENT &&
                (point != null || projected.vector != null)
            ) {
                projected.vector?.takeIf {
                    it.mode == vectorMode && it.track == sample.trackDegrees && it.speed == sample.groundSpeedMetersPerSecond
                } ?: if (point != null) ProjectedVector(sample.trackDegrees, sample.groundSpeedMetersPerSecond, vectorMode,
                    predictRadarVector(sample, vectorMode, geodesy)?.let(projection::project)) else null
            } else null
            positions[key] = if (projected.orientation === orientation && projected.vector === vector) projected
                else projected.copy(orientation = orientation, vector = vector)
            if (point != null) {
                add(RadarTargetMark(
                    point,
                    target.latestObservation.identity.let { AircraftSymbol.classify(it.aircraftType, it.category) },
                    orientation?.bearing?.degreesAt(viewport),
                    target.state,
                    key in confirmedEmergencies,
                    key,
                    vector?.end?.let(viewport::toScreen)?.let { viewport.clipVectorEnd(point, it) }
                ))
            }
        }
    }
    context.ensureActive()
    return PreparedRadarTargets(this, sourceId, positions, marks, motionActive)
}

/** Cold projection for callers that do not retain a previous preparation. */
suspend fun RadarGeometry.projectTargets(
    airspace: AirspaceSnapshot,
    confirmedEmergencies: Set<TrackKey> = emptySet()
): List<RadarTargetMark> =
    prepareTargets(airspace, confirmedEmergencies).marksFor(this, airspace.status?.sourceId)

/** Clockwise screen angle from up. The center point is already projected by this geometry. */
fun RadarGeometry.screenBearing(position: GeoPoint, screen: ScreenPoint, trueBearing: Double): Double? =
    planeBearing(position, viewport.toPlane(screen), trueBearing)?.degreesAt(viewport)

private fun RadarGeometry.planeBearing(position: GeoPoint, radial: PlanePoint, trueBearing: Double): PlaneBearing? {
    if (abs(position.latitudeDegrees) == 90.0) return null
    val margin = SphericalGeodesy.ANTIPODAL_DISTANCE_METERS - hypot(radial.eastMeters, radial.northMeters)
    val step = minOf(10.0, margin / 100.0)
    if (step < 0.001) return null
    val ahead = projection.project(geodesy.direct(position, trueBearing, step).destination) ?: return null
    val behind = projection.project(geodesy.direct(position, trueBearing + 180.0, step).destination) ?: return null
    val east = ahead.eastMeters - behind.eastMeters
    val north = ahead.northMeters - behind.northMeters
    return PlaneBearing(normalizeAzimuth(atan2(east, north) * 180.0 / PI), hypot(east, north))
}
