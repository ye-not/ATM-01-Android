package com.yenot.atm01.core.domain.maps

import com.yenot.atm01.core.domain.radar.RadarGeometry
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val generation: Long get() = 0
    fun commit(expected: Long, key: TileKey, bytes: ByteArray) {
        if (generation == expected) write(key,bytes,Long.MAX_VALUE)
    }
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
    val openFreeMap: Boolean = false,
    val resolve: (suspend (Boolean) -> MapTiles?)? = null,
    val offline: Boolean = false
) {
    private val permits = sharedRequests
    companion object { val sharedRequests = Semaphore(4) }
    private data class Pending(val key: TileKey, val data: ByteArray, val generation: Long)
    private val pending = java.util.IdentityHashMap<List<MapFeature>,Pending>()

    @Synchronized private fun stage(data: List<MapFeature>, key: TileKey, bytes: ByteArray, generation: Long) {
        if (data.isEmpty()) return
        pending.entries.removeAll { it.value.key == key }
        if (pending.size < 24 && pending.values.sumOf { it.data.size } + bytes.size <= 8*1024*1024)
            pending[data] = Pending(key,bytes,generation)
    }

    @Synchronized fun discardPending() { pending.clear() }

    suspend fun presented(data: List<MapFeature>) {
        val item = synchronized(this) { pending.remove(data) } ?: return
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            try { cache?.commit(item.generation,item.key,item.data) }
            catch (_: IOException) { status = status.copy(state = "CACHE WRITE ERROR") }
        }
    }


    init { require(!openFreeMap || demo == null && (cache == null || revision.matches(Regex("[0-9]{8}_[0-9]{6}_pt")))) }

    private val http = transport as? HttpsTiles
    val retryInMs get() = http?.retryInMs ?: 0L
    private val progress = kotlinx.coroutines.flow.MutableStateFlow(TileStatus())
    val updates: kotlinx.coroutines.flow.StateFlow<TileStatus> = progress
    var status: TileStatus
        get() = progress.value.copy(requests = http?.activeRequests ?: 0)
        private set(value) { progress.value = value }
    fun report(layer: TileStatus) { status = layer }
    private var active: Any? = null

    // A window owns only visible tile jobs. Common jobs survive CENTER changes.
    fun window(views: Flow<RadarGeometry>): Flow<List<List<MapFeature>>> = channelFlow {
        val jobs = mutableMapOf<XyzTile,kotlinx.coroutines.Job>()
        val visible = mutableMapOf<XyzTile,List<MapFeature>>()
        val expires = mutableMapOf<XyzTile,Long>()
        val errors = mutableSetOf<XyzTile>()
        fun emitWindow() {
            val ready = visible.values.filter { it.isNotEmpty() }
            status = TileStatus(when {
                retryInMs > 0 -> http?.reason ?: "BACKOFF"
                ready.isNotEmpty() && errors.isNotEmpty() -> "PARTIAL"
                ready.isNotEmpty() && offline -> "OFFLINE CACHE"
                ready.isNotEmpty() -> "READY"
                visible.size < jobs.size -> "LOADING"
                errors.isNotEmpty() -> "READ ERROR"
                else -> "NO DATA"
            }, ready.size,errors.size)
            trySend(ready)
        }
        views.collect { view ->
            val keys = view.visibleTiles(MapProfile.NAV,zooms).toSet()
            for (tile in jobs.keys - keys) {
                jobs.remove(tile)?.cancel()
                visible.remove(tile)?.let { synchronized(this@MapTiles) { pending.remove(it) } }
                expires.remove(tile)
                errors.remove(tile)
            }
            // Revalidate expired visible tiles on interaction, never on a background timer.
            for (tile in keys) {
                if (jobs[tile]?.isCompleted == true && (expires[tile] ?: Long.MAX_VALUE) <= now())
                    jobs.remove(tile)
            }
            for (tile in keys - jobs.keys) {
                jobs[tile] = launch {
                    for (attempt in 0..2) {
                        val wait = retryInMs
                        if (wait > 0) kotlinx.coroutines.delay(wait)
                        var failed = false
                        var expiry = Long.MAX_VALUE
                        val data = permits.withPermit {
                            withContext(Dispatchers.IO) { readTile(tile, { expiry = it }) { failed = true } }
                        }
                        ensureActive()
                        if (failed) errors.add(tile) else errors.remove(tile)
                        expires[tile] = expiry
                        visible[tile] = data
                        emitWindow()
                        if (retryInMs == 0L || data.isNotEmpty()) break
                    }
                }
            }
            emitWindow()
        }
    }.buffer(kotlinx.coroutines.channels.Channel.CONFLATED)
        // Serialize window bookkeeping, keeping I/O and decoding parallel under permits.
        .flowOn(Dispatchers.Default.limitedParallelism(1))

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

    private suspend fun readTile(tile: XyzTile, expires: (Long) -> Unit = {}, failed: () -> Unit): List<MapFeature> {
        val key = TileKey(source, revision, tile)
        val epoch = cache?.generation ?: 0L
        val saved = try { cache?.read(key, now()) } catch (_: IOException) { failed(); null }
        if (saved != null) MvtDecoder.decode(tile, saved, openMapTiles = openFreeMap)?.let { return it } ?: failed()
        currentCoroutineContext().ensureActive()
        if (offline) { failed(); return emptyList() }
        val response = try { transport.fetch(tile) } catch (_: IOException) { failed(); null }
        if (response == null && retryInMs > 0) return emptyList()
        if (response != null) {
            val decoded = MvtDecoder.decode(tile, response.bytes, openMapTiles = openFreeMap)
            if (decoded == null) failed() else {
                val age = response.maxAge?.coerceAtMost(freshness)
                if (age != null && age > Duration.ZERO) {
                    expires(now() + age.toMillis())
                    currentCoroutineContext().ensureActive()
                    try {
                        if (openFreeMap && cache != null) stage(decoded,key,response.bytes,epoch)
                        else cache?.write(key, response.bytes, now() + age.toMillis())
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
