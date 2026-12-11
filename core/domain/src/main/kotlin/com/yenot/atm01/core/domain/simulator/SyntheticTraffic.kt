package com.yenot.atm01.core.domain.simulator

import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.AircraftSnapshot
import com.yenot.atm01.core.domain.datasource.DataSourceError
import com.yenot.atm01.core.domain.datasource.DataSourceErrorType
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.geo.normalizeAzimuth
import com.yenot.atm01.core.domain.radar.AircraftSymbol
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftFlight
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.core.model.GeoPoint
import kotlin.random.Random

/** Seeded routes are relative to the query center and sampled directly at simulation time. */
internal class SyntheticTraffic(
    private val config: SimulatorConfig,
    private val query: AircraftQuery,
    private val sourceId: String
) {
    private val dense = config.scenario == SimulatorScenario.DENSE_TRAFFIC
    private val center = GeoPoint(query.latitude, query.longitude)
    private val coverage = minOf(query.radiusMeters, 60_000.0)
    private val random = Random(config.seed)
    private val routes = List(config.scenarioTargetCount ?: if (dense) config.denseTargetCount else 6) { index ->
        val category = when (index % 6) {
            1 -> AircraftSymbol.HELICOPTER
            2 -> AircraftSymbol.GLIDER
            3 -> AircraftSymbol.GROUND_VEHICLE
            else -> AircraftSymbol.AIRPLANE
        }
        val type = when (category) {
            AircraftSymbol.HELICOPTER -> "H145"
            AircraftSymbol.GLIDER -> "ASW2"
            AircraftSymbol.GROUND_VEHICLE -> "GROUND"
            else -> if (index % 2 == 0) "A320" else "B738"
        }
        Route(
            AircraftIdentity("sim-${index + 1}", aircraftType = type, category = category.name),
            AircraftFlight(callsign = "SIM${index + 1}"),
            SphericalGeodesy.direct(center, random.nextDouble(360.0),
                coverage * random.nextDouble(0.06, 0.45)).destination,
            random.nextDouble(360.0),
            minOf(coverage * 0.48, (3_000.0 + random.nextDouble(5_000.0)) *
                if (category == AircraftSymbol.GROUND_VEHICLE) 0.15 else 1.0)
        )
    }

    fun frame(receiptMillis: Long): DataSourceEvent? {
        val received = config.epoch.plusMillis(receiptMillis)
        val signalPhase = receiptMillis / 1_000 % 60
        val signalLoss = config.scenario == SimulatorScenario.SIGNAL_LOSS
        if (signalLoss && signalPhase in 10L..19L) return null
        if (signalLoss && signalPhase in 20L..39L) {
            return DataSourceEvent.Failure(sourceId, DataSourceError(
                DataSourceErrorType.TIMEOUT, "Simulated source timeout", occurredAt = received
            ))
        }

        val fixMillis = if (signalLoss && signalPhase in 5L..9L) receiptMillis - 2_000 else receiptMillis
        val positionTime = config.epoch.plusMillis(fixMillis)
        val phase = fixMillis % 120_000 / 1_000.0
        val squawk = if (config.scenario == SimulatorScenario.EMERGENCY) {
            when (fixMillis / 5_000 % 5) {
                1L -> "7500"
                2L -> "7600"
                3L -> "7700"
                else -> "1200"
            }
        } else "1200"
        val aircraft = routes.mapIndexedNotNull { index, route ->
            if (!dense && index == 5 && phase !in 20.0..<85.0) return@mapIndexedNotNull null
            val groundVehicle = route.identity.category == AircraftSymbol.GROUND_VEHICLE.name
            val circuit = !dense && index == 4
            val distanceFraction: Double
            val speedFraction: Double
            when {
                circuit && phase < 20 -> {
                    distanceFraction = phase / 200
                    speedFraction = 1.0 / 200
                }
                circuit && phase < 60 -> {
                    distanceFraction = 0.1 + (phase - 20) * 0.9 / 40
                    speedFraction = 0.9 / 40
                }
                circuit && phase >= 100 -> {
                    distanceFraction = (120 - phase) / 200
                    speedFraction = -1.0 / 200
                }
                circuit -> {
                    distanceFraction = 1.0 - (phase - 60) * 0.9 / 40
                    speedFraction = -0.9 / 40
                }
                phase < 50 -> {
                    distanceFraction = phase / 50
                    speedFraction = 1.0 / 50
                }
                else -> {
                    distanceFraction = (120 - phase) / 70
                    speedFraction = -1.0 / 70
                }
            }
            val fix = SphericalGeodesy.direct(route.origin, route.bearing, distanceFraction * route.length)
            val track = normalizeAzimuth((fix.finalAzimuthDegrees ?: route.bearing) + if (speedFraction < 0) 180 else 0)
            val onGround = groundVehicle || (circuit && (phase < 20 || phase >= 100))
            val verticalRate = when {
                onGround -> 0.0
                circuit && phase < 60 -> 6.0
                circuit -> -6.0
                index == 0 || phase < 30 || phase >= 90 -> 0.0
                phase < 60 -> 4.0
                else -> -4.0
            }
            val altitude = when {
                onGround -> 0.0
                circuit -> minOf(phase - 20, 100 - phase) * 6
                else -> 750.0 + (index % 20) * 90 + if (index == 0) 0.0
                    else minOf(phase - 30, 90 - phase).coerceAtLeast(0.0) * 4
            }
            Aircraft(
                identity = route.identity,
                flight = route.flight,
                position = AircraftPosition(fix.destination.latitudeDegrees, fix.destination.longitudeDegrees,
                    barometricAltitudeMeters = altitude, updatedAt = positionTime),
                motion = AircraftMotion(
                    groundSpeedMetersPerSecond = route.length * kotlin.math.abs(speedFraction),
                    trackDegrees = track,
                    headingDegrees = track,
                    verticalRateMetersPerSecond = verticalRate,
                    onGround = onGround
                ),
                squawk = if (index == 0) squawk else "1200",
                sourceId = sourceId,
                lastSeenAt = positionTime,
                receivedAt = received
            )
        }
        return DataSourceEvent.Snapshot(AircraftSnapshot(sourceId, query, aircraft, received))
    }

    private data class Route(
        val identity: AircraftIdentity,
        val flight: AircraftFlight,
        val origin: GeoPoint,
        val bearing: Double,
        val length: Double
    )
}
