package com.yenot.atm01.data.maps

import android.content.Context
import com.yenot.atm01.core.domain.maps.*
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.IOException
import java.net.URI

internal const val TILE_ROOT = "https://tiles.openfreemap.org/planet/"

internal fun versionOf(bytes: ByteArray): String {
    require(bytes.size in 1..65536)
    val json = JSONObject(bytes.decodeToString())
    require(json.getString("tilejson").matches(Regex("[23][.][0-9]+[.][0-9]+")))
    require(json.getInt("minzoom") == 0 && json.getInt("maxzoom") == 14)
    val urls = json.getJSONArray("tiles")
    require(urls.length() == 1)
    val url = urls.getString(0)
    val version = url.removePrefix(TILE_ROOT).substringBefore('/')
    require(version.matches(Regex("[0-9]{8}_[0-9]{6}_pt")))
    if (json.has("bounds")) {
        val b = json.getJSONArray("bounds")
        require(b.length() == 4 && b.getDouble(0) in -180.0..180.0 &&
            b.getDouble(2) in -180.0..180.0 && b.getDouble(1) in -90.0..90.0 &&
            b.getDouble(3) in -90.0..90.0 && b.getDouble(0) < b.getDouble(2) && b.getDouble(1) < b.getDouble(3))
    }
    require(url == "$TILE_ROOT$version/{z}/{x}/{y}.pbf")
    return version
}

internal class Planet(private val disk: MapTileCache,
    private val metadata: TileSource = HttpsTiles({ URI.create(TILE_ROOT+"latest").toURL() },reuseFresh=true),
    private val transport: (String) -> TileSource = { revision ->
        HttpsTiles({ tile -> URI.create("$TILE_ROOT$revision/${tile.zoom}/${tile.x}/${tile.y}.pbf").toURL() },reuseFresh=true)
    }) {
    private val mutex = kotlinx.coroutines.sync.Mutex()
    private var checkedEpoch = -1L
    private var checkedOnline = false
    private var refreshAt = 0L
    private val sentinel = XyzTile(0,0,0)
    private val info = TileKey("metadata","TileJSON",sentinel)
    private var cacheState = false
    private var current: MapTiles? = null
    private var savedGeneration = -1L
    private var lastOnline = false
    @Volatile var version = "UNKNOWN"
        private set
    @Volatile var degraded = false
        private set

    suspend fun resolve(online: Boolean): MapTiles? = mutex.withLock {
        val epoch = disk.generation
        if (!online && !disk.ready) return@withLock null
        if (current != null && cacheState == disk.ready && online == checkedOnline &&
            (!online || System.currentTimeMillis() < refreshAt) && checkedEpoch == epoch)
            return@withLock current
        val response = if (online) try {
            MapTiles.sharedRequests.withPermit { metadata.fetch(sentinel) }
        } catch (_: IOException) { null } else null
        refreshAt = System.currentTimeMillis() + (response?.maxAge?.seconds?.coerceIn(1,86400) ?: 10L)*1000
        val valid = response?.let { runCatching { versionOf(it.bytes) }.getOrNull() }
        degraded = online && valid == null
        val revision = valid ?: runCatching {
            if (!disk.ready) return@withLock null
            disk.read(info,System.currentTimeMillis())?.let(::versionOf)
        }.getOrNull() ?: return@withLock null
        if (valid != null && response?.maxAge != null && disk.ready && (version != valid || savedGeneration != epoch))
            try { disk.commit(epoch,info,response.bytes); savedGeneration = epoch } catch (_: IOException) { degraded = true }
        checkedEpoch = epoch
        checkedOnline = online
        val useNetwork = online && valid != null
        if (version != revision || lastOnline != useNetwork || current == null || cacheState != disk.ready) {
            cacheState = disk.ready
            version = revision
            lastOnline = useNetwork
            current = MapTiles("OpenFreeMap",revision,transport(revision),disk.takeIf { it.ready },zooms=0..14,
                openFreeMap=true,offline=!useNetwork)
        }
        current
    }
}

internal object MapProvider {
    private var ordinary: MapTileCache? = null
    @Synchronized fun cache(context: Context) = ordinary ?: MapTileCache(
        context.noBackupFilesDir.resolve("ordinary-map.db")
    ).also { ordinary = it }
    val planet by lazy { Planet(checkNotNull(ordinary)) }
    val tiles by lazy {
        MapTiles("OpenFreeMap","resolver",TileSource { null },zooms=0..14,openFreeMap=true,
            resolve = { planet.resolve(it) })
    }
}
