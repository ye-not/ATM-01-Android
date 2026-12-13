package com.yenot.atm01.core.domain.maps

import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HttpsTilesTest {
    private val url = URL("https://example.invalid/")
    private val tile = XyzTile(1,1,1)
    private class Response(url: URL, val status: Int, val fields: Map<String,String>, val bytes: ByteArray) : HttpURLConnection(url) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String?) = fields[name]
        override fun getHeaderFields() = fields.mapValues { listOf(it.value) }
        override fun getInputStream() = bytes.inputStream()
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
