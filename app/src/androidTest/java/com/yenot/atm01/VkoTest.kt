package com.yenot.atm01

import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.maps.*
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.data.AssetDatabase
import com.yenot.atm01.data.maps.*
import java.util.zip.GZIPInputStream
import java.io.File
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VkoTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun packageCoverageAndClear() = runBlocking {
        val tiles = Vnukovo.tiles(context)
        val center = RadarGeometry(GeoPoint(55.591499,37.261501),960.0,480.0,37040.0)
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
        val db = AssetDatabase("vko").open(context)
        try {
            db.rawQuery("SELECT id,mvt FROM tiles",null).use { cursor ->
                assertEquals(548,cursor.count)
                while(cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    val (z,x,y) = id.split("-").map { it.toInt() }
                    val tile = GZIPInputStream(cursor.getBlob(1).inputStream()).use { it.readBytes() }
                    assertNotNull(id,MvtDecoder.decode(XyzTile(z,x,y),tile))
                }
            }
        } finally { db.close() }
    }
}
