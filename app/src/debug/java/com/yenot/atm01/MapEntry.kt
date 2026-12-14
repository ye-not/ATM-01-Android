package com.yenot.atm01

import com.yenot.atm01.core.domain.maps.*

@Volatile internal var instrumentationMaps = false
internal fun applicationMaps() = if (instrumentationMaps) fixtureMaps() else com.yenot.atm01.data.maps.MapProvider.tiles

// Synthetic MVT point named "fix" at UUWW, extent 4096. No geographic basemap data.
internal fun fixtureMaps() = MapTiles("fixture", "point", TileSource { tile ->
    if (tile == XyzTile(8, 154, 80))
        TileResponse(byteArrayOf(26, 21, 10, 3, 102, 105, 120, 18, 9, 24, 1, 34, 5, 9, -24, 31, -8, 14, 40, -128, 32, 120, 2))
    else null
}, zooms = 8..8)

internal fun blockExternalTransport() = instrumentationMaps
