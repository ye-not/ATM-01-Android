package com.yenot.atm01.data.live

import java.io.*
import org.junit.Assert.*
import org.junit.Test

class LiveBudgetTest {
    private val day = 86_400_000L
    private val start = 20_000 * day

    private fun restart(value: LiveBudget): LiveBudget {
        val bytes = ByteArrayOutputStream()
        value.write(DataOutputStream(bytes))
        return LiveBudget.read(DataInputStream(bytes.toByteArray().inputStream()))
    }

    @Test fun restartRollbackIntervalAndRetryDeadline() {
        val original = LiveBudget()
        assertEquals(0L, original.reserve(start, 20_000))
        val next = restart(original)
        assertEquals(19_000L, next.reserve(start + 1000, 10_000))
        assertEquals(59_000L, next.reserve(start + 1000, 60_000))
        next.defer(start + 123_000)
        val restored = restart(next)
        assertEquals(day + 123_000, restored.reserve(start - day, 10_000))
        assertEquals(0L, restored.reserve(start + 123_000, 10_000))
        assertEquals(2, restored.used)
    }

    @Test fun limitIsInclusiveAcrossMonthAndRestarts() {
        val value = LiveBudget()
        repeat(LOCAL_LIMIT) { assertEquals(0L, value.reserve(start + it * 10000L, 10000L)) }
        val restored = restart(value)
        assertEquals(day, restored.reserve(start + 31 * day, 10000))
        assertEquals(LOCAL_LIMIT, restored.used)
        assertEquals(0L, restored.reserve(start + 32 * day, 10000))
        assertEquals(LOCAL_LIMIT - 8640 + 1, restored.used)
    }
}
