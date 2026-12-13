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
