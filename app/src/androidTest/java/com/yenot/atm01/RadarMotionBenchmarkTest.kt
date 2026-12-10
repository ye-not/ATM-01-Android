package com.yenot.atm01

import android.util.Log
import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.radar.RadarVectorMode
import com.yenot.atm01.core.domain.radar.UUEE_REFERENCE
import com.yenot.atm01.core.domain.radar.clipVectorEnd
import com.yenot.atm01.core.domain.radar.predictRadarVector
import com.yenot.atm01.core.domain.radar.prepareTargets
import com.yenot.atm01.core.domain.radar.sampleRadarMotion
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import com.yenot.atm01.core.domain.tracking.TrackingPredictionTime
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.ui.main.PreparedAircraftTags
import com.yenot.atm01.ui.main.TagLayoutMetrics
import com.yenot.atm01.ui.main.TagPresentation
import com.yenot.atm01.ui.main.TagStyle
import com.yenot.atm01.ui.main.TagUnits
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Test

class RadarMotionBenchmarkTest {
    @Test
    fun measuresStationaryAndMovingCycles() = runBlocking {
        val geometry = RadarGeometry(UUEE_REFERENCE, 890.0, 540.0, 74_080.0)
        val style = TagStyle(11f, 2.0, TagLayoutMetrics(11.0, 4.0, 4.0))
        val units = TagUnits(InstrumentSettings())
        val horizon = Duration.ofSeconds(10)
        for (size in listOf(50, 100, 250, 500, 1000)) {
            val source = SyntheticRadarSource(size.toString())
            val tracker = AircraftTracker(source.info.id, TrackingPolicy(horizon, Duration.ofSeconds(20),
                Duration.ofSeconds(40), 1000), source.clock)
            tracker.collect(source, AircraftQuery(55.0, 37.0, 160_000.0))
            val sourceId = source.info.id
            val base = tracker.snapshots.value
            val now = tracker.motionTime().now
            val moving = AirspaceSnapshot(base.status, base.lastSuccessfulQuery, base.reportedCount,
                base.targets.entries.mapIndexed { index, (key, track) ->
                    val observation = checkNotNull(track.positionObservation)
                    key to track.copy(positionObservation = observation.copy(motion = observation.motion.copy(
                        groundSpeedMetersPerSecond = 125.0, trackDegrees = (index * 47.0) % 360
                    )))
                }.toMap())
            val movingTime = TrackingPredictionTime(now.plusSeconds(5), horizon)
            val previousTime = TrackingPredictionTime(now.plusMillis(4900), horizon)
            val warmMoving = geometry.prepareTargets(moving, motionTime = previousTime)
            val warmFixed = geometry.prepareTargets(base)
            val samples = moving.targets.values.mapNotNull { sampleRadarMotion(it, movingTime) }
            val extrapolation = timed { moving.targets.values.mapNotNull { sampleRadarMotion(it, movingTime) } }
            val vectors = timed { samples.mapNotNull { sample ->
                geometry.toScreen(sample.displayed)?.takeIf { it in geometry.viewport }?.let {
                    predictRadarVector(sample, RadarVectorMode.MINUTES_5)?.let(geometry::toScreen)
                        ?.let { end -> geometry.viewport.clipVectorEnd(it, end) }
                }
            } }
            val symbols = timed { geometry.prepareTargets(moving, previous = warmMoving, motionTime = movingTime) }
            val fixed = timed { geometry.prepareTargets(base, previous = warmFixed) }
            val previousView = TagPresentation(warmMoving.marksFor(geometry, sourceId), moving, geometry.viewport)
            val previousTags = PreparedAircraftTags.prepare(previousView, DataTagMode.FULL, units, style, null, true)
            val current = geometry.prepareTargets(moving, previous = warmMoving, motionTime = movingTime,
                vectorMode = RadarVectorMode.MINUTES_5)
            val view = TagPresentation(current.marksFor(geometry, sourceId), moving, geometry.viewport)
            val tags = timed { PreparedAircraftTags.prepare(view, DataTagMode.FULL, units, style, previousTags, true) }
            for ((tag, vec) in listOf(DataTagMode.OFF to RadarVectorMode.OFF, DataTagMode.BASIC to RadarVectorMode.OFF,
                DataTagMode.BASIC to RadarVectorMode.MINUTE_1, DataTagMode.FULL to RadarVectorMode.MINUTES_5)) {
                val duration = timed {
                    val updated = geometry.prepareTargets(moving, previous = warmMoving, motionTime = movingTime, vectorMode = vec)
                    val prepared = TagPresentation(updated.marksFor(geometry, sourceId), moving, geometry.viewport)
                    if (tag == DataTagMode.OFF) prepared
                    else PreparedAircraftTags.prepare(prepared, tag, units, style, previousTags, true)
                }
                val result = geometry.prepareTargets(moving, previous = warmMoving, motionTime = movingTime, vectorMode = vec)
                val marks = result.marksFor(geometry, sourceId)
                val tagCount = if (tag == DataTagMode.OFF) 0 else PreparedAircraftTags.prepare(
                    TagPresentation(marks, moving, geometry.viewport), tag, units, style, previousTags, true).placements.size
                Log.i("AtmStage8Bench", "$size $tag $vec cycle=$duration visible=${marks.size} tags=$tagCount" +
                    " vectors=${marks.count { it.vectorEnd != null }}")
            }
            Log.i("AtmStage8Bench", "$size components extrapolation=$extrapolation fixed=$fixed symbols=$symbols vectors=$vectors tags=$tags")
        }
    }

    private suspend fun timed(operation: suspend () -> Any): String {
        repeat(10) { sink = operation() }
        val measurements = LongArray(20) {
            val before = System.nanoTime()
            val value = operation()
            val duration = System.nanoTime() - before
            sink = value
            duration
        }.sorted()
        return "${(measurements[9] + measurements[10]) / 2000}/${measurements[18] / 1000}"
    }

    private companion object {
        @Volatile var sink: Any? = null
    }
}
