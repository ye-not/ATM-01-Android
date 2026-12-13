package com.yenot.atm01.data.maps

import android.content.Context
import com.yenot.atm01.core.domain.maps.HttpsTiles
import com.yenot.atm01.core.domain.maps.MapTiles
import java.net.URI

internal object MapProvider {
    // Shared across navigation and activity recreation, including the HTTP throttle.
    val tiles by lazy {
        MapTiles("OpenFreeMap", "latest", HttpsTiles({ tile ->
            URI.create("https://tiles.openfreemap.org/planet/latest/${tile.zoom}/${tile.x}/${tile.y}.pbf").toURL()
        }, reuseFresh = true), zooms = 0..14, openFreeMap = true)
    }

    // Only the settings and maintenance paths have access to legacy storage.
    private var ordinary: MapTileCache? = null
    @Synchronized fun cache(context: Context) = ordinary ?: MapTileCache(
        context.noBackupFilesDir.resolve("ordinary-map.db")
    ).also { ordinary = it }
}
