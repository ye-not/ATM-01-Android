package com.yenot.atm01.data.live

import com.yenot.atm01.core.domain.datasource.*
import com.yenot.atm01.core.domain.tracking.*
import java.net.SocketTimeoutException
import java.net.URL
import java.security.cert.Certificate
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class LiveAdapterTest {
    private val query = AircraftQuery(55.25, -37.5, 18520.0)
    private val now = Instant.ofEpochSecond(1700000005)
    private val row = """{"hex":"ABC123","type":"adsb_icao","flight":" SIM12  ","r":"TEST","t":"A320",
        "lat":55.0,"lon":-37.0,"alt_baro":10000,"alt_geom":10100,"gs":180,"track":5,"true_heading":8,
        "baro_rate":-600,"squawk":"0700","seen_pos":1.25,"seen":0.4,"mlat":[]}"""
    private fun payload(rows: String, time: Long = 1700000000000) = """{"ac":[$rows],"now":$time}"""
    private fun adapter(provider: Provider, body: String, check: (URL, Boolean) -> Unit = { _, _ -> }) =
        LiveAdapter(provider, { UUID.randomUUID().toString() }, AircraftHttp { url, secret ->
            check(url, secret != null)
            HttpReply(200, body)
        }, now = { now })

    private suspend fun LiveAdapter.snapshot() =
        (observeAircraft(query).single() as DataSourceEvent.Snapshot).data

    @Test fun rawMessageTypeIsNotAnAircraftType() = runBlocking {
        suspend fun symbol(body: String): com.yenot.atm01.core.domain.radar.AircraftSymbol {
            val identity = adapter(Provider.AdsbFi,payload(body)).snapshot().aircraft.single().identity
            return com.yenot.atm01.core.domain.radar.AircraftSymbol.classify(identity.aircraftType,identity.category)
        }
        assertEquals("MEDIUM",symbol(row).name)
        val missing = row.replace(""""t":"A320",""","")
        assertEquals("UNKNOWN",symbol(missing).name)
        assertEquals("HELICOPTER",symbol(row.replace(""""t":"A320"""",""""category":"A7"""")).name)
    }

    @Test
    fun fiNormalizesUnitsIdentityAndTimes() = runBlocking {
        val fix = adapter(Provider.AdsbFi, payload(row)) { url, auth ->
            assertEquals("https://opendata.adsb.fi/api/v3/lat/55.25/lon/-37.5/dist/10", url.toString())
            assertFalse(auth)
        }.snapshot().aircraft.single()
        assertEquals("abc123", fix.identity.icao24)
        assertEquals("TEST", fix.identity.registration)
        assertEquals("A320", fix.identity.aircraftType)
        assertEquals("SIM12", fix.flight.callsign)
        assertEquals("0700", fix.squawk)
        assertEquals(true, fix.adsb)
        assertEquals(false, fix.mlat)
        assertEquals(3048.0, fix.position!!.barometricAltitudeMeters!!, 0.001)
        assertEquals(3078.48, fix.position!!.geometricAltitudeMeters!!, 0.001)
        assertEquals(92.6, fix.motion.groundSpeedMetersPerSecond!!, 0.001)
        assertEquals(-3.048, fix.motion.verticalRateMetersPerSecond!!, 0.001)
        assertEquals(5.0, fix.motion.trackDegrees)
        assertEquals(8.0, fix.motion.headingDegrees)
        assertEquals(now.minusMillis(6250), fix.position!!.updatedAt)
        assertEquals(now.minusMillis(5400), fix.lastSeenAt)
        assertEquals(now, fix.receivedAt)
    }

    @Test
    fun lolKeepsLocalAddressesSeparateAndUnknownsNull() = runBlocking {
        val rows = """{"hex":"~abcdef","type":"mlat","alt_baro":"ground","lat":0,"lon":0},
            {"hex":"012345","type":"adsb_other","mag_heading":12}"""
        val fixes = adapter(Provider.AdsbLol, payload(rows)) { url, auth ->
            assertEquals("https://api.adsb.lol/v2/point/55.25/-37.5/10", url.toString())
            assertTrue(auth)
        }.snapshot().aircraft
        assertEquals(2, fixes.size)
        assertTrue(fixes.all { it.identity.icao24 == null && it.nonIcao == true })
        assertEquals(true, fixes.first().motion.onGround)
        assertEquals(true, fixes.first().mlat)
        assertNull(fixes.first().position!!.updatedAt)
        assertNull(fixes.first().position!!.barometricAltitudeMeters)
        assertNull(fixes.last().motion.headingDegrees)
        assertNull(fixes.last().motion.groundSpeedMetersPerSecond)
        assertNull(fixes.last().lastSeenAt)
    }

    @Test
    fun italyUsesKilometresSecondsAndRequiresCredentials() = runBlocking {
        val italy = Provider.FlyItaly()
        val fix = adapter(italy, payload(row, 1700000000)) { url, auth ->
            assertEquals("https://api.flyitalyadsb.com/v2/lat/55.25/lon/-37.5/dist/19", url.toString())
            assertTrue(auth)
        }.snapshot().aircraft.single()
        assertEquals(now.minusMillis(6250), fix.position!!.updatedAt)
        val missing = LiveAdapter(italy, http = AircraftHttp { _, _ -> error("Unexpected request") })
        assertEquals(DataSourceErrorType.AUTHENTICATION, (missing.observeAircraft(query).single() as DataSourceEvent.Failure).error.type)
    }

    @Test
    fun limitsRejectOversizeQueriesWithoutSplitting() {
        for (provider in listOf(Provider.AdsbFi, Provider.AdsbLol, Provider.FlyItaly(), Provider.FlyItaly(FlyItalyPlan.STARTER))) {
            val max = if (provider is Provider.FlyItaly) provider.plan.maxKm!! * 1000.0 else 250 * 1852.0
            assertNotNull(provider.endpoint(query.copy(radiusMeters = max)))
            assertNull(provider.endpoint(query.copy(radiusMeters = max + 1)))
        }
    }

    @Test
    fun partialInvalidAndEmptyAreDistinct() = runBlocking {
        fun source(body: String) = adapter(Provider.AdsbFi, body)
        assertTrue(source(payload("")).snapshot().isEmpty)
        val broken = """{"hex":"abc124","lat":91,"lon":0}"""
        assertEquals(1, source(payload("null,{},$broken,$row")).snapshot().aircraftCount)
        for (body in listOf("bad", "{}", payload("null"), payload("{}"), payload("") + "x", """{"ac":[]}""")) {
            val failure = source(body).observeAircraft(query).single() as DataSourceEvent.Failure
            assertEquals(DataSourceErrorType.INVALID_RESPONSE, failure.error.type)
        }
    }

    @Test
    fun failuresAndRecoveryUseOneSubscription() = runBlocking {
        var attempt = 0
        val source = LiveAdapter(Provider.AdsbLol, http = AircraftHttp { _, key ->
            assertNull(key)
            when (++attempt) {
                1 -> HttpReply(401)
                2 -> HttpReply(429)
                3 -> HttpReply(503)
                4 -> throw SocketTimeoutException()
                else -> HttpReply(200, payload(""))
            }
        }, triggers = flow { repeat(5) { emit(Unit) } })
        val events = source.observeAircraft(query).toList()
        assertEquals(listOf(DataSourceErrorType.AUTHENTICATION, DataSourceErrorType.RATE_LIMIT,
            DataSourceErrorType.SERVER, DataSourceErrorType.TIMEOUT),
            events.filterIsInstance<DataSourceEvent.Failure>().map { it.error.type })
        assertTrue(events.last() is DataSourceEvent.Snapshot)
    }

    @Test
    fun cancellationDisconnectsInFlightHttps() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val closed = CountDownLatch(1)
        val transport = AircraftHttps(1234, 4321) { url ->
            object : HttpsURLConnection(url) {
                override fun connect() = Unit
                override fun disconnect() = closed.countDown()
                override fun usingProxy() = false
                override fun getCipherSuite() = ""
                override fun getLocalCertificates(): Array<Certificate>? = null
                override fun getServerCertificates() = emptyArray<Certificate>()
                override fun getResponseCode(): Int {
                    assertEquals(1234, connectTimeout)
                    assertEquals(4321, readTimeout)
                    assertFalse(instanceFollowRedirects)
                    started.complete(Unit)
                    closed.await(5, TimeUnit.SECONDS)
                    return 503
                }
            }
        }
        val source = LiveAdapter(Provider.AdsbFi, http = transport)
        val job = launch { source.observeAircraft(query).collect { fail() } }
        withTimeout(3000) {
            started.await()
            job.cancelAndJoin()
        }
        assertEquals(0L, closed.count)
        assertEquals(DataSourceState.IDLE, source.status.value.state)
    }

    @Test
    fun threeAdaptersProduceOneTrack() = runBlocking {
        val live = MultiSourceLive(listOf(adapter(Provider.AdsbFi, payload(row)),
            adapter(Provider.AdsbLol, payload(row)), adapter(Provider.FlyItaly(), payload(row, 1700000000))))
        val tracker = AircraftTracker(live.info.id, TrackingPolicy(Duration.ofSeconds(10),
            Duration.ofSeconds(20), Duration.ofSeconds(30), 10), TrackingClock { TrackingTime(now, Duration.ZERO) })
        tracker.collect(live, query)
        val frame = tracker.snapshots.value
        assertEquals("abc123", frame.targets.keys.single().value)
        assertNotNull(frame.targets.values.single().positionObservation?.providerId)
        assertEquals(1, frame.history.tracks.values.single().size)
    }

    @Test
    fun credentialsAndTransportDetailsDoNotEscapeFailures() = runBlocking {
        val secret = UUID.randomUUID().toString()
        val transport = AircraftHttp { _, _ -> error(secret) }
        val adapters = listOf(
            LiveAdapter(Provider.FlyItaly(), { error(secret) }, transport),
            LiveAdapter(Provider.FlyItaly(), { secret }, transport)
        )
        for (adapter in adapters) {
            val failure = adapter.observeAircraft(query).single() as DataSourceEvent.Failure
            assertNull(failure.error.message)
            assertFalse(failure.toString().contains(secret))
        }
    }
}
