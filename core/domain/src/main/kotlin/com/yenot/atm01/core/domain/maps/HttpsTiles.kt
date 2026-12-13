package com.yenot.atm01.core.domain.maps

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.withTimeoutOrNull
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
    private val timeoutMs: Int = 5000,
    private val clock: () -> Long = System::currentTimeMillis,
    private val deadlineMs: Long = 12000,
    private val reuseFresh: Boolean = false,
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) : TileSource {
    init { require(timeoutMs > 0 && deadlineMs > 0) }
    private data class Prior(val body: ByteArray, val tag: String?, val modified: String?, val policy: String,
                             val stored: Long, val expires: Long)
    private val prior = LinkedHashMap<XyzTile, Prior>(32, 0.75f, true)
    private val blockedUntil = AtomicLong()
    private val failures = AtomicInteger()
    private val active = AtomicInteger()
    val activeRequests get() = active.get()
    val retryInMs get() = (blockedUntil.get() - clock()).coerceAtLeast(0)
    @Volatile var reason: String? = null
        private set

    private fun pause(message: String, until: Long = 0) {
        val n = failures.getAndUpdate { minOf(it + 1, 5) }
        val next = maxOf(until, clock() + minOf(60000L, 2000L shl n))
        blockedUntil.updateAndGet { maxOf(it, next) }
        reason = message
    }

    override suspend fun fetch(tile: XyzTile): TileResponse? = withContext(Dispatchers.IO) {
        val now = clock()
        val cached = synchronized(prior) { prior[tile] }
        if (reuseFresh && cached != null && now in cached.stored until cached.expires)
            return@withContext TileResponse(cached.body, Duration.ofMillis(cached.expires - now))
        if (retryInMs > 0) return@withContext null
        val url = address(tile)
        require(url.protocol == "https")
        val c = connect(url)
        val stream = AtomicReference<InputStream?>()
        active.incrementAndGet()
        try {
            val result = withTimeoutOrNull(deadlineMs) {
                suspendCancellableCoroutine<Result<TileResponse?>> { continuation ->
                    continuation.invokeOnCancellation {
                        // Never wait for a socket close on the UI thread.
                        Dispatchers.IO.dispatch(continuation.context, Runnable {
                            runCatching { c.disconnect() }
                            runCatching { stream.getAndSet(null)?.close() }
                        })
                    }
                    if (continuation.isActive) {
                        try {
                            continuation.resume(Result.success(read(tile, c, stream) {
                                if (!continuation.isActive) throw IOException("Cancelled")
                            }))
                        } catch (e: IOException) {
                            continuation.resumeWithException(e)
                        }
                    }
                }
            } ?: throw IOException("Tile deadline")
            result.getOrThrow()
        } catch (e: IOException) {
            if (retryInMs == 0L) pause(if (e.message == "Tile deadline") "TIMEOUT" else "NETWORK ERROR")
            throw e
        } finally {
            active.decrementAndGet()
            c.disconnect()
        }
    }

    private fun bounded(input: InputStream, limit: Int, check: () -> Unit): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            check()
            val n = input.read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
            if (n < 0) return output.toByteArray()
            if (n == 0 || output.size() + n > limit) throw IOException("Invalid tile size")
            output.write(buffer, 0, n)
        }
    }

    private fun read(tile: XyzTile, c: HttpURLConnection, stream: AtomicReference<InputStream?>,
                     check: () -> Unit): TileResponse? {
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.useCaches = false
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "ATM-01-Android/0.0.6 (com.yenot.atm01)")
        c.setRequestProperty("Accept-Encoding", "gzip")
        val old = synchronized(prior) { prior[tile] }
        old?.tag?.let { c.setRequestProperty("If-None-Match", it) }
        old?.modified?.let { c.setRequestProperty("If-Modified-Since", it) }
        check()
        val code = c.responseCode
        check()
        val now = clock()
        fun header(key: String) = c.getHeaderField(key)
        if (code == 429 || code == 503) {
            val value = header("Retry-After").orEmpty().trim()
            val until = value.toLongOrNull()?.coerceIn(0, (Long.MAX_VALUE-now)/1000)?.let { now + it*1000 }
                ?: runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
                    .getOrDefault(now + 60000)
            pause("HTTP $code", until)
            return null
        }
        val reuse = old.takeIf { code == 304 }
        val bytes = when (code) {
            304 -> reuse?.body ?: throw IOException("Unsolicited 304")
            404, 410 -> {
                synchronized(prior) { prior.remove(tile) }
                return null
            }
            200 -> {
                val limit = MvtDecoder.MAX_TILE_BYTES
                if ((header("Content-Length")?.toLongOrNull() ?: 0L) > limit) throw IOException("Oversized tile")
                val raw = c.inputStream.use {
                    stream.set(it)
                    bounded(it, limit, check)
                }
                stream.set(null)
                when (header("Content-Encoding")?.lowercase()) {
                    "gzip" -> GZIPInputStream(raw.inputStream()).use { bounded(it, limit, check) }
                    "identity", null -> raw
                    else -> throw IOException("Unsupported encoding")
                }
            }
            else -> {
                pause("HTTP $code")
                throw IOException("Tile HTTP $code")
            }
        }
        check()
        if (retryInMs == 0L) {
            reason = null
            failures.set(0)
        }
        val policy = c.headerFields.entries.filter { it.key.equals("Cache-Control", true) }
            .flatMap { it.value }.joinToString(",").ifBlank { reuse?.policy.orEmpty() }
        val directives = policy.lowercase().split(',').map { it.trim() }
        val varies = c.headerFields.entries.filter { it.key.equals("Vary", true) }
            .flatMap { it.value }.flatMap { it.split(',') }
        val banned = varies.any { !it.trim().equals("Accept-Encoding", true) } ||
            directives.any { it.substringBefore('=').trim() in listOf("private", "no-store") }
        val tag = header("ETag") ?: reuse?.tag
        val modified = header("Last-Modified") ?: reuse?.modified
        val maxAge = directives.singleOrNull { it.startsWith("max-age=") }
            ?.substringAfter('=')?.trim('"')?.toLongOrNull()
        val age = maxOf(header("Age")?.toLongOrNull() ?: 0L, (now - c.getHeaderFieldDate("Date", now)) / 1000, 0L)
        val ttl = if (banned || directives.any { it.startsWith("no-cache") }) null
            else maxAge?.takeIf { it > age }?.let { Duration.ofSeconds(it - age) }
        val expires = now + (ttl?.seconds?.coerceAtMost(86400) ?: 0) * 1000
        synchronized(prior) {
            prior.remove(tile)
            if (!banned && (tag != null || modified != null || (reuseFresh && ttl != null))) {
                while (prior.size >= MAX_VISIBLE_TILES || prior.values.sumOf { it.body.size } + bytes.size > 8 * 1024 * 1024)
                    prior.remove(prior.keys.first())
                prior[tile] = Prior(bytes, tag, modified, policy, now, expires)
            }
        }
        return TileResponse(bytes, ttl)
    }
}
