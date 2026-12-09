package com.yenot.atm01.core.domain.datasource

import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftPosition
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

internal class FakeAircraftDataSource : AircraftDataSource {

    override val info = DataSourceInfo(
        id = "fake",
        displayName = "Test aircraft source",
        type = DataSourceType.SIMULATOR,
        requiresInternet = false
    )

    private val collecting = AtomicBoolean(false)

    private val mutableStatus = MutableStateFlow(
        DataSourceStatus(sourceId = info.id)
    )

    override val status = mutableStatus.asStateFlow()

    private val startTime =
        Instant.parse("2026-12-09T12:00:00Z")

    override fun observeAircraft(
        query: AircraftQuery
    ): Flow<DataSourceEvent> = flow {

        check(collecting.compareAndSet(false, true)) {
            "Only one active collector is supported"
        }

        try {
            mutableStatus.value = DataSourceStatus(
                sourceId = info.id,
                state = DataSourceState.CONNECTING,
                lastAttemptAt = startTime
            )

            delay(1000)

            val firstTime = startTime.plusSeconds(1)

            val aircraft = Aircraft(
                identity = AircraftIdentity(
                    id = "fake-001"
                ),
                position = AircraftPosition(
                    latitude = query.latitude,
                    longitude = query.longitude,
                    updatedAt = firstTime
                ),
                sourceId = info.id,
                lastSeenAt = firstTime,
                receivedAt = firstTime
            )

            mutableStatus.value = DataSourceStatus(
                sourceId = info.id,
                state = DataSourceState.ACTIVE,
                lastAttemptAt = startTime,
                lastSuccessAt = firstTime,
                lastResponseTimeMillis = 1000
            )

            emit(
                DataSourceEvent.Snapshot(
                    AircraftSnapshot(
                        sourceId = info.id,
                        query = query,
                        aircraft = listOf(aircraft),
                        receivedAt = firstTime
                    )
                )
            )

            delay(1000)

            val error = DataSourceError(
                type = DataSourceErrorType.TIMEOUT,
                occurredAt = startTime.plusSeconds(2)
            )

            mutableStatus.value = mutableStatus.value.copy(
                state = DataSourceState.DEGRADED,
                lastAttemptAt = firstTime,
                lastError = error,
                consecutiveFailures = 1
            )

            emit(
                DataSourceEvent.Failure(
                    sourceId = info.id,
                    error = error
                )
            )

            delay(1000)

            val recoveryTime = startTime.plusSeconds(3)

            mutableStatus.value = DataSourceStatus(
                sourceId = info.id,
                state = DataSourceState.ACTIVE,
                lastAttemptAt = startTime.plusSeconds(2),
                lastSuccessAt = recoveryTime,
                lastResponseTimeMillis = 1000
            )

            emit(
                DataSourceEvent.Snapshot(
                    AircraftSnapshot(
                        sourceId = info.id,
                        query = query,
                        aircraft = listOf(
                            aircraft.copy(
                                position = aircraft.position?.copy(
                                    updatedAt = recoveryTime
                                ),
                                lastSeenAt = recoveryTime,
                                receivedAt = recoveryTime
                            )
                        ),
                        receivedAt = recoveryTime
                    )
                )
            )

            delay(1000)

            val emptyTime = startTime.plusSeconds(4)

            mutableStatus.value = mutableStatus.value.copy(
                lastAttemptAt = recoveryTime,
                lastSuccessAt = emptyTime
            )

            emit(
                DataSourceEvent.Snapshot(
                    AircraftSnapshot(
                        sourceId = info.id,
                        query = query,
                        aircraft = emptyList(),
                        receivedAt = emptyTime
                    )
                )
            )

            awaitCancellation()

        } finally {
            mutableStatus.value = mutableStatus.value.copy(
                state = DataSourceState.IDLE
            )
            collecting.set(false)
        }
    }
}
