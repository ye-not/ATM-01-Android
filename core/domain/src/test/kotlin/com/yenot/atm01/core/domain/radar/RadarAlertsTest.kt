package com.yenot.atm01.core.domain.radar

import com.yenot.atm01.core.domain.control.METERS_PER_NAUTICAL_MILE
import com.yenot.atm01.core.domain.events.AviationEvent
import com.yenot.atm01.core.domain.events.AviationEventState
import com.yenot.atm01.core.domain.events.EmergencyCategory
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackKeyKind
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.GeoPoint
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RadarAlertsTest {
    private val reference = GeoPoint(70.0, 179.0)

    @Test
    fun recognizesExactlyTheThreeEmergencyCodes() {
        assertEquals(EmergencyCategory.HIJACK, EmergencyCategory.fromSquawk("7500"))
        assertEquals(EmergencyCategory.RADIO_FAILURE, EmergencyCategory.fromSquawk("7600"))
        assertEquals(EmergencyCategory.EMERGENCY, EmergencyCategory.fromSquawk("7700"))
        for (code in listOf(null, "????", "7501", "1200")) assertNull(EmergencyCategory.fromSquawk(code))
    }

    @Test
    fun allEnabledRadiiUseReferenceAndIncludeBoundaryButNeedKnownPosition() {
        for (radius in AlertRadius.entries.filterNot { it == AlertRadius.OFF }) {
            val boundary = radius.nauticalMiles * METERS_PER_NAUTICAL_MILE
            val inside = event(SphericalGeodesy.direct(reference, 90.0, boundary).destination)
            val outside = event(SphericalGeodesy.direct(reference, 90.0, boundary + 10).destination)
            val events = listOf(inside, outside, event(null))
            assertEquals(listOf(inside), radius.matching(reference, events))
            assertEquals(listOf(inside, outside), radius.matching(requireNotNull(outside.lastPosition), events))
            assertTrue(AlertRadius.OFF.matching(reference, events).isEmpty())
        }
    }

    private fun event(position: GeoPoint?) = AviationEvent(
        UUID.randomUUID(), TrackKey("test", TrackKeyKind.SOURCE_LOCAL, "A"), AircraftIdentity("A"), null,
        EmergencyCategory.EMERGENCY, Instant.EPOCH, Instant.EPOCH, position, AviationEventState.ACTIVE
    )
}
