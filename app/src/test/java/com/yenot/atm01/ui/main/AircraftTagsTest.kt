package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.control.ControlCommand.DataTagMode
import com.yenot.atm01.core.domain.radar.AircraftSymbol
import com.yenot.atm01.core.domain.radar.RadarTargetMark
import com.yenot.atm01.core.domain.radar.ScreenPoint
import com.yenot.atm01.core.domain.settings.AltitudeUnit
import com.yenot.atm01.core.domain.settings.SpeedUnit
import com.yenot.atm01.core.domain.settings.VerticalSpeedUnit
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.domain.tracking.TrackKeyKind
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftFlight
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import java.time.Instant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AircraftTagsTest {
    private val aviation = TagUnits(AltitudeUnit.FT, SpeedUnit.KT, VerticalSpeedUnit.FPM)
    private val metric = TagUnits(AltitudeUnit.M, SpeedUnit.KMH, VerticalSpeedUnit.MPS)
    private val aircraft = Aircraft(AircraftIdentity("x", "abcdef", "N01"),
        AircraftPosition(0.0, 0.0, 304.8, 400.0), AircraftMotion(100.0, verticalRateMetersPerSecond = 2.0),
        AircraftFlight(" ATM01 "), sourceId = "test", receivedAt = Instant.EPOCH)
    private val metrics = TagLayoutMetrics(10.0, 4.0, 4.0)

    @Test fun groundAndUnknownAltitudeAreDistinct() {
        val landed = aircraft.copy(position = null, motion = AircraftMotion(onGround = true))
        assertEquals("GND", formatTag(landed, metric, false)[1])
        assertEquals("ALT ---", formatTag(landed.copy(motion = AircraftMotion()), metric, false)[1])
    }

    @Test fun autoUsesPressureOnlyAndExplicitUnitsOverrideIt() {
        val high = aircraft.copy(position = AircraftPosition(0.0, 0.0, 37000 * 0.3048))
        val auto = aviation.copy(altitude = AltitudeUnit.AUTO)
        assertEquals("FL370", formatTag(high, auto, false)[1])
        assertEquals("37000 FT", formatTag(high, aviation, false)[1])
        assertEquals("11278 M", formatTag(high, metric, false)[1])
        assertEquals("1000 FT", formatTag(aircraft, auto, false)[1])
        val geo = high.copy(position = AircraftPosition(0.0, 0.0, geometricAltitudeMeters = 37000 * 0.3048))
        assertEquals("GEO 37000 FT", formatTag(geo, auto, false)[1])
        assertEquals("FL370 / 37000 FT", formatAircraftInfo(1, high, Instant.EPOCH, java.util.Locale.US).barometricAltitude)
    }

    @Test fun autoRoundsOnlyTheCompactLevel() {
        val auto = aviation.copy(altitude = AltitudeUnit.AUTO)
        for ((feet, tag) in listOf(3500 to "3500 FT", 4975 to "4975 FT", 5000 to "FL050",
            7150 to "FL072", 28700 to "FL287", 37000 to "FL370")) {
            val ac = aircraft.copy(position = AircraftPosition(0.0, 0.0, feet * 0.3048))
            assertEquals(tag, formatTag(ac, auto, false)[1])
            if (feet >= 5000) {
                val level = if (feet == 7150) "FL071.5" else tag
                assertEquals("$level / $feet FT", formatAircraftInfo(1, ac, Instant.EPOCH, java.util.Locale.US).barometricAltitude)
            }
        }
    }

    @Test fun alertDisplayPreservesPhysicalRadius() {
        val maximum = com.yenot.atm01.core.domain.radar.AlertRadius.NM_320
        repeat(20) {
            assertEquals("593 KM", maximum.radarLabel(com.yenot.atm01.core.domain.settings.DistanceUnit.KM))
            assertEquals("320 NM", maximum.radarLabel(com.yenot.atm01.core.domain.settings.DistanceUnit.NM))
        }
        assertEquals(320, maximum.nauticalMiles)
        val radius = com.yenot.atm01.core.domain.radar.AlertRadius.NM_25
        assertEquals("46.3 KM", radius.display(com.yenot.atm01.core.domain.settings.DistanceUnit.KM))
        assertEquals("25 NM", radius.display(com.yenot.atm01.core.domain.settings.DistanceUnit.NM))
    }

    @Test fun attributionRemainsClearEvenForForcedSelectedLabel() = runBlocking {
        val mark = input("edge",105.0,137.0)
        val label = placeAircraftTags(listOf(mark),210.0,140.0,metrics,DataTagMode.FULL,
            priorityKey = mark.key, attributionHeight = 32.0).single()
        assertTrue(label.top + label.text.height <= 108.0)
    }

    @Test
    fun formatsObservationAndDistinguishesTheAltitudeSource() {
        assertEquals(listOf("ATM01", "1000 FT"), formatTag(aircraft, aviation, false))
        assertEquals(listOf("ATM01", "1000 FT", "GS 194 KT", "VS ↑ 394 FPM"),
            formatTag(aircraft, aviation, true))
        val descending = aircraft.copy(position = AircraftPosition(0.0, 0.0, geometricAltitudeMeters = -10.0),
            motion = AircraftMotion(100.0, verticalRateMetersPerSecond = -2.0))
        assertEquals(listOf("ATM01", "GEO -10 M", "GS 360 KM/H", "VS ↓ -2 M/S"), formatTag(descending, metric, true))
        val zero = aircraft.copy(position = AircraftPosition(0.0, 0.0, 0.0), motion = AircraftMotion(0.0,
            verticalRateMetersPerSecond = 0.0))
        assertEquals(listOf("ATM01", "0 M", "GS 0 KM/H", "VS 0 M/S"), formatTag(zero, metric, true))
    }

    @Test
    fun identifiesFallbacksAndKeepsMissingValuesUnknown() {
        val missing = aircraft.copy(flight = AircraftFlight(" "), position = null, motion = AircraftMotion())
        assertEquals(listOf("REG N01", "ALT ---", "GS ---", "VS ---"), formatTag(missing, metric, true))
        assertEquals("ICAO ABCDEF", formatTag(missing.copy(identity = AircraftIdentity("x", "abcdef")), metric, false).first())
        assertEquals("---", formatTag(missing.copy(identity = AircraftIdentity("x")), metric, false).first())
    }

    @Test
    fun fitsTargetsAtEveryBorderAndTriesFullBeforeBasic() = runBlocking {
        val edges = listOf(0.0 to 70.0, 210.0 to 70.0, 100.0 to 0.0, 100.0 to 140.0)
        for ((x, y) in edges) {
            val result = layout(listOf(input("a", x, y)), DataTagMode.FULL)
            val label = result.single()
            assertTrue(label.full)
            assertTrue(label.left >= 0 && label.top >= 0)
            assertTrue(label.left + label.text.width <= 210 && label.top + label.text.height <= 140)
        }
        val single = input("a", 105.0, 70.0)
        val downgrade = layout(listOf(single.copy(full = single.full!!.copy(width = 300.0))), DataTagMode.FULL)
        assertFalse(downgrade.single().full)
        val hidden = layout(listOf(single.copy(basic = single.basic.copy(width = 300.0))), DataTagMode.BASIC)
        assertTrue(hidden.isEmpty())
        assertEquals(ScreenPoint(105.0, 70.0), single.mark.point)
        assertTrue(layout(listOf(single), DataTagMode.OFF).isEmpty())
    }

    @Test
    fun ordersPriorityResolvesConflictsAndKeepsAdmissibleSlots() = runBlocking {
        val lost = input("lost", 91.0, 65.0, state = TrackState.LOST)
        val current = input("current", 96.0, 65.0)
        val emergency = input("emergency", 100.0, 65.0, emergency = true)
        val inputs = listOf(lost, current, emergency)
        val first = layout(inputs, DataTagMode.BASIC)
        assertEquals(emergency.key, first.first().input.key)
        assertEquals(first, layout(inputs.reversed(), DataTagMode.BASIC))
        val chosen = placeAircraftTags(inputs, 210.0, 140.0, metrics, DataTagMode.BASIC, priorityKey = lost.key)
        assertEquals(lost.key, chosen.first().input.key)
        assertTrue(chosen.first().full)
        for (a in first) for (b in first.filterNot { it === a }) {
            assertTrue(a.left + a.text.width <= b.left || b.left + b.text.width <= a.left ||
                a.top + a.text.height <= b.top || b.top + b.text.height <= a.top)
        }
        val slots = first.associate { it.input.key to it.slot }
        val moved = emergency.copy(mark = emergency.mark.copy(point = ScreenPoint(101.0, 66.0)))
        val second = layout(listOf(moved), DataTagMode.BASIC, slots)
        assertEquals(emergency.key, second.single().input.key)
        assertEquals(slots.getValue(emergency.key), second.single().slot)
    }

    @Test
    fun cancellationDoesNotPublishAPlacement() = runBlocking {
        var published: List<TagPlacement>? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            coroutineContext.cancel()
            published = layout(listOf(input("a", 100.0, 70.0)), DataTagMode.FULL)
        }
        job.join()
        assertNull(published)
    }

    private suspend fun layout(inputs: List<TagInput>, mode: DataTagMode, previous: Map<TrackKey, Int> = emptyMap()) =
        placeAircraftTags(inputs, 210.0, 140.0, metrics, mode, previous)

    private fun input(id: String, x: Double, y: Double, emergency: Boolean = false,
        state: TrackState = TrackState.CURRENT): TagInput {
        val key = TrackKey("test", TrackKeyKind.SOURCE_LOCAL, id)
        return TagInput(key, RadarTargetMark(ScreenPoint(x, y), AircraftSymbol.AIRPLANE, 0.0, state, emergency, key),
            TagText(listOf(id), 40.0, 18.0), TagText(listOf(id), 55.0, 34.0))
    }
}
