package com.yenot.atm01.core.domain.maps

import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.domain.radar.ScreenPoint
import com.yenot.atm01.core.model.GeoPoint
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class TileSelectionTest {
    private fun radar(lat: Double, lon: Double, range: Double) =
        RadarGeometry(GeoPoint(lat, lon), 960.0, 480.0, range)

    @Test
    fun profilesShareCoverageAndZoomTracksRange() {
        val near = radar(55.9, 37.4, 1852.0)
        val far = radar(55.9, 37.4, 592640.0)
        val cells = near.visibleTiles(MapProfile.ATC)
        assertTrue(cells.first().zoom > far.visibleTiles(MapProfile.ATC).first().zoom)
        assertEquals(cells, near.visibleTiles(MapProfile.GEO))
        assertEquals(cells, near.visibleTiles(MapProfile.NAV))
        assertTrue(near.visibleTiles(MapProfile.OFF).isEmpty())
        assertFalse(MapProfile.ATC.accepts("roads"))
        assertTrue(MapProfile.GEO.accepts("roads"))
        assertFalse(MapProfile.NAV.accepts("land"))
        assertFalse(MapProfile.OFF.accepts("water"))
    }

    @Test
    fun rectangleCoversSeamsAndCornersAtHighLatitudeWithoutDuplicateTiles() {
        for (lat in listOf(0.0, 82.0, -84.5)) {
            val view = radar(lat, 179.99, 74080.0)
            val tiles = view.visibleTiles(MapProfile.GEO)
            assertEquals(tiles.toSet().size, tiles.size)
            assertTrue(tiles.size <= MAX_VISIBLE_TILES)
            val z = tiles.first().zoom
            val n = 1 shl z
            assertTrue(tiles.any { it.x == 0 } && tiles.any { it.x == n - 1 })
            for (x in 0..960 step 80) for (y in 0..480 step 40) {
                val p = view.toGeographic(ScreenPoint(x.toDouble(), y.toDouble()))!!
                if (abs(p.latitudeDegrees) > 85.05112877) continue
                val col = ((p.longitudeDegrees + 180) * n / 360).toInt() % n
                val row = ((1 - asinh(tan(Math.toRadians(p.latitudeDegrees))) / PI) * n / 2).toInt()
                assertTrue(XyzTile(z, col, row) in tiles)
            }
        }
        val seam = radar(0.0, 0.0, 1000.0).visibleTiles(MapProfile.GEO, 8..8)
        assertEquals(4, seam.size)
        assertTrue(radar(89.0, 0.0, 1000.0).visibleTiles(MapProfile.GEO).isEmpty())
        assertEquals(MAX_VISIBLE_TILES, radar(80.0, 0.0, 600000.0).visibleTiles(MapProfile.GEO, 12..12).size)
    }

    @Test
    fun offDoesNotFetchAndFailuresAreIsolated() = runBlocking {
        val calls = AtomicInteger()
        val source = TileSource { tile ->
            calls.incrementAndGet()
            when {
                tile.x == 127 -> throw IOException()
                tile.y == 127 -> TileResponse(byteArrayOf(26, 12, 4))
                else -> TileResponse(marker)
            }
        }
        val tiles = MapTiles("test", "1", source, zooms = 8..8)
        val view = radar(0.0, 0.0, 1000.0)
        assertTrue(tiles.load(view, MapProfile.OFF).toList().isEmpty())
        assertEquals(0, calls.get())
        assertEquals(1, tiles.load(view, MapProfile.GEO).toList().size)
        assertEquals(4, calls.get())
        val fallback = MapTiles("test", "1", source, demo = TileSource { TileResponse(marker) }, zooms = 8..8)
        assertEquals(4, fallback.load(view, MapProfile.NAV).toList().size)
    }

    @Test
    fun changingViewCancelsPendingTilesWhileReadyNeighbourIsPublished() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = AtomicInteger()
        val source = TileSource { tile ->
            if (tile.x == 127) {
                started.complete(Unit)
                try { awaitCancellation() } finally { cancelled.incrementAndGet() }
            }
            started.await()
            TileResponse(marker)
        }
        val tiles = MapTiles("test", "1", source, zooms = 8..8)
        val views = MutableStateFlow(radar(0.0, 0.0, 1000.0))
        val next = radar(10.0, 10.0, 1000.0)
        val received = mutableListOf<RadarGeometry>()
        val job = launch {
            views.collectLatest { view ->
                tiles.load(view, MapProfile.GEO).collect {
                    received.add(view)
                    views.value = next
                }
            }
        }
        try {
            withTimeout(5000) { while (next !in received) yield() }
            assertTrue(cancelled.get() > 0)
            assertTrue(received.dropWhile { it !== next }.all { it === next })
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test fun onlineLoadsShareFourPermitsAndOffIsSilent() = runBlocking {
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val tiles = MapTiles("controlled", "1", TileSource {
            val n = active.incrementAndGet()
            maximum.updateAndGet { maxOf(it, n) }
            try { release.await(); null } finally { active.decrementAndGet() }
        }, zooms = 8..8, openFreeMap = true)
        val view = radar(0.0, 0.0, 1000.0)
        assertTrue(tiles.load(view, MapProfile.OFF).toList().isEmpty())
        assertEquals(0, maximum.get())
        val loads = List(3) { launch { tiles.load(view, MapProfile.GEO).toList() } }
        try {
            withTimeout(5000) { while (active.get() < 4) yield() }
        } finally { release.complete(Unit) }
        loads.forEach { it.join() }
        assertEquals(4, maximum.get())
        assertEquals(0, active.get())
    }

    // MVT v2, one point at (0,0) in a layer named "x".
    private val marker = byteArrayOf(26, 17, 10, 1, 120, 18, 7, 24, 1, 34, 3, 9, 0, 0, 40, -128, 32, 120, 2)
}
