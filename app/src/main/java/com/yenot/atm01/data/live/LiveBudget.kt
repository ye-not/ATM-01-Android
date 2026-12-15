package com.yenot.atm01.data.live

import java.io.DataInputStream
import java.io.DataOutputStream

internal const val LOCAL_LIMIT = 270_000
private const val DAY = 86_400_000L

/** Current UTC day plus the previous 31 days cover any calendar month across time zones. */
internal class LiveBudget(private val days: Int = 32, private val limit: Int = LOCAL_LIMIT) {
    private val counts = sortedMapOf<Long, Int>()
    var next = 0L
        private set
    var last = 0L
        private set
    val used get() = counts.values.sum()

    fun refresh(now: Long) {
        counts.keys.removeAll { it < now / DAY - days + 1 }
    }

    /** A zero wait means the attempt was reserved. Never move a deadline backwards. */
    fun reserve(now: Long, intervalMs: Long): Long {
        refresh(now)
        if (used >= limit) return ((counts.firstKey() + days) * DAY - now).coerceAtLeast(1)
        val due = maxOf(next, last + intervalMs)
        if (due > now) return due - now
        last = now
        next = now + intervalMs
        val day = now / DAY
        counts[day] = (counts[day] ?: 0) + 1
        return 0
    }

    fun defer(until: Long) { next = maxOf(next, until) }

    fun write(out: DataOutputStream) {
        out.writeInt(1)
        out.writeLong(last)
        out.writeLong(next)
        out.writeInt(counts.size)
        counts.forEach { (day, count) -> out.writeLong(day); out.writeInt(count) }
    }

    companion object {
        fun read(input: DataInputStream, days: Int = 32, limit: Int = LOCAL_LIMIT) = LiveBudget(days, limit).apply {
            check(input.readInt() == 1)
            last = input.readLong()
            next = input.readLong()
            check(last >= 0 && next >= last)
            val size = input.readInt()
            check(size in 0..days)
            repeat(size) {
                val day = input.readLong()
                val count = input.readInt()
                check(day >= 0 && count in 1..limit && counts.put(day, count) == null)
            }
            check(used <= limit && input.read() == -1)
        }
    }
}
