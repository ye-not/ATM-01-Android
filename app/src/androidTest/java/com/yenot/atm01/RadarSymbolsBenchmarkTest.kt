package com.yenot.atm01

import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.radar.AircraftSymbol
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.radar.RadarTargetMark
import com.yenot.atm01.core.domain.radar.ScreenPoint
import com.yenot.atm01.core.domain.radar.UUEE_REFERENCE
import com.yenot.atm01.core.domain.radar.projectTargets
import com.yenot.atm01.core.domain.radar.screenBearing
import com.yenot.atm01.core.domain.tracking.AircraftTracker
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackingPolicy
import com.yenot.atm01.ui.main.drawAircraftSymbols
import com.yenot.atm01.ui.main.symbolInk
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RadarSymbolsBenchmarkTest {
    @Test fun symbolSheet() {
        val bitmap = ImageBitmap(1340,800)
        val native = android.graphics.Canvas(bitmap.asAndroidBitmap())
        native.drawColor(0xff08141b.toInt())
        val pen = android.graphics.Paint(1).apply { color = -1; textSize = 21f }
        native.drawText("ATM-01   /   RC3   /   SYNTHETIC   /   1x   2x   4x   ·   neutral   0°   45°   90°   180°",30f,38f,pen)
        AircraftSymbol.entries.forEachIndexed { i,symbol ->
            val y = 90.0+i*81
            native.drawText(symbol.name,30f,y.toFloat()+6,pen)
            for (scale in listOf(1,2,4)) {
                val marks = listOf(null,0.0,45.0,90.0,180.0).mapIndexed { n,angle ->
                    RadarTargetMark(ScreenPoint(247.0 + (if (scale==4) 2 else scale-1)*365+n*72,y),
                        symbol,angle,TrackState.CURRENT,n==4)
                }
                CanvasDrawScope().draw(Density(scale.toFloat()),LayoutDirection.Ltr,Canvas(bitmap),Size(1340f,800f)) {
                    drawAircraftSymbols(marks)
                }
                for (mark in marks) assertTrue(bitmap.asAndroidBitmap().getPixel(mark.point.xPixels.toInt(),y.toInt()) != 0xff08141b.toInt() ||
                    symbol in listOf(AircraftSymbol.UNKNOWN,AircraftSymbol.GROUND_VEHICLE))
            }
        }
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        ctx.cacheDir.resolve("symbols.png").outputStream().use {
            check(bitmap.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
        }
    }

    @Test
    fun paletteKeepsEmergencyRedAndIndicatesStaleAndLostData() {
        val mark = RadarTargetMark(ScreenPoint(0.0, 0.0), AircraftSymbol.AIRPLANE, null, TrackState.CURRENT, false)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF59FF55), symbolInk(mark).color)
        assertEquals(androidx.compose.ui.graphics.Color(0xFFFFD740), symbolInk(mark.copy(state = TrackState.STALE)).color)
        assertTrue(symbolInk(mark.copy(state = TrackState.LOST)).color.alpha < 1f)
        for (state in TrackState.entries) {
            val emergency = symbolInk(mark.copy(state = state, confirmedEmergency = true))
            assertEquals(androidx.compose.ui.graphics.Color(0xFFFF4545), emergency.color.copy(alpha = 1f))
            assertEquals(state != TrackState.CURRENT, emergency.ageMark != null)
            assertEquals(state == TrackState.LOST, emergency.color.alpha < 1f)
        }
    }

    @Test
    fun measureSyntheticProjectionAndSoftwareDrawing() = runBlocking {
        val geometry = RadarGeometry(UUEE_REFERENCE, 890.0, 540.0, 74_080.0)
        val moved = RadarGeometry(UUEE_REFERENCE.copy(latitudeDegrees = UUEE_REFERENCE.latitudeDegrees + 0.08),
            890.0, 540.0, 37_040.0)
        val scope = CanvasDrawScope()
        val canvas = Canvas(ImageBitmap(890, 540))
        val density = Density(1f)
        for (count in listOf(50, 100, 250, 500, 1000)) {
            val source = SyntheticRadarSource(count.toString())
            val tracker = AircraftTracker(source.info.id, TrackingPolicy(
                Duration.ofSeconds(10), Duration.ofSeconds(20), Duration.ofSeconds(40), 1000
            ), source.clock)
            tracker.collect(source, AircraftQuery(55.0, 37.0, 160_000.0))
            val snapshot = tracker.snapshots.value
            val marks = geometry.projectTargets(snapshot)
            val observations = snapshot.targets.values.mapNotNull { it.positionObservation }
            val directions = observations.mapNotNull { observation ->
                val bearing = observation.motion.headingDegrees ?: observation.motion.trackDegrees ?: return@mapNotNull null
                val point = requireNotNull(observation.position).coordinates
                Triple(point, requireNotNull(geometry.toScreen(point)), bearing)
            }
            assertEquals(count, marks.size)
            val projection = timed { observations.map { geometry.toScreen(requireNotNull(it.position).coordinates) } }
            val orientation = timed { directions.map { (geo, screen, bearing) -> geometry.screenBearing(geo, screen, bearing) } }
            val preparation = timed { geometry.projectTargets(snapshot) }
            val movedMarks = moved.projectTargets(snapshot)
            val update = timed { moved.projectTargets(snapshot) }
            val draw = timed {
                scope.draw(density, LayoutDirection.Ltr, canvas, Size(890f, 540f)) {
                    drawAircraftSymbols(marks)
                }
                canvas
            }
            Log.i("AtmStage6Bench", "$count visible=${marks.size} oriented=${directions.size} moved=${movedMarks.size}" +
                " projection=$projection orientation=$orientation preparation=$preparation update=$update draw=$draw")
        }
    }

    private suspend fun timed(operation: suspend () -> Any): String {
        repeat(30) { sink = operation() }
        val samples = LongArray(60) {
            val before = System.nanoTime()
            val result = operation()
            val elapsed = System.nanoTime() - before
            sink = result
            elapsed
        }.sorted()
        return "${(samples[29] + samples[30]) / 2000}/${samples[56] / 1000}"
    }

    private companion object {
        @Volatile var sink: Any? = null
    }
}
