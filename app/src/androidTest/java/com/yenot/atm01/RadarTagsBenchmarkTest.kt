package com.yenot.atm01

import android.util.Log
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.radar.UUEE_REFERENCE
import com.yenot.atm01.core.domain.radar.prepareTargets
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import com.yenot.atm01.ui.main.*
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RadarTagsBenchmarkTest {
    @Test
    fun measureCombinedSymbolsAndTags() = runBlocking {
        val geometry = RadarGeometry(UUEE_REFERENCE, 890.0, 540.0, 74_080.0)
        val zoom = RadarGeometry(UUEE_REFERENCE, 890.0, 540.0, 37_040.0)
        val pan = RadarGeometry(UUEE_REFERENCE.copy(latitudeDegrees = UUEE_REFERENCE.latitudeDegrees + 0.08),
            890.0, 540.0, 74_080.0)
        val style = TagStyle(11f, 2.0, TagLayoutMetrics(11.0, 4.0, 4.0))
        val units = TagUnits(InstrumentSettings())
        val scope = CanvasDrawScope()
        val canvas = Canvas(ImageBitmap(890, 540))
        val paint = style.newPaint()
        for (count in listOf(50, 100, 250, 500, 1000)) {
            val source = SyntheticRadarSource(count.toString())
            val tracker = AircraftTracker(source.info.id, TrackingPolicy(
                Duration.ofSeconds(10), Duration.ofSeconds(20), Duration.ofSeconds(40), 1000
            ), source.clock)
            tracker.collect(source, AircraftQuery(55.0, 37.0, 160_000.0))
            val snapshot = tracker.snapshots.value
            val sourceId = snapshot.status?.sourceId
            val symbols = geometry.prepareTargets(snapshot)
            val marks = symbols.marksFor(geometry, sourceId)
            val view = TagPresentation(marks, snapshot, geometry.viewport)
            suspend fun prepare(presentation: TagPresentation, previous: PreparedAircraftTags? = null,
                mode: DataTagMode = DataTagMode.FULL) =
                PreparedAircraftTags.prepare(presentation, mode, units, style, previous, true)
            val tags = prepare(view)
            val basic = prepare(view, mode = DataTagMode.BASIC)
            assertEquals(count, marks.size)
            val format = {
                snapshot.targets.values.map { formatTag(requireNotNull(it.positionObservation), units, true) }
            }
            val lines = format()
            val formatting = timed { format() }
            val measuring = timed { lines.map { measureTag(paint, it, style.padding) } }
            val layoutInputs = marks.zip(lines).map { (mark, text) ->
                TagInput(requireNotNull(mark.key), mark, measureTag(paint, text.take(2), style.padding),
                    measureTag(paint, text, style.padding))
            }
            val placement = timed { placeAircraftTags(layoutInputs, 890.0, 540.0, style.metrics,
                DataTagMode.FULL, reserveDebugLegend = true) }
            val cold = timed {
                val projected = geometry.prepareTargets(snapshot)
                prepare(TagPresentation(projected.marksFor(geometry, sourceId), snapshot, geometry.viewport))
            }
            val warm = timed { prepare(view, tags) }
            val draw = timed {
                scope.draw(Density(1f), LayoutDirection.Ltr, canvas, Size(890f, 540f)) {
                    drawAircraftSymbols(marks)
                    drawAircraftTags(tags, paint)
                }
                canvas
            }
            fun changed(size: Int): AirspaceSnapshot {
                val modified = snapshot.targets.entries.mapIndexed { index, (key, track) ->
                    val observation = requireNotNull(track.positionObservation)
                    key to if (index >= size) track else track.copy(positionObservation = observation.copy(
                        motion = observation.motion.copy(groundSpeedMetersPerSecond = 91.0)))
                }.toMap()
                return AirspaceSnapshot(snapshot.status, snapshot.lastSuccessfulQuery, snapshot.reportedCount, modified)
            }
            suspend fun update(geom: RadarGeometry, airspace: AirspaceSnapshot) = timed {
                val updated = geom.prepareTargets(airspace, previous = symbols)
                prepare(TagPresentation(updated.marksFor(geom, sourceId), airspace, geom.viewport), tags)
            }
            fun counts(value: PreparedAircraftTags): String {
                val full = value.placements.count { it.full }
                return "$full/${value.placements.size - full}/${count - value.placements.size}"
            }
            Log.i("AtmStage7Bench", "$count BASIC=${counts(basic)} FULL=${counts(tags)} format=$formatting" +
                " measure=$measuring place=$placement cold=$cold warm=$warm draw=$draw" +
                " one=${update(geometry, changed(1))} quarter=${update(geometry, changed(count / 4))}" +
                " range=${update(zoom, snapshot)} pan=${update(pan, snapshot)}")
        }
    }

    private suspend fun timed(operation: suspend () -> Any): String {
        repeat(15) { sink = operation() }
        val measurements = LongArray(30) {
            val before = System.nanoTime()
            val value = operation()
            val elapsed = System.nanoTime() - before
            sink = value
            elapsed
        }.sorted()
        return "${(measurements[14] + measurements[15]) / 2000}/${measurements[28] / 1000}"
    }

    private companion object {
        @Volatile var sink: Any? = null
    }
}
