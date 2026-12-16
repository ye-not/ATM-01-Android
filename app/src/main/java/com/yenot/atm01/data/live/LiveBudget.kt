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
    var retry: RetryWindow? = null
        private set

    fun protect(window: RetryWindow, clock: RetryClock) {
        next = maxOf(next, window.utc)
        val current = retry
        if (current == null || current.remaining(clock) < window.remaining(clock)) retry = window
    }

    /** Re-anchor once when elapsed times cannot be compared. Commit before admitting. */
    fun reanchor(clock: RetryClock): Boolean {
        val window = retry ?: return false
        if (window.boot == clock.boot && clock.elapsed() >= window.start) return false
        retry = window.copy(boot = clock.boot, start = clock.elapsed())
        return true
    }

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
        retry = null
        last = now
        next = now + intervalMs
        val day = now / DAY
        counts[day] = (counts[day] ?: 0) + 1
        return 0
    }

    fun defer(until: Long) { next = maxOf(next, until) }

    fun write(out: DataOutputStream) {
        out.writeInt(2)
        out.writeLong(last)
        out.writeLong(next)
        out.writeInt(counts.size)
        counts.forEach { (day, count) -> out.writeLong(day); out.writeInt(count) }
        out.writeBoolean(retry != null)
        retry?.write(out)
    }

    companion object {
        fun read(input: DataInputStream, days: Int = 32, limit: Int = LOCAL_LIMIT) = LiveBudget(days, limit).apply {
            val version = input.readInt()
            check(version in 1..2)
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
            if (version == 2 && input.readBoolean()) retry = RetryWindow.read(input)
            if (version == 1 && last > 0 && next > last) retry = RetryWindow(next, next - last, 0, Long.MIN_VALUE)
            check(used <= limit && input.read() == -1)
        }
    }
}

internal class RetryClock(
    val boot: Long = processId,
    val elapsed: () -> Long = android.os.SystemClock::elapsedRealtime
) {
    companion object {
        // If Android cannot identify the boot, only trust this process.
        private val processId = java.util.UUID.randomUUID().leastSignificantBits
        fun android(context: android.content.Context): RetryClock {
            val boot = runCatching {
                android.provider.Settings.Global.getInt(context.contentResolver, "boot_count").toLong()
            }.getOrNull()
            return RetryClock(boot ?: processId)
        }
    }

    fun window(now: Long, until: Long) = RetryWindow(until, (until - now).coerceAtLeast(0), elapsed(), boot)
}

internal data class RetryWindow(val utc: Long, val duration: Long, val start: Long, val boot: Long) {
    init { require(utc > 0 && duration >= 0 && start >= 0) }

    fun remaining(clock: RetryClock): Long {
        val tick = clock.elapsed()
        if (boot != clock.boot || tick < start) return duration
        return (duration - (tick - start)).coerceAtLeast(0)
    }

    fun write(out: DataOutputStream) {
        out.writeLong(utc)
        out.writeLong(duration)
        out.writeLong(start)
        out.writeLong(boot)
    }

    companion object {
        fun read(input: DataInputStream) = RetryWindow(input.readLong(), input.readLong(), input.readLong(), input.readLong())
    }
}
