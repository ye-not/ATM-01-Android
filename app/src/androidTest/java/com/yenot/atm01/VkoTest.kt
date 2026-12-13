package com.yenot.atm01

import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.maps.*
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.data.maps.*
import java.io.File
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VkoTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun packageCoverageAndClear() = runBlocking {
        val tiles = MapTiles("fixture", "synthetic", TileSource { tile ->
            if (tile.x !in 154..155 || tile.y != 79) null
            else TileResponse(context.assets.open("test-maps/8-${tile.x}-79.mvt").use { it.readBytes() })
        }, zooms = 8..8)
        val center = RadarGeometry(GeoPoint(55.95,37.4),960.0,480.0,37040.0)
        val scene = tiles.load(center,MapProfile.GEO).toList().flatten()
        assertEquals("READY",tiles.status.state)
        assertTrue(tiles.status.used > 0)
        assertEquals(0,tiles.status.errors)
        assertTrue(scene.any { it.layer == "roads" })
        assertTrue(scene.any { it.layer == "water" })
        assertTrue(tiles.load(RadarGeometry(GeoPoint(40.0,-73.0),960.0,480.0,37040.0),MapProfile.NAV).toList().isEmpty())
        assertEquals("NO DATA",tiles.status.state)
        val tmp = File.createTempFile("clear",".db",context.cacheDir)
        try { MapTileCache(tmp).use { it.clear() } } finally { SQLiteDatabase.deleteDatabase(tmp) }
        assertEquals(scene.size, tiles.load(center,MapProfile.ATC).toList().flatten().size)
    }
    @Test fun decodeEveryCell() = runBlocking {
        val cells = context.assets.list("test-maps")!!
        assertEquals(2, cells.size)
        for (id in cells) {
            val (z,x,y) = id.removeSuffix(".mvt").split("-").map { it.toInt() }
            val tile = context.assets.open("test-maps/$id").use { it.readBytes() }
            assertTrue(id, MvtDecoder.decode(XyzTile(z,x,y),tile)!!.isNotEmpty())
        }
        assertTrue(context.assets.list("night")!!.none { it.startsWith("vko.") })
    }
}
