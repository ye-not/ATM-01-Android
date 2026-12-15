package com.yenot.atm01.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.designsystem.theme.AtmDimensions
import com.yenot.atm01.core.designsystem.theme.AtmTheme
import com.yenot.atm01.core.domain.control.InputAction
import com.yenot.atm01.core.domain.datasource.DataSourceState
import com.yenot.atm01.core.domain.datasource.DataSourceStatus
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.tracking.AirspaceSnapshot
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackKeyKind
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackedAircraft
import com.yenot.atm01.core.domain.tracking.TrackingPredictionTime
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftFlight
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import java.time.Instant
import com.yenot.atm01.core.domain.maps.MapTiles

@Composable
fun MainScreen(
    state: MainScreenState,
    modifier: Modifier = Modifier,
    versionName: String? = null,
    onRadarInput: ((String, InputAction) -> Unit)? = null,
    settings: InstrumentSettings = InstrumentSettings(),
    onSettings: (() -> Unit)? = null,
    onDiagnostics: (() -> Unit)? = null,
    testData: Boolean = false,
    motionTime: (() -> TrackingPredictionTime)? = null,
    mapTiles: MapTiles? = null,
    onViewport: (androidx.compose.ui.unit.IntSize) -> Unit = {}
) {
    val indicators = state.system.toIndicators()
    BoxWithConstraints(modifier.background(AtmColors.Background)) {
        val isLandscape = maxWidth > maxHeight
        Column(Modifier.fillMaxSize()) {
            InstrumentHeader(
                source = indicators.header,
                credit = state.system.sourceName == "LIVE" && !testData,
                modifier = Modifier.padding(
                    start = AtmDimensions.SpaceMd,
                    end = AtmDimensions.SpaceMd,
                    top = AtmDimensions.SpaceMd
                ),
                onSettings = onSettings,
                onDiagnostics = onDiagnostics
            )
            RadarAndAircraftPanel(state, isLandscape, Modifier.weight(1f).fillMaxWidth(), onRadarInput, settings,
                testData, motionTime, mapTiles, onViewport)
            SystemStatusBar(
                indicators = indicators,
                versionName = versionName,
                modifier = Modifier.padding(
                    start = AtmDimensions.SpaceMd,
                    end = AtmDimensions.SpaceMd,
                    bottom = AtmDimensions.SpaceMd
                )
            )
        }
    }
}

