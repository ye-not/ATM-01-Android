package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.CommandRequest
import com.yenot.atm01.core.domain.control.CommandResult
import com.yenot.atm01.core.domain.control.ControlCommand.Radar
import com.yenot.atm01.core.domain.control.InputOrigin
import com.yenot.atm01.core.domain.radar.RadarFilters
import com.yenot.atm01.core.domain.settings.AltitudeUnit
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RadarFilterControlTest {
    @Test
    fun commandRejectsInvalidRangeAndResetRestoresDefaults() = runBlocking {
        val viewModel = MainScreenViewModel()
        suspend fun apply(filters: RadarFilters) =
            viewModel.dispatch(CommandRequest(Radar.SetFilters(filters), InputOrigin.TOUCHSCREEN, Instant.EPOCH))
        assertFalse(viewModel.state.value.radar.filters.isActive)
        val active = RadarFilters(showGround = false, maximumAltitudeMeters = 300.0)
        assertEquals(CommandResult.Executed, apply(active))
        assertTrue(apply(active.copy(minimumAltitudeMeters = 301.0)) is CommandResult.Rejected)
        assertEquals(active, viewModel.state.value.radar.filters)
        assertEquals(CommandResult.Executed, apply(RadarFilters()))
        assertEquals(RadarFilters(), viewModel.state.value.radar.filters)
    }

    @Test
    fun signedDecimalInputAndStatusUseSelectedUnits() {
        assertEquals(-30.48, requireNotNull(parseAltitude("-100", AltitudeUnit.FT)), 1e-10)
        assertEquals(12.5, requireNotNull(parseAltitude("12,5", AltitudeUnit.M)), 0.0)
        assertNull(parseAltitude("", AltitudeUnit.M))
        assertNull(parseAltitude("Infinity", AltitudeUnit.FT))
        val active = RadarFilters(false, -30.48, 304.8)
        assertEquals("FILTER ACTIVE · GROUND HIDDEN · MIN -100 FT · MAX 1000 FT", filterStatus(active, AltitudeUnit.FT))
        assertEquals("FILTER ACTIVE · GROUND HIDDEN · MIN -30.48 M · MAX 304.8 M", filterStatus(active, AltitudeUnit.M))
    }
}
