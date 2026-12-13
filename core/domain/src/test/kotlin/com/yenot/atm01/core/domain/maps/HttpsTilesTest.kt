package com.yenot.atm01.core.domain.maps

import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Test

class HttpsTilesTest {
    private val url = URL("https://example.invalid/")
    private val tile = XyzTile(1,1,1)
    private open class Response(url: URL, val status: Int, val fields: Map<String,String>, val bytes: ByteArray) : HttpURLConnection(url) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String?) = fields[name]
        override fun getHeaderFields() = fields.mapValues { listOf(it.value) }
        override fun getInputStream(): InputStream = bytes.inputStream()
    }

    @Test fun rawAndInflatedBudgetsAreIndependent() = runBlocking {
        val huge = ByteArray(MvtDecoder.MAX_TILE_BYTES + 1)
        val gzip = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(huge) } }.toByteArray()
        for (body in listOf(huge, gzip, gzip + huge)) {
            val fields = if (body === huge) emptyMap() else mapOf("Content-Encoding" to "gzip")
            val source = HttpsTiles({ url }) { Response(url, 200, fields, body) }
            assertTrue(runCatching { source.fetch(tile) }.exceptionOrNull() is IOException)
            assertEquals(0, source.activeRequests)
        }
    }

    @Test fun cancellationAndDeadlineInterruptBlockedRead() = runBlocking {
        for (cancel in listOf(false, true)) {
            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            val closed = java.util.concurrent.CountDownLatch(1)
            val c = object : Response(url,200,emptyMap(),byteArrayOf()) {
                override fun disconnect() { closed.countDown() }
                override fun getInputStream() = object : InputStream() {
                    override fun read(): Int {
                        started.complete(Unit)
                        check(closed.await(3, java.util.concurrent.TimeUnit.SECONDS))
                        throw IOException("closed")
                    }
                }
            }
            val source = HttpsTiles({ url }, deadlineMs = if (cancel) 5000 else 300) { c }
            val job = async { runCatching { source.fetch(tile) } }
            kotlinx.coroutines.withTimeout(1500) { started.await() }
            if (cancel) job.cancel()
            kotlinx.coroutines.withTimeout(2000) { job.join() }
            if (!cancel) assertTrue(job.await().exceptionOrNull() is IOException)
            assertEquals(0L, closed.count)
            assertEquals(0, source.activeRequests)
        }
    }

    @Test fun onlinePolicyHonorsAgeRevalidationAndProhibitions() = runBlocking {
        var time = 0L
        var calls = 0
        var reply = Response(url, 200, mapOf("Age" to "50", "Cache-Control" to "max-age=60",
            "ETag" to "v1", "Vary" to "Accept-Encoding"), byteArrayOf(1))
        val source = HttpsTiles({ url }, clock = { time }, reuseFresh = true) { calls++; reply }
        source.fetch(tile)
        assertFalse(reply.useCaches)
        assertFalse(reply.instanceFollowRedirects)
        assertTrue(reply.getRequestProperty("User-Agent").contains("ATM-01"))
        time = 9999
        assertEquals(1, source.fetch(tile)!!.bytes.single().toInt())
        assertEquals(1, calls)
        time++
        reply = Response(url, 304, mapOf("Cache-Control" to "no-cache"), byteArrayOf())
        repeat(2) { source.fetch(tile) }
        assertEquals(3, calls)
        assertEquals("v1", reply.getRequestProperty("If-None-Match"))
        for (directive in listOf("private", "no-store")) {
            repeat(2) {
                reply = Response(url, 200, mapOf("ETag" to "secret", "Cache-Control" to "$directive, max-age=60"), byteArrayOf(2))
                assertNull(source.fetch(tile)!!.maxAge)
                if (it == 1) assertNull(reply.getRequestProperty("If-None-Match"))
            }
        }
        assertEquals(7, calls)
        val disk = object : TileCache {
            override fun read(key: TileKey, now: Long): ByteArray? = error("disk read")
            override fun write(key: TileKey, bytes: ByteArray, expires: Long) = error("disk write")
            override fun clear() = error("disk clear")
        }
        assertThrows(IllegalArgumentException::class.java) {
            MapTiles("OpenFreeMap", "latest", source, cache = disk, openFreeMap = true)
        }
        Unit
    }

    @Test fun gzipValidationAndRestrictions() = runBlocking {
        var clock = 0L
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(42) }
        var c = Response(url,200,mapOf("Cache-Control" to "max-age=90","Age" to "10","Content-Encoding" to "gzip",
            "ETag" to "abc","Last-Modified" to "date"),out.toByteArray())
        val transport = HttpsTiles({ url }, 700, { clock }) { c }
        assertEquals(80L,transport.fetch(tile)!!.maxAge!!.seconds)
        assertEquals(700,c.readTimeout)
        c = Response(url,304,mapOf("Cache-Control" to "no-cache"),byteArrayOf())
        val validated = transport.fetch(tile)!!
        assertEquals("abc",c.getRequestProperty("If-None-Match"))
        assertEquals("date",c.getRequestProperty("If-Modified-Since"))
        assertNull(validated.maxAge)
        assertArrayEquals(byteArrayOf(42),validated.bytes)
        c = Response(url,200,mapOf("Cache-Control" to "no-store,max-age=90"),byteArrayOf())
        assertNull(transport.fetch(tile)!!.maxAge)
        c = Response(url,429,mapOf("Retry-After" to "5"),byteArrayOf())
        assertNull(transport.fetch(tile))
        assertNull(c.getRequestProperty("If-None-Match"))
        c = Response(url,500,emptyMap(),byteArrayOf())
        assertNull(transport.fetch(tile))
        clock=5001
        assertTrue(runCatching { transport.fetch(tile) }.exceptionOrNull() is IOException)
    }
}
