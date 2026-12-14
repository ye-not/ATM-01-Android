package com.yenot.atm01.data.live

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal class HttpReply(val status: Int, val body: String = "", val retryAfter: String? = null, val date: Long = 0)

internal fun interface AircraftHttp {
    suspend fun get(url: URL, apiKey: String?): HttpReply
}

internal class AircraftHttps(
    private val connectMs: Int = 5000,
    private val readMs: Int = 10000,
    private val open: (URL) -> HttpsURLConnection = {
        if (com.yenot.atm01.blockExternalTransport()) throw IOException("Isolated transport")
        it.openConnection() as HttpsURLConnection
    }
) : AircraftHttp {
    init {
        require(connectMs > 0 && readMs > 0)
    }

    override suspend fun get(url: URL, apiKey: String?): HttpReply = withContext(Dispatchers.IO) {
        require(url.protocol == "https")
        val connection = open(url)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { connection.disconnect() }
            try {
                if (!continuation.isActive) return@suspendCancellableCoroutine
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = connectMs
                connection.readTimeout = readMs
                connection.setRequestProperty("Accept", "application/json")
                apiKey?.let { connection.setRequestProperty("X-Api-Key", it) }
                val status = connection.responseCode
                val body = if (status == 200) connection.inputStream.use { input ->
                    val bytes = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (continuation.isActive) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (bytes.size() + count > 8 * 1024 * 1024) throw InvalidPayload()
                        bytes.write(buffer, 0, count)
                    }
                    bytes.toString("UTF-8")
                } else ""
                continuation.resume(HttpReply(status, body, connection.getHeaderField("Retry-After"),connection.date))
            } catch (error: Exception) {
                continuation.resumeWithException(error)
            } finally {
                connection.disconnect()
            }
        }
    }
}

internal class InvalidPayload : IOException()
