package com.yenot.atm01.data

import com.yenot.atm01.core.model.GeoPoint
import org.junit.Assert.*
import org.junit.Test

class FixTimeTest {
    private val time = FixTime(1_000_000, 900_000_000_000, 3)
    private val point = GeoPoint(55.0, 37.0)
    private val fix = Home(point, HomeKind.CURRENT, 999_000, 899_000_000_000, 3)

    @Test fun currentExpiresAtFiveMinutes() {
        assertEquals(fix, time.choose(null, fix))
        assertEquals(299000L, time.remaining(fix))
        val later = time.copy(utc=1_299_000, nanos=1_199_000_000_000)
        assertEquals(0L, later.remaining(fix))
        assertEquals(HomeKind.LAST, later.choose(null, fix)?.kind)
    }

    @Test fun rejectsOlderLastAndUnusableDates() {
        for (stamp in listOf(980000L, null, 0L, 1000001L)) {
            val last = Home(GeoPoint(1.0,2.0), HomeKind.LAST, stamp)
            assertSame(fix, time.choose(fix, last))
            if (stamp != 980000L) assertEquals(HomeKind.LAST, time.choose(null, last.copy(kind=HomeKind.CURRENT))?.kind)
        }
        assertSame(fix, time.choose(fix, null))
    }

    @Test fun monotonicOrderingOnlyWithinOneBoot() {
        val delayed = fix.copy(measuredAt=999999, elapsedNanos=898_000_000_000)
        assertSame(fix, time.choose(fix, delayed))
        assertEquals(delayed, time.choose(fix.copy(boot=2), delayed))
        assertSame(fix, time.choose(fix, delayed.copy(boot=2, measuredAt=990000)))
    }
}
