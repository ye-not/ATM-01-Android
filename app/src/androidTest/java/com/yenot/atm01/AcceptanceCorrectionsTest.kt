package com.yenot.atm01

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.yenot.atm01.core.domain.control.*
import com.yenot.atm01.core.domain.maps.MapProfile
import com.yenot.atm01.core.domain.radar.*
import com.yenot.atm01.core.domain.settings.AltitudeUnit
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.data.Home
import com.yenot.atm01.data.HomeKind
import com.yenot.atm01.ui.main.*
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AcceptanceCorrectionsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun clearButtonsFromSameFrameDoNotRestoreEachOther() {
        val model = MainScreenViewModel()
        val filters = RadarFilters(false, 10.0, 100.0, showAirborne = false)
        val requests = mutableListOf<CommandRequest>()
        ui.setContent {
            Row {
                RadarFilterControl(filters, AltitudeUnit.M) { id, action ->
                    val event = InputEvent(id, InputOrigin.TOUCHSCREEN, action, Instant.EPOCH)
                    requests += (RadarInputMapper.map(event) as InputMappingResult.Mapped).request
                }
            }
        }
        listOf("Show airborne targets", "Clear minimum altitude", "Show ground targets", "Clear maximum altitude").forEach {
            ui.onNodeWithContentDescription(it).performClick()
        }
        runBlocking {
            model.dispatch(CommandRequest(ControlCommand.Radar.SetFilters(filters), InputOrigin.TOUCHSCREEN, Instant.EPOCH))
            requests.forEach { model.dispatch(it) }
        }
        assertEquals(RadarFilters(), model.state.value.radar.filters)
    }

    @Test fun airportLayerFollowsCurrentProfile() {
        val profile = androidx.compose.runtime.mutableStateOf(MapProfile.GEO)
        val settings = androidx.compose.runtime.mutableStateOf(com.yenot.atm01.core.domain.settings.InstrumentSettings())
        ui.setContent {
            RadarDisplay(RadarUiState(rangeMeters = 160 * 1852.0, mapProfile = profile.value), settings = settings.value)
        }
        fun checkChart(visible: Boolean) {
            ui.waitUntil(10000) { ui.onAllNodesWithTag("airChart").fetchSemanticsNodes().isNotEmpty() == visible }
        }
        checkChart(false)
        ui.runOnIdle { settings.value = settings.value.copy(geoAirports = true) }
        checkChart(true)
        ui.runOnIdle { settings.value = settings.value.copy(navAirports = false); profile.value = MapProfile.NAV }
        checkChart(false)
        ui.runOnIdle { settings.value = settings.value.copy(navAirports = true) }
        checkChart(true)
        ui.runOnIdle { profile.value = MapProfile.OFF }
        checkChart(false)
    }

    @Test fun airportAxisRemainsVisibleAtHomeAndCenter() {
        val point = GeoPoint(55.591499,37.261501)
        val state = RadarUiState(rangeMeters = 148160.0, navigation = RadarNavigation(center = point),
            mapProfile = MapProfile.NAV, places = com.yenot.atm01.data.SavedPlaces(home = Home(point, HomeKind.MANUAL)))
        ui.setContent { RadarDisplay(state, Modifier) }
        ui.waitUntil(10000) { ui.onAllNodesWithTag("airChart").fetchSemanticsNodes().isNotEmpty() }
        val pixels = ui.onNodeWithTag("airChart").captureToImage().toPixelMap()
        val x = pixels.width / 2
        val y = pixels.height / 2
        val colors = (-4..4).flatMap { dx -> (-4..4).map { dy -> pixels[x+dx,y+dy].toArgb() } }
        assertTrue("Center pixels: ${colors.distinct().map { it.toUInt().toString(16) }}",
            0xff80afc9.toInt() in colors)
    }
}
