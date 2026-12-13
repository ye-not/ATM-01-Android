package com.yenot.atm01.data.maps

import android.content.Context
import android.database.sqlite.SQLiteException
import com.yenot.atm01.core.domain.maps.*
import com.yenot.atm01.data.AssetDatabase
import java.io.IOException
import java.util.zip.GZIPInputStream

internal object Vnukovo {
    private val data = AssetDatabase("vko")
    private var ordinary: MapTileCache? = null
    @Synchronized fun cache(context: Context) = ordinary ?: MapTileCache(
        context.noBackupFilesDir.resolve("ordinary-map.db")
    ).also { ordinary = it }

    fun count(context: Context) = data.open(context).compileStatement("SELECT count(*) FROM tiles").use { it.simpleQueryForLong() }

    fun tiles(context: Context) = MapTiles("Protomaps", "20261212", TileSource { null },
        cache = cache(context),
        demo = TileSource { tile ->
            val key = "${tile.zoom}-${tile.x}-${tile.y}"
            try {
                data.open(context).rawQuery("SELECT mvt FROM tiles WHERE id=?", arrayOf(key)).use {
                    if (!it.moveToFirst()) null else GZIPInputStream(it.getBlob(0).inputStream()).use { input ->
                        TileResponse(input.readBytes())
                    }
                }
            } catch (e: SQLiteException) { throw IOException("Demo tile unavailable", e) }
        }, coverage = MapBounds(36.465, 55.142, 38.058, 56.041))
}
