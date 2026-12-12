package com.yenot.atm01.data.live

import com.yenot.atm01.core.domain.datasource.*
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL
import java.time.Instant
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex

internal enum class FlyItalyPlan(val maxKm: Int?) {
    FREE(500), STARTER(1000), PRO(null), PRODUCTION(null)
}

internal sealed class Provider(val id: String, val name: String, val milliseconds: Boolean) {
    abstract fun endpoint(query: AircraftQuery): URL?

    object AdsbFi : Provider("adsb.fi", "ADS-B.fi", true) {
        override fun endpoint(query: AircraftQuery) = with(query) {
            val nm = ceil(radiusMeters / 1852.0).coerceAtLeast(1.0)
            if (nm > 250) null else URL("https://opendata.adsb.fi/api/v3/lat/$latitude/lon/$longitude/dist/${nm.toInt()}")
        }
    }

    object AdsbLol : Provider("adsb.lol", "ADS-B.lol", true) {
        override fun endpoint(query: AircraftQuery) = with(query) {
            val nm = ceil(radiusMeters / 1852.0).coerceAtLeast(1.0)
            if (nm > 250) null else URL("https://api.adsb.lol/v2/point/$latitude/$longitude/${nm.toInt()}")
        }
    }

    class FlyItaly(val plan: FlyItalyPlan = FlyItalyPlan.FREE) : Provider("flyitalyadsb", "FlyItalyADSB", false) {
        override fun endpoint(query: AircraftQuery) = with(query) {
            val km = ceil(radiusMeters / 1000.0).coerceAtLeast(1.0)
            if (plan.maxKm != null && km > plan.maxKm) null
            else URL("https://api.flyitalyadsb.com/v2/lat/$latitude/lon/$longitude/dist/${km.toLong()}")
        }
    }
}

/** One request per external trigger. No scheduler or retries are owned by the adapter. */
internal class LiveAdapter(
    private val provider: Provider,
    private val key: () -> String? = { null },
    private val http: AircraftHttp = AircraftHttps(),
    private val triggers: Flow<Unit> = flowOf(Unit),
    private val now: () -> Instant = Instant::now
) : AircraftDataSource {
    override val info = DataSourceInfo(provider.id, provider.name, DataSourceType.LIVE, true)
    private val health = MutableStateFlow(DataSourceStatus(info.id))
    override val status = health.asStateFlow()
    private val subscription = Mutex()

    override fun observeAircraft(query: AircraftQuery): Flow<DataSourceEvent> = flow {
        check(subscription.tryLock())
        try {
            triggers.collect {
                val previous = health.value
                health.value = previous.copy(state = DataSourceState.CONNECTING, lastAttemptAt = now())
                val event = request(query)
                health.value = when (event) {
                    is DataSourceEvent.Snapshot -> DataSourceStatus(info.id, DataSourceState.ACTIVE,
                        health.value.lastAttemptAt, event.data.receivedAt)
                    is DataSourceEvent.Failure -> health.value.copy(state = DataSourceState.DEGRADED,
                        lastError = event.error, consecutiveFailures = previous.consecutiveFailures.coerceAtMost(Int.MAX_VALUE - 1) + 1)
                }
                emit(event)
            }
        } finally {
            health.value = DataSourceStatus(info.id)
            subscription.unlock()
        }
    }.flowOn(Dispatchers.IO).buffer(0)

    private suspend fun request(query: AircraftQuery): DataSourceEvent {
        fun failure(type: DataSourceErrorType, status: Int? = null) =
            DataSourceEvent.Failure(info.id, DataSourceError(type, httpStatusCode = status, occurredAt = now()))
        val url = provider.endpoint(query) ?: return failure(DataSourceErrorType.UNSUPPORTED_QUERY)
        val secret = if (provider === Provider.AdsbFi) null else key()?.takeIf { it.isNotBlank() }
        if ((provider is Provider.FlyItaly && secret == null) || secret?.any { it.code !in 33..126 } == true)
            return failure(DataSourceErrorType.AUTHENTICATION)
        return try {
            val reply = http.get(url, secret)
            val received = now()
            if (reply.status == 200) {
                val aircraft = decodeAircraft(reply.body, provider, received)
                DataSourceEvent.Snapshot(AircraftSnapshot(info.id, query, aircraft, received))
            } else failure(when (reply.status) {
                401, 403 -> DataSourceErrorType.AUTHENTICATION
                408, 504 -> DataSourceErrorType.TIMEOUT
                429 -> DataSourceErrorType.RATE_LIMIT
                in 500..599 -> DataSourceErrorType.SERVER
                400, 422 -> DataSourceErrorType.UNSUPPORTED_QUERY
                else -> DataSourceErrorType.INVALID_RESPONSE
            }, reply.status.takeIf { it in 100..599 })
        } catch (_: SocketTimeoutException) {
            failure(DataSourceErrorType.TIMEOUT)
        } catch (_: InvalidPayload) {
            failure(DataSourceErrorType.INVALID_RESPONSE)
        } catch (_: IOException) {
            failure(DataSourceErrorType.NETWORK)
        }
    }
}
