package com.yenot.atm01

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.maps.MapProfile
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.ui.main.MainScreenViewModel
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RadarLocalMapTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun mapFollowsRadarAndCanBeHiddenWithTheAircraftStillSelected() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, RadarTestActivity::class.java)
            .putExtra("scenario", "map")
            .putExtra("rangeNm", 40)
            .putExtra("tagMode", "BASIC")
            .putExtra("vectorMode", "MINUTE_1")
            .putExtra("trailMode", "MINUTES_5")

        ActivityScenario.launch<RadarTestActivity>(intent).use { activity ->
            lateinit var model: MainScreenViewModel
            activity.onActivity { model = ViewModelProvider(it)[MainScreenViewModel::class.java] }
            fun radar() = model.state.value.radar
            waitForLayer("aircraftTrails")
            waitForLayer("aircraftVectors")
            val surface = compose.onNodeWithTag("radarViewport")
            val size = surface.fetchSemanticsNode().size
            fun projection() = RadarGeometry(radar().navigation.center, size.width.toDouble(),
                size.height.toDouble(), radar().rangeMeters)
            fun cycle(profile: MapProfile) {
                compose.onNodeWithContentDescription("Cycle map profile").performClick()
                compose.waitUntil(5000) { radar().mapProfile == profile }
            }
            fun frame(name: String) {
                val visible = radar().mapProfile != MapProfile.OFF
                if (visible) waitForLayer("radarMapLayer")
                waitForLayer("aircraftSymbols")
                waitForLayer("aircraftTags")
                val bounds = surface.fetchSemanticsNode().boundsInWindow
                val geometry = projection()
                val anchors = radar().airspace.targets.values.mapNotNull { track ->
                    val point = geometry.toScreen(track.positionObservation!!.position!!.coordinates)!!
                    if (point !in geometry.viewport) null
                    else bounds.topLeft + Offset(point.xPixels.toFloat(), point.yPixels.toFloat())
                }
                capture(name, bounds, anchors, radar().mapProfile)
            }
            assertEquals(MapProfile.OFF, radar().mapProfile)
            compose.onNodeWithTag("radarMapLayer").assertDoesNotExist()
            cycle(MapProfile.ATC)
            frame("maps-overview")
            cycle(MapProfile.GEO)
            frame("maps-40nm")
            val first = radar().airspace.targets.values.first { it.latestObservation.identity.id == "test-0" }
            val position = first.positionObservation!!.position!!.coordinates
            val screen = projection().toScreen(position)!!
            val beforeTap = radar().navigation.center
            surface.performTouchInput { click(Offset(screen.xPixels.toFloat(), screen.yPixels.toFloat())) }
            compose.waitUntil(5000) { radar().selectedTrackKey != null }
            assertEquals(beforeTap,radar().navigation.center)
            compose.onNodeWithContentDescription("Enable FOLLOW").performClick()
            compose.waitUntil(10_000) { radar().followEnabled && radar().navigation.center == position }
            waitForLayer("radarMapLayer")
            waitForLayer("selectedAircraft")
            val selected = radar().selectedTrackKey
            assertNotNull(selected)

            val zoomIn = compose.onNodeWithContentDescription("Zoom radar in")
            val zoomOut = compose.onNodeWithContentDescription("Zoom radar out")
            // Issue successive zoom steps without waiting for intermediate map projections.
            zoomIn.performTouchInput { click(); click() }
            compose.waitUntil(10_000) { radar().rangeMeters == 18_520.0 }
            zoomOut.performClick()
            compose.waitUntil(10_000) { radar().rangeMeters == 37_040.0 }
            assertTrue(radar().followEnabled)
            assertEquals(position, radar().navigation.center)
            frame("maps-geo")
            cycle(MapProfile.NAV)
            frame("maps-nav")
            cycle(MapProfile.OFF)
            frame("maps-off")
            cycle(MapProfile.ATC)
            frame("maps-atc")
            cycle(MapProfile.GEO)
            assertEquals(position, radar().navigation.center)
            assertEquals(37_040.0, radar().rangeMeters, 0.0)
            assertTrue(radar().followEnabled)
            assertEquals(selected, radar().selectedTrackKey)
            val reference = radar().navigation.reference
            val drag = Offset(110f, -55f)
            surface.performTouchInput { swipe(center, center + drag) }
            compose.waitUntil(10_000) { !radar().followEnabled && radar().navigation.center != position }
            val moved = projection().toScreen(position)!!
            assertEquals(size.width / 2.0 + drag.x, moved.xPixels, 2.0)
            assertEquals(size.height / 2.0 + drag.y, moved.yPixels, 2.0)
            assertEquals(reference, radar().navigation.reference)
            assertEquals(selected, radar().selectedTrackKey)
            frame("maps-pan")

            compose.onNodeWithContentDescription("Enable FOLLOW").performClick()
            compose.waitUntil(10_000) { radar().followEnabled && radar().navigation.center == position }
            zoomIn.performClick()
            compose.waitUntil(10_000) { radar().rangeMeters == 18_520.0 }
            assertTrue(radar().followEnabled)
            assertEquals(selected, radar().selectedTrackKey)
            frame("maps-10nm-follow")

            cycle(MapProfile.NAV)
            cycle(MapProfile.OFF)
            compose.onNodeWithTag("radarMapLayer").assertDoesNotExist()
            compose.onNodeWithTag("selectedAircraft").assertExists()
            assertTrue(radar().followEnabled)
            assertEquals(selected, radar().selectedTrackKey)
            zoomOut.performClick()
            compose.waitUntil(10_000) { radar().rangeMeters == 37_040.0 }
            frame("maps-hidden")
            assertTrue(radar().followEnabled)
            assertEquals(selected, radar().selectedTrackKey)
            cycle(MapProfile.ATC)
            cycle(MapProfile.GEO)
            frame("maps-restored")

            compose.onNodeWithContentDescription("Recenter radar").performClick()
            compose.waitUntil(10_000) { !radar().followEnabled && radar().navigation.center == radar().navigation.reference }
            assertEquals(selected, radar().selectedTrackKey)
            compose.onNodeWithContentDescription("Zoom radar in").performClick()
            compose.waitUntil(10_000) { radar().rangeMeters == 18_520.0 }
            frame("maps-10nm-recenter")
        }
    }

    @Test
    fun failedOrPartialMapLeavesAircraftAndZoomAvailable() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        for (fault in listOf("partial", "all")) {
            val intent = Intent(ctx, RadarTestActivity::class.java)
                .putExtra("scenario", "map").putExtra("mapFault", fault)
            ActivityScenario.launch<RadarTestActivity>(intent).use { activity ->
                lateinit var model: MainScreenViewModel
                activity.onActivity { model = ViewModelProvider(it)[MainScreenViewModel::class.java] }
                waitForLayer("aircraftSymbols")
                compose.onNodeWithContentDescription("Cycle map profile").performClick()
                if (fault == "partial") waitForLayer("radarMapLayer")
                compose.onNodeWithContentDescription("Zoom radar in").performClick()
                compose.waitUntil(5000) { model.state.value.radar.rangeMeters == 37040.0 }
                waitForLayer("aircraftSymbols")
                assertEquals(4, model.state.value.radar.airspace.targets.size)
                if (fault == "all") compose.onNodeWithTag("radarMapLayer").assertDoesNotExist()
                else waitForLayer("radarMapLayer")
            }
        }
    }

    @Test
    fun firstStartUsesNavWithOfflineFixture() {
        ActivityScenario.launch(RadarDefaultsActivity::class.java).use { activity ->
            lateinit var model: MainScreenViewModel
            activity.onActivity { model = ViewModelProvider(it)[MainScreenViewModel::class.java] }
            compose.waitUntil(10_000) { model.settingsAvailable.value }
            assertEquals(MapProfile.NAV, model.state.value.radar.mapProfile)
            compose.waitUntil(10_000) { compose.onAllNodesWithText("STANDBY").fetchSemanticsNodes().isNotEmpty() }
            waitForLayer("radarMapLayer")
            compose.onNodeWithContentDescription("Cycle map profile").performClick()
            compose.waitUntil(5000) { model.state.value.radar.mapProfile == MapProfile.OFF }
            compose.onNodeWithTag("radarMapLayer").assertDoesNotExist()
        }
    }

    @Test fun continuousFollowKeepsFixtureVisible() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(ctx, RadarTestActivity::class.java).putExtra("scenario","sim-normal")
        ActivityScenario.launch<RadarTestActivity>(intent).use { activity ->
            lateinit var model: MainScreenViewModel
            activity.onActivity { model = ViewModelProvider(it)[MainScreenViewModel::class.java] }
            fun radar() = model.state.value.radar
            waitForLayer("aircraftSymbols")
            waitForLayer("radarMapLayer")
            val key = radar().airspace.targets.keys.first()
            fun send(command: com.yenot.atm01.core.domain.control.ControlCommand.Radar) = kotlinx.coroutines.runBlocking {
                model.dispatch(com.yenot.atm01.core.domain.control.CommandRequest(command,
                    com.yenot.atm01.core.domain.control.InputOrigin.TOUCHSCREEN,java.time.Instant.now()))
            }
            send(com.yenot.atm01.core.domain.control.ControlCommand.Radar.SelectTrack(key))
            send(com.yenot.atm01.core.domain.control.ControlCommand.Radar.ToggleFollow)
            val centers = mutableSetOf<com.yenot.atm01.core.model.GeoPoint>()
            val start = android.os.SystemClock.elapsedRealtime()
            var samples = 0
            do {
                compose.onNodeWithTag("radarMapLayer").assertExists()
                assertTrue(radar().followEnabled)
                centers.add(radar().navigation.center)
                if (samples % 70 == 12) {
                    val bounds = compose.onNodeWithTag("radarViewport").fetchSemanticsNode().boundsInWindow
                    val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
                    try {
                        assertEquals(expectedFill(MapProfile.NAV),image.waterFill(bounds))
                        val center = bounds.center
                        assertTrue((-16..16).any { dx -> (-16..16).any { dy ->
                            val pixel = image.getPixel(center.x.toInt()+dx,center.y.toInt()+dy)
                            Color.green(pixel) > 160 && Color.green(pixel) > Color.red(pixel)+55
                        } })
                    } finally { image.recycle() }
                }
                samples++
                Thread.sleep(100)
            } while (android.os.SystemClock.elapsedRealtime()-start < 60000)
            assertTrue(centers.size > 10)
            InstrumentationRegistry.getInstrumentation().sendStatus(0,android.os.Bundle().apply {
                putString("coverage","samples=$samples centers="+centers.size)
            })
        }
    }

    private fun waitForLayer(tag: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture(name: String, bounds: Rect, anchors: List<Offset>, profile: MapProfile) {
        val visible = profile != MapProfile.OFF
        compose.waitForIdle()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val directory = checkNotNull(instrument.targetContext.getExternalFilesDir(null))
        val density = instrument.targetContext.resources.displayMetrics.density
        val radius = (10 * density).toInt()
        // Android may still present the preceding buffer after Compose reports the Canvas.
        // Check the actual fixture rings and green aircraft ink at current AEQD positions.
        assertTrue(anchors.size >= 2)
        var samples = 0
        compose.waitUntil(5_000) {
            val image = instrument.uiAutomation.takeScreenshot() ?: return@waitUntil false
            try {
                val water = image.waterFill(bounds)
                val matches = anchors.count { anchor ->
                    var ring = 0
                    var aircraft = 0
                    for (dy in -radius..radius) for (dx in -radius..radius) {
                        val x = anchor.x.toInt() + dx
                        val y = anchor.y.toInt() + dy
                        if (x !in 0 until image.width || y !in 0 until image.height) continue
                        val color = image.getPixel(x, y)
                        val r = Color.red(color)
                        val g = Color.green(color)
                        val b = Color.blue(color)
                        // Settlement ring #A9C3BC at 68% opacity over radar background.
                        val radiusDp = kotlin.math.hypot(dx.toDouble(),dy.toDouble())/density
                        if (radiusDp in 5.0..9.0 && r in 80..123 && g in 96..146 && b in 94..141 &&
                            b > r + 8 && g > b && g-r in 13..36) ring++
                        if (g > 160 && g > r + 65 && g > b + 35) aircraft++
                    }
                    aircraft >= 3 && (!visible || ring >= 2)
                }
                android.util.Log.i("RadarMapTest", "$name sample=${++samples} water=$water matches=$matches/${anchors.size}")
                if (water != expectedFill(profile) || matches != anchors.size) return@waitUntil false
                File(directory, "$name.png").outputStream().use {
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                true
            } finally {
                image.recycle()
            }
        }
    }

    // The test area contains water even at the most detailed test range.
    private fun expectedFill(profile: MapProfile) = when (profile) {
        MapProfile.GEO -> 0xFF193639.toInt()
        MapProfile.NAV -> 0xFF132732.toInt()
        else -> null
    }

    private fun Bitmap.waterFill(bounds: Rect): Int? {
        val waterColors = listOfNotNull(expectedFill(MapProfile.GEO), expectedFill(MapProfile.NAV))
        for (y in bounds.top.toInt() until bounds.bottom.toInt() step 8) {
            for (x in bounds.left.toInt() until bounds.right.toInt() step 8) {
                val pixel = getPixel(x, y)
                // GPU alpha blending can round an individual channel either way.
                for (fill in waterColors) {
                    if (kotlin.math.abs(Color.red(pixel) - Color.red(fill)) <= 1 &&
                        kotlin.math.abs(Color.green(pixel) - Color.green(fill)) <= 1 &&
                        kotlin.math.abs(Color.blue(pixel) - Color.blue(fill)) <= 1) return fill
                }
            }
        }
        return null
    }
}
