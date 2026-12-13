package com.yenot.atm01.core.domain.maps

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** No default endpoint. Validators only live in this transport instance. */
class HttpsTiles(
    private val address: (XyzTile) -> URL,
    private val timeoutMs: Int = 8000,
    private val clock: () -> Long = System::currentTimeMillis,
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) : TileSource {
    init { require(timeoutMs > 0) }
    private data class Prior(val body: ByteArray, val tag: String?, val modified: String?, val policy: String)
    private val prior = LinkedHashMap<XyzTile, Prior>()
    private val blockedUntil = AtomicLong()

    override suspend fun fetch(tile: XyzTile): TileResponse? = withContext(Dispatchers.IO) {
        if (clock() < blockedUntil.get()) return@withContext null
        val url = address(tile)
        require(url.protocol == "https")
        val c = connect(url)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { c.disconnect() }
            try {
                if (continuation.isActive) continuation.resume(read(tile, c))
            } catch (e: IOException) {
                continuation.resumeWithException(e)
            } finally {
                c.disconnect()
            }
        }
    }

    private fun read(tile: XyzTile, c: HttpURLConnection): TileResponse? {
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.useCaches = false
        c.instanceFollowRedirects = false
        c.setRequestProperty("Accept-Encoding", "gzip")
        val old = synchronized(prior) { prior[tile] }
        old?.tag?.let { c.setRequestProperty("If-None-Match", it) }
        old?.modified?.let { c.setRequestProperty("If-Modified-Since", it) }
        val code = c.responseCode
        val now = clock()
        fun header(key: String) = c.getHeaderField(key)
        if (code == 429 || code == 503) {
            val value = header("Retry-After").orEmpty().trim()
            val until = value.toLongOrNull()?.coerceIn(0, (Long.MAX_VALUE-now)/1000)?.let { now + it*1000 }
                ?: runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
                    .getOrDefault(now + 60000)
            blockedUntil.updateAndGet { maxOf(it, until) }
            return null
        }
        val reuse = old.takeIf { code == 304 }
        val bytes = when (code) {
            304 -> reuse?.body ?: throw IOException("Unsolicited 304")
            404, 410 -> {
                synchronized(prior) { prior.remove(tile) }
                return null
            }
            200 -> c.inputStream.use { stream ->
                val decoded = when (header("Content-Encoding")?.lowercase()) {
                    "gzip" -> GZIPInputStream(stream)
                    "identity", null -> stream
                    else -> throw IOException("Unsupported encoding")
                }
                decoded.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count + output.size() > MvtDecoder.MAX_TILE_BYTES) throw IOException("Oversized tile")
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
            }
            else -> throw IOException("Tile HTTP $code")
        }
        val policy = c.headerFields.entries.filter { it.key.equals("Cache-Control", true) }
            .flatMap { it.value }.joinToString(",").ifBlank { reuse?.policy.orEmpty() }
        val directives = policy.lowercase().split(',').map { it.trim() }
        val banned = header("Vary") != null || directives.any { it.substringBefore('=') in listOf("private", "no-store") }
        val tag = header("ETag") ?: reuse?.tag
        val modified = header("Last-Modified") ?: reuse?.modified
        synchronized(prior) {
            prior.remove(tile)
            if (!banned && (tag != null || modified != null)) {
                if (prior.size >= 8) prior.remove(prior.keys.first())
                prior[tile] = Prior(bytes, tag, modified, policy)
            }
        }
        val maxAge = directives.singleOrNull { it.startsWith("max-age=") }
            ?.substringAfter('=')?.trim('"')?.toLongOrNull()
        val age = maxOf(header("Age")?.toLongOrNull() ?: 0L, (now - c.getHeaderFieldDate("Date", now)) / 1000, 0L)
        val ttl = if (banned || directives.any { it.startsWith("no-cache") }) null
            else maxAge?.takeIf { it > age }?.let { Duration.ofSeconds(it - age) }
        return TileResponse(bytes, ttl)
    }
}
