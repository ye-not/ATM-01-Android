package com.yenot.atm01.core.domain.units

import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.events.*
import com.yenot.atm01.core.domain.settings.*
import com.yenot.atm01.core.model.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class AltitudeTest {
    private val now = Instant.EPOCH
    private val point = GeoPoint(0.0,0.0)
    private val qnh = Qnh("TEST","fixture",1010.0,now,now.plusSeconds(5))
    private val synthetic = TransitionProfile("TEST","1",now,now.plusSeconds(20),
        { it == point },TransitionKind.FIXED,3000.0,50.0,"TEST") { _,_ -> 2500.0 }

    @Test fun autoWithoutLocalProfileUsesDisplayThreshold() {
        assertEquals("BARO 17999 FT", height(17999 * 0.3048, null, AltitudeUnit.AUTO)?.display())
        assertEquals("FL180", height(18000 * 0.3048, null, AltitudeUnit.AUTO)?.display())
        assertEquals("GEO 37000 FT", height(null, 37000 * 0.3048, AltitudeUnit.AUTO)?.display())
    }

    @Test fun autoRequiresQualifiedSyntheticEvidence() {
        val unit = AltitudeUnit.AUTO
        assertEquals("BARO 10000 FT",height(3048.0,null,unit)?.display())
        assertNull(height(null,null,unit))
        assertEquals("GEO 1000 FT",height(null,304.8,AltitudeUnit.FL)?.display())
        assertEquals("FL100",height(3048.0,null,AltitudeUnit.FL)?.display())
        assertEquals("FL100",height(3048.0,null,unit,point,now,synthetic)?.display())
        assertEquals("≈QNH 2500 FT",height(800.0,null,unit,point,now,synthetic,qnh)?.display())
        assertEquals("BARO",height(3048.0,null,unit,point,now,synthetic,qnh)?.basis)
        assertEquals("BARO",height(3048.0,null,unit,point,now.plusSeconds(20),synthetic)?.basis)
        assertEquals("BARO",height(3048.0,null,unit,GeoPoint(1.0,0.0),now,synthetic)?.basis)
        assertEquals("BARO",height(3048.0,null,unit,point,now,synthetic.copy(kind=TransitionKind.CALCULATED))?.basis)
        assertEquals("BARO",height(3048.0,null,unit,point,now,synthetic.copy(kind=TransitionKind.ASSIGNED,tlFlightLevel=null))?.basis)
        val cache = QnhCache()
        cache.put(qnh,now)
        assertEquals(qnh,cache.get("TEST",now))
        assertNull(cache.get("TEST",now.plusSeconds(5)))
    }

    @Test fun auxKeepsUnknownValuesAndConvertsUnits() {
        val e = Entry("id",Topic.EMERGENCY,DataSourceType.SIMULATOR,"s","test","k",now,now,"ACTIVE","7700")
        assertNull(e.aux(point,InstrumentSettings()).second.distance)
        assertNull(e.aux(point,InstrumentSettings()).second.altitude)
        val a = Aircraft(AircraftIdentity("x"),AircraftPosition(0.0,1.0,304.8,updatedAt=now),
            sourceId="test",receivedAt=now)
        val row = e.copy(aircraft=a)
        val nautical = row.aux(point,InstrumentSettings()).second
        val metric = row.aux(point,InstrumentSettings(altitudeUnit=AltitudeUnit.M,distanceUnit=DistanceUnit.KM)).second
        assertTrue(metric.current)
        assertEquals("BARO 305 M",metric.altitude?.display())
        assertEquals(nautical.distance!! * 1.852, metric.distance!!,0.001)
    }
}
