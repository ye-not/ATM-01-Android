package com.yenot.atm01

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.maps.*
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.data.maps.MapTileCache
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MapTileCacheTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val key = TileKey("fixture", "v1", XyzTile(8, 154, 79))
    private fun database(test: (File) -> Unit) {
        val file = File.createTempFile("tiles-", ".db", context.cacheDir)
        try { test(file) } finally { SQLiteDatabase.deleteDatabase(file) }
    }

    @Test fun physicalLimitAndRecovery() = database { file ->
        val bytes = ByteArray(16384) { 7 }
        val cache = MapTileCache(file)
        val cap = 1024L*1024
        cache.resizeBytes(cap)
        var peak = 0L
        repeat(72) {
            cache.write(key.copy(revision="r$it"),bytes,100)
            peak = maxOf(peak,cache.physical(),cache.peakBytes)
        }
        assertTrue(peak <= cap)
        val steady = cache.physical()
        assertNull(cache.read(key.copy(revision="r0"),1))
        assertNotNull(cache.read(key.copy(revision="r71"),1))
        cache.resizeBytes(cap/2)
        assertTrue(cache.physical() <= cap/2)
        val resized = cache.physical()
        val epoch = cache.generation
        cache.clear()
        cache.commit(epoch,key,bytes)
        assertNull(cache.read(key,0))
        assertTrue(runCatching { cache.resizeBytes(1024) }.isFailure)
        assertFalse(cache.ready)
        assertEquals(cap/2,cache.capacity)
        cache.resizeBytes(cap)
        cache.available = { 0 }
        assertTrue(runCatching { cache.commit(cache.generation,key,bytes) }.isFailure)
        assertFalse(cache.ready)
        cache.available = { Long.MAX_VALUE }
        cache.resizeBytes(cap)
        assertNull(cache.read(key,0))
        cache.close()
        InstrumentationRegistry.getInstrumentation().sendStatus(0,android.os.Bundle().apply {
            putString("physical","peak=$peak steady=$steady resized=$resized clear="+cache.physical())
        })
    }

    @Test fun onlyDisplayedVersionIsAvailableOffline() = database { file ->
        val bytes = context.assets.open("test-maps/8-154-79.mvt").use { it.readBytes() }
        var version = "20261214_120000_pt"
        val meta = TileSource {
            val text = """{"tilejson":"3.0.0","tiles":["https://tiles.openfreemap.org/planet/$version/{z}/{x}/{y}.pbf"],"minzoom":0,"maxzoom":14}"""
            TileResponse(text.toByteArray(),Duration.ofHours(1))
        }
        val view = RadarGeometry(GeoPoint(55.95,37.4),960.0,480.0,74080.0)
        val cache = MapTileCache(file)
        cache.resize(256)
        val factory = { com.yenot.atm01.data.maps.Planet(cache,meta) {
            TileSource { tile -> if (tile.zoom == 8) TileResponse(bytes,Duration.ofHours(1)) else null }
        } }
        runBlocking {
            val service = factory()
            val layer = requireNotNull(service.resolve(true))
            val tile = key.copy(source="OpenFreeMap",revision=version)
            val data = layer.load(view,MapProfile.NAV).toList()
            assertNull(cache.read(tile,0))
            assertTrue(data.isNotEmpty())
            data.forEach { layer.presented(it) }
            cache.close()
            val offline = requireNotNull(factory().resolve(false))
            assertTrue(offline.load(view,MapProfile.NAV).toList().isNotEmpty())
            version = "20261215_000000_pt"
            service.resolve(false)
            assertNotSame(layer,service.resolve(true))
            assertTrue(requireNotNull(factory().resolve(false)).load(view,MapProfile.NAV).toList().isEmpty())
            service.resolve(false)
            version = "latest"
            service.resolve(true)
            assertTrue(service.degraded)
        }
        cache.close()
    }

    @Test
    fun lruSurvivesReopeningAndSeparatesSourcesAndRevisions() = database { file ->
        val second = key.copy(source = "another")
        val third = key.copy(revision = "v2")
        val bytes = ByteArray(100) { 3 }
        MapTileCache(file, 550L).use { cache ->
            cache.write(key, bytes, 10)
            cache.write(second, bytes, 10)
            assertNull(cache.read(third, 1))
            assertArrayEquals(bytes, cache.read(key, 1))
        }
        MapTileCache(file, 550L).use { cache ->
            cache.write(third, bytes, 10)
            assertNull(cache.read(second, 1))
            assertArrayEquals(bytes, cache.read(key, 1))
            assertArrayEquals(bytes, cache.read(third, 1))
        }
        MapTileCache(file, 280L).use { cache ->
            assertNull(cache.read(key, 1))
            assertArrayEquals(bytes, cache.read(third, 1))
            assertNull(cache.read(third, 10))
            cache.write(third, bytes, 20)
            cache.clear()
            assertNull(cache.read(third, 1))
        }
    }

    @Test
    fun damagedRecordIsDroppedAndUncommittedChangeRollsBack() = database { file ->
        val bytes = byteArrayOf(1, 2, 3)
        MapTileCache(file).use { it.write(key, bytes, 10) }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.beginTransaction()
            try { db.execSQL("UPDATE tiles SET body=X'00'") } finally { db.endTransaction() }
        }
        MapTileCache(file).use { assertArrayEquals(bytes, it.read(key, 1)) }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db -> db.execSQL("UPDATE tiles SET body=X'00'") }
        MapTileCache(file).use {
            assertNull(it.read(key, 1))
            it.write(key, bytes, 20)
            assertArrayEquals(bytes, it.read(key, 2))
        }
    }

    @Test
    fun profilesReuseBytesAndClearLeavesDemoAvailable() = database { file ->
        val demo = TileSource { tile ->
            if (tile != key.tile) null
            else TileResponse(context.assets.open("test-maps/8-154-79.mvt").use { it.readBytes() }, Duration.ofDays(90))
        }
        val count = AtomicInteger()
        val fake = TileSource { tile ->
            if (tile == key.tile) count.incrementAndGet()
            demo.fetch(tile)
        }
        val view = RadarGeometry(GeoPoint(55.95, 37.4), 960.0, 480.0, 74080.0)
        var clock = 0L
        MapTileCache(file).use { cache ->
            val tiles = MapTiles("fixture", "v1", fake, cache, zooms = 8..8, now = { clock })
            runBlocking {
                for (p in listOf(MapProfile.ATC, MapProfile.GEO, MapProfile.NAV)) {
                    assertTrue(tiles.load(view, p).toList().isNotEmpty())
                }
                assertEquals(1, count.get())
                clock = Duration.ofDays(30).toMillis()
                tiles.load(view, MapProfile.ATC).toList()
                assertEquals(2, count.get())
                cache.clear()
                val offline = MapTiles("fixture", "v1", TileSource { null }, cache, demo, 8..8)
                assertTrue(offline.load(view, MapProfile.GEO).toList().isNotEmpty())
                assertNull(cache.read(key, clock))
            }
        }
    }
}
