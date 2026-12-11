package com.yenot.atm01.ui.settings

import com.yenot.atm01.core.domain.settings.AltitudeUnit
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.settings.ObservationCenter
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsDraftTest {
    @Test
    fun acceptsBlankPairAndSignedDecimalCoordinates() {
        val draft = SettingsDraft(InstrumentSettings())
        assertNull(draft.validatedSettings()?.observationCenter)
        assertEquals(
            ObservationCenter(-33.45, 70.5),
            draft.copy(latitude = "-33.45", longitude = "70,5").validatedSettings()?.observationCenter
        )
    }

    @Test
    fun rejectsIncompleteAndOutOfBoundsCoordinatesAndInvalidRetention() {
        val draft = SettingsDraft(InstrumentSettings())
        assertNotNull(draft.copy(latitude = "33").coordinateError)
        assertNull(draft.copy(latitude = "91", longitude = "10").validatedSettings())
        assertNull(draft.copy(latitude = "10", longitude = "NaN").validatedSettings())
        assertNull(draft.copy(historyDays = "0").validatedSettings())
        assertEquals(Duration.ofDays(12), draft.copy(historyDays = "12").validatedSettings()?.historyRetention)
    }

    @Test
    fun altitudeLimitsStayIndependentWhenUnitsChangeAndResetClearsThem() {
        val draft = SettingsDraft(InstrumentSettings()).copy(minimumAltitude = "-100", maximumAltitude = "1000")
        assertEquals(-30.48, requireNotNull(draft.validatedSettings()?.radar?.filters?.minimumAltitudeMeters), 1e-10)
        val metric = draft.withAltitudeUnit(AltitudeUnit.M)
        assertEquals("-30.48", metric.minimumAltitude)
        assertEquals("304.8", metric.maximumAltitude)
        val oneLimit = requireNotNull(metric.copy(minimumAltitude = "").validatedSettings()).radar.filters
        assertNull(oneLimit.minimumAltitudeMeters)
        assertEquals(304.8, requireNotNull(oneLimit.maximumAltitudeMeters), 1e-10)
        assertNull(metric.copy(minimumAltitude = "400").validatedSettings())
        assertNull(metric.copy(maximumAltitude = "NaN").validatedSettings())
        assertNull(SettingsDraft(InstrumentSettings()).validatedSettings()?.radar?.filters?.maximumAltitudeMeters)
    }
}