@Composable
private fun RadarAndAircraftPanel(
    state: MainScreenState,
    isLandscape: Boolean,
    modifier: Modifier,
    onRadarInput: ((String, InputAction) -> Unit)?,
    settings: InstrumentSettings,
    testData: Boolean,
    motionTime: (() -> TrackingPredictionTime)?,
    mapTiles: MapTiles?,
    onViewport: (androidx.compose.ui.unit.IntSize) -> Unit
) {
    val trackedCount = state.radar.airspace.trackedCount
    val positionTime = remember(motionTime) { { motionTime?.invoke()?.now ?: Instant.now() } }
    if (isLandscape) {
        Row(modifier) {
            RadarDisplay(state.radar, Modifier.weight(0.7f).fillMaxHeight(), onRadarInput, testData, settings, motionTime,
                mapTiles, onViewport)
            if (state.radar.openSite?.let { it != 0L } == true) {
                SitePanel(state.radar, Modifier.weight(if (isLandscape) 0.3f else 1f)
                    .fillMaxSize().padding(AtmDimensions.SpaceMd)) {
                    onRadarInput?.invoke(com.yenot.atm01.core.domain.control.RadarInputMapper.PLACES, InputAction.Place(it))
                }
            } else AircraftInfoPanel(
                trackedCount,
                state.radar.selectedAircraft,
                Modifier.weight(0.3f).fillMaxHeight().padding(
                    top = AtmDimensions.SpaceMd,
                    end = AtmDimensions.SpaceMd,
                    bottom = AtmDimensions.SpaceMd
                ),
                currentTime = positionTime,
                settings = settings,
                emergency = state.radar.airspace.emergencies[state.radar.selectedTrackKey]?.category,
                targetLost = state.radar.selectedLost, following = state.radar.followEnabled,
                onCloseAircraft = { onRadarInput?.invoke(com.yenot.atm01.core.domain.control.RadarInputMapper.CLEAR_SELECTION, InputAction.Tap) },
                onFollow = { onRadarInput?.invoke(com.yenot.atm01.core.domain.control.RadarInputMapper.FOLLOW, InputAction.Tap) }
            )
        }
    } else {
        Column(modifier) {
            RadarDisplay(state.radar, Modifier.weight(1f).fillMaxWidth(), onRadarInput, testData, settings, motionTime,
                mapTiles, onViewport)
            if (state.radar.openSite?.let { it != 0L } == true) {
                SitePanel(state.radar, Modifier.weight(if (isLandscape) 0.3f else 1f)
                    .fillMaxSize().padding(AtmDimensions.SpaceMd)) {
                    onRadarInput?.invoke(com.yenot.atm01.core.domain.control.RadarInputMapper.PLACES, InputAction.Place(it))
                }
            } else AircraftInfoPanel(
                trackedCount,
                state.radar.selectedAircraft,
                Modifier.weight(1f).fillMaxWidth().padding(
                    start = AtmDimensions.SpaceMd,
                    end = AtmDimensions.SpaceMd,
                    bottom = AtmDimensions.SpaceMd
                ),
                currentTime = positionTime,
                settings = settings,
                emergency = state.radar.airspace.emergencies[state.radar.selectedTrackKey]?.category,
                targetLost = state.radar.selectedLost, following = state.radar.followEnabled,
                onCloseAircraft = { onRadarInput?.invoke(com.yenot.atm01.core.domain.control.RadarInputMapper.CLEAR_SELECTION, InputAction.Tap) },
                onFollow = { onRadarInput?.invoke(com.yenot.atm01.core.domain.control.RadarInputMapper.FOLLOW, InputAction.Tap) }
            )
        }
    }
}

@Preview(name = "Aircraft panel standby", widthDp = 960, heightDp = 540)
@Composable
private fun EmptyMainScreenPreview() {
    AtmTheme { MainScreen(MainScreenState(), Modifier.fillMaxSize()) }
}

@Preview(name = "Selected aircraft", widthDp = 960, heightDp = 540)
@Composable
private fun SelectedAircraftMainScreenPreview() {
    val aircraft = remember {
        val now = Instant.now()
        Aircraft(
            identity = AircraftIdentity(
                id = "preview",
                icao24 = "a1b2c3",
                registration = "N123AB",
                aircraftType = "B738"
            ),
            position = AircraftPosition(
                latitude = 0.0,
                longitude = 0.0,
                barometricAltitudeMeters = 5_638.8,
                updatedAt = now.minusSeconds(12)
            ),
            motion = AircraftMotion(
                groundSpeedMetersPerSecond = 128.6,
                trackDegrees = 274.0,
                verticalRateMetersPerSecond = -2.54
            ),
            flight = AircraftFlight(callsign = "DEMO123", departureAirport = "KSEA", arrivalAirport = "KSFO"),
            squawk = "0421",
            sourceId = "preview",
            receivedAt = now
        )
    }
    AtmTheme {
        val key = TrackKey(aircraft.sourceId, TrackKeyKind.ICAO24, "a1b2c3")
        val track = TrackedAircraft(aircraft, aircraft, aircraft.position?.updatedAt, aircraft.receivedAt, TrackState.CURRENT)
        MainScreen(
            MainScreenState(
                radar = RadarUiState(
                    airspace = AirspaceSnapshot(reportedCount = 1, targets = mapOf(key to track)),
                    selectedTrackKey = key
                ),
                system = SystemUiState(sourceStatus = DataSourceStatus(aircraft.sourceId, DataSourceState.ACTIVE))
            ),
            Modifier.fillMaxSize()
        )
    }
}
