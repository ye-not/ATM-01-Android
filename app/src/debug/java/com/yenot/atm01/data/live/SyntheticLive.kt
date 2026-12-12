package com.yenot.atm01.data.live

import android.os.SystemClock
import com.yenot.atm01.core.domain.datasource.*
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.radar.UUEE_REFERENCE
import java.util.UUID
import kotlinx.coroutines.delay

/** Offline debug scene. Only the transport is substituted. */
internal object SyntheticLive {
    @Volatile var unavailable: Set<String> = emptySet()

    fun session(): LivePolling {
        val origin = SystemClock.elapsedRealtime()
        val sources = standbyProviders.mapIndexed { index, config ->
            val provider = config.provider
            val transport = AircraftHttp { _, _ ->
                delay(35L + index * 30)
                if (provider.id in unavailable) HttpReply(503) else {
                    val seconds = (SystemClock.elapsedRealtime() - origin) / 1000.0
                    val now = System.currentTimeMillis()
                    val time = if (provider.milliseconds) now.toString() else (now / 1000.0).toString()
                    val ids = listOf(0, 1 + index, 4 + index, 7 + index)
                    val rows = ids.joinToString(",") { id ->
                        val age = if (id == 0 && (seconds.toInt() / 3) % 3 != index) 2.5 else 0.3
                        aircraft(id, seconds - age, age, index)
                    }
                    HttpReply(200, """{"now":$time,"total":4,"count":4,"ac":[$rows]}""")
                }
            }
            val adapter = LiveAdapter(provider, { UUID.randomUUID().toString() }, transport)
            val unit = if (provider is Provider.FlyItaly) 1000.0 else 1852.0
            PollingSource(adapter, PollPolicy(true, 1000, 750, if (index == 2) 68000.0 else 463000.0,
                unit, maxBackoffMs = 4000))
        }
        return LivePolling(sources)
    }

    private fun aircraft(id: Int, elapsed: Double, age: Double, provider: Int): String {
        val bearing = (315 + id * 36) % 360
        val distance = if (id == 0) 12 else if (id % 2 == 0) 20 else 31
        val start = SphericalGeodesy.direct(UUEE_REFERENCE, bearing.toDouble(), distance * 1852.0).destination
        val track = (bearing + 90) % 360
        val speed = 260 + id * 20
        val point = SphericalGeodesy.direct(start, track.toDouble(), elapsed.coerceAtLeast(0.0) * speed * 1852 / 3600).destination
        val code = when {
            id != 0 -> ""","squawk":"1200" """
            provider == 0 -> ""","squawk":"7700" """
            else -> ""
        }
        return """{"hex":"ab10${10 + id}","flight":"TST${410 + id}","type":"adsb_icao","t":"A320",
            "lat":${point.latitudeDegrees},"lon":${point.longitudeDegrees},"alt_baro":${8500 + 3000 * id},
            "gs":$speed,"track":$track,"baro_rate":0,"seen":$age,"seen_pos":$age$code}"""
    }
}
