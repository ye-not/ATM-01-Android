package com.yenot.atm01

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import com.yenot.atm01.core.domain.maps.*
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.ui.main.LocalMapConnected
import com.yenot.atm01.ui.main.RadarMapLayer
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class OnlineMapTest {
    @get:Rule val ui = createComposeRule()

    @Test fun connectionLossCancelsAndRestoresOnlyCurrentViewport() {
        val connected = mutableStateOf(false)
        val profile = mutableStateOf(MapProfile.GEO)
        val center = mutableStateOf(GeoPoint(55.59, 37.26))
        val active = AtomicInteger()
        val calls = AtomicInteger()
        val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<XyzTile>()
        val tiles = MapTiles("controlled", "1", TileSource {
            seen.add(it)
            calls.incrementAndGet()
            active.incrementAndGet()
            try { awaitCancellation() } finally { active.decrementAndGet() }
        }, zooms = 8..8, openFreeMap = true)
        fun view() = RadarGeometry(center.value, 960.0, 480.0, 2000.0)
        ui.setContent {
            CompositionLocalProvider(LocalMapConnected provides connected.value) {
                val geometry = androidx.compose.runtime.remember(center.value) { view() }
                RadarMapLayer(geometry, tiles, profile.value, Modifier.fillMaxSize())
            }
        }
        ui.runOnIdle { assertEquals(0, calls.get()); connected.value = true }
        ui.waitUntil(5000) { active.get() == 1 }
        ui.runOnIdle { profile.value = MapProfile.NAV; center.value = GeoPoint(55.59001,37.26001) }
        ui.waitForIdle()
        assertEquals(1, active.get())
        assertEquals(1, calls.get())
        ui.runOnIdle { connected.value = false }
        ui.waitUntil(5000) { active.get() == 0 }
        seen.clear()
        ui.runOnIdle { center.value = GeoPoint(69.68, 18.92) }
        ui.runOnIdle { assertEquals(1, calls.get()); connected.value = true }
        ui.waitUntil(5000) { seen == view().visibleTiles(profile.value, 8..8).toSet() }
        ui.runOnIdle { profile.value = MapProfile.OFF }
        ui.waitUntil(5000) { active.get() == 0 }
        assertTrue(instrumentationMaps)
        assertFalse(applicationMaps().openFreeMap)
    }
}
