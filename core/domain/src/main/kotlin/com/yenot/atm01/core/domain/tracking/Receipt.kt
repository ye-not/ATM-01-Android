package com.yenot.atm01.core.domain.tracking

import java.time.Duration
import java.time.Instant

data class Receipt(val at: Instant, val received: Int, val accepted: Int, val stale: Int,
    val future: Int, val duplicates: Int, val missing: Int, val other: Int,
    val generated: Instant?, val server: Instant?, val clockError: Boolean = false) {
    init { require(received == accepted + stale + future + duplicates + missing + other) }
    private val skew get() = server?.let { Duration.between(at,it).seconds }
    fun checked(previous: Receipt?): Receipt {
        val offset = skew ?: return this
        val prior = previous?.skew ?: return this
        // Require two advancing HTTP dates and a consistent offset. Payload age alone is insufficient.
        return copy(clockError = at > previous.at && server!! > previous.server!! &&
            kotlin.math.abs(offset) >= 300 && kotlin.math.abs(offset-prior) <= 30)
    }
}
