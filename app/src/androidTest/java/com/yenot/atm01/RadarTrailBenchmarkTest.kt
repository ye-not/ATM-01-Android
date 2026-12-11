package com.yenot.atm01

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.radar.RadarTrailMode
import com.yenot.atm01.core.domain.radar.UUEE_REFERENCE
import com.yenot.atm01.core.domain.radar.prepareTrails
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.TrackingClock
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import com.yenot.atm01.core.domain.tracking.TrackingTime
import com.yenot.atm01.ui.main.*
import com.yenot.atm01.core.domain.radar.prepareTargets
import com.yenot.atm01.core.domain.radar.RadarVectorMode
import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RadarTrailBenchmarkTest {
    @Test
    fun measuresPublicationProjectionAndRendering(): Unit = runBlocking {
        val geometry = RadarGeometry(UUEE_REFERENCE, 890.0, 540.0, 74_080.0)
        val zoomed = RadarGeometry(UUEE_REFERENCE, 890.0, 540.0, 37_040.0)
        val moved = RadarGeometry(UUEE_REFERENCE.copy(latitudeDegrees = UUEE_REFERENCE.latitudeDegrees + 0.08),
            890.0, 540.0, 74_080.0)
        val canvas = Canvas(ImageBitmap(890, 540))
        val scope = CanvasDrawScope()
        val policy = TrackingPolicy(Duration.ofSeconds(10), Duration.ofSeconds(20), Duration.ofSeconds(40), 1000)
        val selected = InstrumentationRegistry.getArguments().getString("trailSize")?.toInt()
        for (size in selected?.let(::listOf) ?: listOf(50, 100, 250, 500, 1000)) {
            val source = SyntheticRadarSource("trails-$size")
            val start = Instant.parse("2026-01-01T00:00:00Z")
            var now = start
            val tracker = AircraftTracker(source.info.id, policy,
                TrackingClock { TrackingTime(now, Duration.between(start, now)) }, Dispatchers.Unconfined)
            val samples = ArrayList<Long>()
            val beforeHeap = heapUsed()
            source.observeAircraft(AircraftQuery(55.0, 37.0, 160_000.0)).collect { event ->
                check(event is DataSourceEvent.Snapshot)
                now = event.data.receivedAt
                val before = System.nanoTime()
                tracker.accept(event)
                samples += System.nanoTime() - before
            }
            val heapDelta = heapUsed() - beforeHeap
            val snapshot = tracker.snapshots.value
            val stored = snapshot.history
            assertEquals(size * 181, stored.tracks.values.sumOf { it.size })
            val cold = timed { geometry.prepareTrails(stored, paddingPixels = 1.6, cellPixels = 1.6) }
            val cache = geometry.prepareTrails(stored, paddingPixels = 1.6, cellPixels = 1.6)
            val warm = timed { geometry.prepareTrails(stored, cache, paddingPixels = 1.6, cellPixels = 1.6) }
            val zoom = timed { zoomed.prepareTrails(stored, cache, paddingPixels = 1.6, cellPixels = 1.6) }
            val pan = timed { moved.prepareTrails(stored, cache, paddingPixels = 1.6, cellPixels = 1.6) }
            val marks = cache.marksFor(geometry, stored)
            val draw = timed {
                scope.draw(Density(1f), LayoutDirection.Ltr, canvas, Size(890f, 540f)) {
                    drawRadarTrailMarks(marks, RadarTrailMode.MINUTES_15, stored.asOf)
                }
                canvas
            }
            val symbols = geometry.prepareTargets(snapshot, vectorMode = RadarVectorMode.MINUTE_1)
            val units = TagUnits(InstrumentSettings())
            val style = TagStyle(11f, 2.0, TagLayoutMetrics(11.0, 4.0, 4.0))
            val sourceId = snapshot.status?.sourceId
            val view = TagPresentation(symbols.marksFor(geometry, sourceId), snapshot, geometry.viewport)
            val tags = PreparedAircraftTags.prepare(view, DataTagMode.BASIC, units, style, null, true)
            for (mode in listOf(RadarTrailMode.OFF, RadarTrailMode.MINUTES_5, RadarTrailMode.MINUTES_15)) {
                val window = stored.asOf.minusSeconds(mode.seconds)
                val eligible = if (mode == RadarTrailMode.OFF) 0 else
                    stored.tracks.values.sumOf { track -> track.count { it.observedAt >= window } }
                val frame = geometry.prepareTrails(stored, cache, mode, paddingPixels = 1.6, cellPixels = 1.6)
                val visible = frame.marksFor(geometry, stored).size
                val cycle = timed {
                    val updated = geometry.prepareTargets(snapshot, previous = symbols, vectorMode = RadarVectorMode.MINUTE_1)
                    val presentation = TagPresentation(updated.marksFor(geometry, sourceId), snapshot, geometry.viewport)
                    val preparedTags = PreparedAircraftTags.prepare(presentation, DataTagMode.BASIC, units, style, tags, true)
                    val trail = if (mode == RadarTrailMode.OFF) emptyList() else
                        geometry.prepareTrails(stored, frame, mode, paddingPixels = 1.6, cellPixels = 1.6).marksFor(geometry, stored)
                    scope.draw(Density(1f), LayoutDirection.Ltr, canvas, Size(890f, 540f)) {
                        drawRadarTrailMarks(trail, mode, stored.asOf)
                    }
                    preparedTags
                }
                Log.i("AtmStage9Bench", "$size $mode window=$eligible visible=$visible cycle=$cycle")
            }
            val cleanup = List(7) {
                now = now.plusSeconds(5)
                val before = System.nanoTime()
                tracker.advanceTime()
                System.nanoTime() - before
            }
            Log.i("AtmStage9Bench", "$size points=${size * 181} visible=${marks.size} outside=${cache.stats.outside} projections=${cache.stats.projections} cached=${cache.stats.cached}" +
                " heapDelta=$heapDelta accept=${percentiles(samples.drop(5))} prune=${percentiles(cleanup)} cold=$cold warm=$warm zoom=$zoom pan=$pan draw=$draw")
        }
        if (selected != null) return@runBlocking
        val source = SyntheticRadarSource("trails-1000-stress")
        val start = Instant.parse("2026-01-01T00:00:00Z")
        var now = start
        val tracker = AircraftTracker(source.info.id, policy,
            TrackingClock { TrackingTime(now, Duration.between(start, now)) }, Dispatchers.Unconfined)
        val before = heapUsed()
        source.observeAircraft(AircraftQuery(55.0, 37.0, 160_000.0)).collect { event ->
            check(event is DataSourceEvent.Snapshot)
            now = event.data.receivedAt
            tracker.accept(event)
        }
        val stress = tracker.snapshots.value.history
        val count = stress.tracks.values.sumOf { it.size }
        check(stress.tracks.size == 1000 && count <= 256_000)
        Log.i("AtmStage9Bench", "STRESS tracks=${stress.tracks.size} points=$count" +
            " max=${stress.tracks.values.maxOf { it.size }} heapDelta=${heapUsed() - before}")
    }

    @Test
    fun measuresOutsideTrafficAndBrightnessWork(): Unit = runBlocking {
        val source = SyntheticRadarSource("trails-250")
        val epoch = Instant.parse("2026-01-01T00:00:00Z")
        var now = epoch
        val policy = TrackingPolicy(Duration.ofSeconds(10), Duration.ofSeconds(20), Duration.ofSeconds(40), 1000)
        val tracker = AircraftTracker(source.info.id, policy,
            TrackingClock { TrackingTime(now, Duration.between(epoch, now)) }, Dispatchers.Unconfined)
        source.observeAircraft(AircraftQuery(55.0, 37.0, 160_000.0)).collect { event ->
            now = event.data.receivedAt
            tracker.accept(event)
        }
        val snapshot = tracker.snapshots.value
        val density = Density(1f)
        val canvas = Canvas(ImageBitmap(890, 540))
        val scope = CanvasDrawScope()
        for (range in listOf(74_080.0, 18_520.0)) {
            val geometry = RadarGeometry(UUEE_REFERENCE, 890.0, 540.0, range)
            val history = snapshot.history
            suspend fun prepare(filter: Boolean) = geometry.prepareTrails(history, paddingPixels = 1.6,
                cellPixels = 1.6, spatialFilter = filter)
            val optimized = prepare(true)
            val marks = optimized.marksFor(geometry, history)
            val exact = prepare(false)
            assertEquals(exact.marksFor(geometry, history).toSet(), marks.toSet())
            val before = timed { prepare(false) }
            val after = timed { prepare(true) }
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                strokeCap = android.graphics.Paint.Cap.ROUND
            }
            val age = timed { batchRadarTrailMarks(marks, RadarTrailMode.MINUTES_15, history.asOf) }
            val batches = batchRadarTrailMarks(marks, RadarTrailMode.MINUTES_15, history.asOf)
            val draw = timed {
                scope.draw(density, LayoutDirection.Ltr, canvas, Size(890f, 540f)) {
                    drawTrailBatches(batches, paint)
                }
                canvas
            }
            Log.i("AtmStage91Detail", "range=$range before=$before after=$after age=$age draw=$draw" +
                " outside=${optimized.stats.outside} projections=${optimized.stats.projections} visible=${marks.size}")
        }
    }

    private fun heapUsed(): Long {
        val runtime = Runtime.getRuntime()
        runtime.gc()
        return runtime.totalMemory() - runtime.freeMemory()
    }

    private suspend fun timed(operation: suspend () -> Any): String {
        val count = InstrumentationRegistry.getArguments().getString("trailRepeats")?.toInt() ?: 8
        repeat(if (count < 8) 1 else 2) { sink = operation() }
        val measurements = List(count) {
            val start = System.nanoTime()
            val value = operation()
            val elapsed = System.nanoTime() - start
            sink = value
            elapsed
        }
        return percentiles(measurements)
    }

    private fun percentiles(measurements: List<Long>): String {
        val sorted = measurements.sorted()
        return "${sorted[(sorted.size - 1) / 2] / 1000}/${sorted[kotlin.math.ceil(sorted.size * 0.95).toInt() - 1] / 1000}"
    }

    private companion object {
        @Volatile var sink: Any? = null
    }
}
