package com.yenot.atm01.core.domain.maps

import com.yenot.atm01.core.domain.radar.RadarGeometry
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class TileKey(val source: String, val revision: String, val tile: XyzTile)

// A response lifetime never overrides the storage policy of its source.
data class TileResponse(val bytes: ByteArray, val maxAge: Duration? = null)
fun interface TileSource {
    /** Null for no coverage, IOException for a failed read. Implementations must support cancellation. */
    suspend fun fetch(tile: XyzTile): TileResponse?
}

interface TileCache {
    fun read(key: TileKey, now: Long): ByteArray?
    fun write(key: TileKey, bytes: ByteArray, expires: Long)
    fun clear()
}

data class MapBounds(val west: Double, val south: Double, val east: Double, val north: Double)

data class TileStatus(val state: String = "IDLE", val used: Int = 0, val errors: Int = 0, val requests: Int = 0)

class MapTiles(
    private val source: String,
    private val revision: String,
    private val transport: TileSource,
    private val cache: TileCache? = null,
    private val demo: TileSource? = null,
    private val zooms: IntRange = 0..12,
    private val freshness: Duration = Duration.ofDays(30),
    private val now: () -> Long = System::currentTimeMillis,
    val coverage: MapBounds? = null,
    val openFreeMap: Boolean = false
) {
    private val permits = Semaphore(4)

    init { require(!openFreeMap || cache == null && demo == null) }

    private val http = transport as? HttpsTiles
    val retryInMs get() = http?.retryInMs ?: 0L
    private val progress = kotlinx.coroutines.flow.MutableStateFlow(TileStatus())
    val updates: kotlinx.coroutines.flow.StateFlow<TileStatus> = progress
    var status: TileStatus
        get() = progress.value.copy(requests = http?.activeRequests ?: 0)
        private set(value) { progress.value = value }
    private var active: Any? = null

    fun load(geometry: RadarGeometry, profile: MapProfile): Flow<List<MapFeature>> = channelFlow {
        val batch = Any()
        synchronized(this@MapTiles) {
            active = batch
            status = TileStatus("LOADING")
        }
        fun report(change: TileStatus.() -> TileStatus) = synchronized(this@MapTiles) {
            if (active === batch) status = status.change()
        }
        try {
            kotlinx.coroutines.coroutineScope {
                for (tile in geometry.visibleTiles(profile, zooms)) launch {
                    permits.withPermit {
                        val features = readTile(tile) { report { copy(errors = errors + 1) } }
                        ensureActive()
                        if (features.isNotEmpty()) {
                            send(features)
                            report { copy(used = used + 1) }
                        }
                    }
                }
            }
            report { copy(state = when {
                retryInMs > 0 -> http?.reason ?: "BACKOFF"
                errors > 0 -> "READ ERROR"
                used == 0 -> "NO DATA"
                else -> "READY"
            }) }
        } finally {
            report { if (state == "LOADING") copy(state = "INTERRUPTED") else this }
        }
    }.buffer(0).flowOn(Dispatchers.IO)

    private suspend fun readTile(tile: XyzTile, failed: () -> Unit): List<MapFeature> {
        val key = TileKey(source, revision, tile)
        val saved = try { cache?.read(key, now()) } catch (_: IOException) { failed(); null }
        if (saved != null) MvtDecoder.decode(tile, saved)?.let { return it } ?: failed()
        currentCoroutineContext().ensureActive()
        val response = try { transport.fetch(tile) } catch (_: IOException) { failed(); null }
        if (response == null && retryInMs > 0) return emptyList()
        if (response != null) {
            val decoded = MvtDecoder.decode(tile, response.bytes, openMapTiles = openFreeMap)
            if (decoded == null) failed() else {
                val age = response.maxAge?.coerceAtMost(freshness)
                if (age != null && age > Duration.ZERO) {
                    currentCoroutineContext().ensureActive()
                    try {
                        cache?.write(key, response.bytes, now() + age.toMillis())
                    } catch (_: IOException) {
                        failed()
                        // A read-only or full cache must not suppress a valid response.
                    }
                }
                return decoded
            }
        }
        currentCoroutineContext().ensureActive()
        val local = try { demo?.fetch(tile) } catch (_: IOException) { failed(); null }
        if (local == null) return emptyList()
        return MvtDecoder.decode(tile, local.bytes) ?: run { failed(); emptyList() }
    }
}
