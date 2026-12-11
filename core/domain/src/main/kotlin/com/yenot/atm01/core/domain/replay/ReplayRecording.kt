package com.yenot.atm01.core.domain.replay

import com.yenot.atm01.core.domain.datasource.AircraftQuery
import com.yenot.atm01.core.domain.datasource.AircraftSnapshot
import com.yenot.atm01.core.domain.datasource.DataSourceError
import com.yenot.atm01.core.domain.datasource.DataSourceErrorType
import com.yenot.atm01.core.domain.datasource.DataSourceEvent
import com.yenot.atm01.core.domain.tracking.VirtualTimeline.Companion.NANOS_PER_MILLI
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.core.model.AircraftFlight
import com.yenot.atm01.core.model.AircraftIdentity
import com.yenot.atm01.core.model.AircraftMotion
import com.yenot.atm01.core.model.AircraftPosition
import java.io.Reader
import java.time.DateTimeException
import java.time.Instant
import java.util.Collections

internal const val REPLAY_SOURCE_ID = "atm-replay"

class InvalidReplayRecordingException(
    message: String,
    cause: Throwable? = null
) : IllegalArgumentException(message, cause)

/** A fully validated, provider-independent recording. The caller owns the input reader. */
class ReplayRecording private constructor(
    val epoch: Instant,
    val durationMillis: Long,
    val query: AircraftQuery,
    internal val frames: List<ReplayFrame>
) {
    companion object {
        fun read(reader: Reader): ReplayRecording {
            val lines = reader.buffered().lineSequence().iterator()
            requireRecording(lines.hasNext(), 1, "Missing header")
            val header = parseLine(1) { parseHeader(lines.next().split('\t')) }

            val frames = mutableListOf<ReplayFrame>()
            var lastOffset = -1L
            var pending: PendingSnapshot? = null
            var lineNumber = 1

            fun flushSnapshot() {
                val snapshot = pending ?: return
                frames.add(ReplayFrame(snapshot.offset, DataSourceEvent.Snapshot(AircraftSnapshot(
                    REPLAY_SOURCE_ID, header.query, Collections.unmodifiableList(snapshot.aircraft), snapshot.receipt
                ))))
                pending = null
            }

            while (lines.hasNext()) {
                lineNumber++
                val fields = lines.next().split('\t')
                if (fields.size == 1 && fields[0].isBlank()) continue
                parseLine(lineNumber) {
                    when (fields[0]) {
                        "S", "F" -> {
                            flushSnapshot()
                            val offset = requireNotNull(fields.getOrNull(1)?.toLongOrNull()) { "Invalid event offset" }
                            require(offset in 0..header.durationMillis && offset >= lastOffset) { "Event offset out of order or range" }
                            lastOffset = offset
                            val receipt = header.epoch.plusMillis(offset)
                            if (fields[0] == "S") {
                                require(fields.size == 2) { "Expected snapshot offset only" }
                                pending = PendingSnapshot(offset, receipt)
                            } else {
                                require(fields.size in 3..6) { "Invalid failure fields" }
                                frames.add(ReplayFrame(offset, DataSourceEvent.Failure(REPLAY_SOURCE_ID, DataSourceError(
                                    DataSourceErrorType.valueOf(fields[2]), fields.optional(3),
                                    fields.optional(4)?.toInt(), receipt, fields.optional(5)?.let(Instant::parse)
                                ))))
                            }
                        }
                        "A" -> {
                            val snapshot = requireNotNull(pending) { "Aircraft row without a snapshot" }
                            val aircraft = parseAircraft(fields, snapshot.receipt)
                            snapshot.aircraft.add(aircraft)
                        }
                        else -> errorField("Unknown row type")
                    }
                }
            }
            flushSnapshot()
            requireRecording(frames.isNotEmpty(), 1, "Recording contains no events")
            return ReplayRecording(header.epoch, header.durationMillis, header.query, frames.toList())
        }

        private fun parseHeader(fields: List<String>): Header {
            require(fields.size == 7 && fields[0] == "ATM01-REPLAY") { "Invalid header" }
            require(fields[1] == "1") { "Unsupported format version" }
            val epoch = Instant.parse(fields[2])
            val duration = fields[3].toLong()
            require(duration in 0..Long.MAX_VALUE / NANOS_PER_MILLI) { "Invalid duration" }
            epoch.plusMillis(duration) // Validate the entire time range before starting.
            return Header(epoch, duration, AircraftQuery(fields[4].toDouble(), fields[5].toDouble(), fields[6].toDouble()))
        }

        private fun parseAircraft(fields: List<String>, receipt: Instant): Aircraft {
            require(fields.size in 2..24 && fields[1].isNotBlank()) { "Invalid aircraft fields or ID" }
            fun text(index: Int) = fields.optional(index)
            fun number(index: Int) = text(index)?.toDouble()
            fun instant(index: Int) = text(index)?.let(Instant::parse)

            val latitude = number(8)
            val longitude = number(9)
            require((latitude == null) == (longitude == null)) { "Latitude and longitude must appear together" }
            val barometric = number(10)
            val geometric = number(11)
            val fix = instant(12)
            val seen = instant(20)
            val receivedAt = instant(21) ?: receipt
            require(receivedAt <= receipt && (fix == null || fix <= receivedAt) &&
                (seen == null || seen <= receivedAt)) { "Observation time exceeds receipt time" }
            val position = if (latitude != null && longitude != null) {
                AircraftPosition(latitude, longitude, barometric, geometric, fix)
            } else {
                require(barometric == null && geometric == null && fix == null) { "Position metadata without coordinates" }
                null
            }
            return Aircraft(
                identity = AircraftIdentity(fields[1], text(2), text(3), text(4), text(5), text(6)),
                position = position,
                motion = AircraftMotion(number(13), number(14), number(15), number(16), text(17)?.toBooleanStrict()),
                flight = AircraftFlight(text(7), text(18), text(19)),
                squawk = text(22),
                emergency = text(23),
                sourceId = REPLAY_SOURCE_ID,
                lastSeenAt = seen,
                receivedAt = receivedAt
            )
        }

        private fun List<String>.optional(index: Int): String? = getOrNull(index)?.takeUnless(String::isEmpty)

        private fun errorField(message: String): Nothing = throw IllegalArgumentException(message)

        private fun requireRecording(condition: Boolean, line: Int, message: String) {
            if (!condition) throw InvalidReplayRecordingException("Line $line: $message")
        }

        private inline fun <T> parseLine(line: Int, parse: () -> T): T = try {
            parse()
        } catch (error: IllegalArgumentException) {
            throw InvalidReplayRecordingException("Line $line: ${error.message}", error)
        } catch (error: DateTimeException) {
            throw InvalidReplayRecordingException("Line $line: ${error.message}", error)
        }
    }

    private data class Header(val epoch: Instant, val durationMillis: Long, val query: AircraftQuery)
    private data class PendingSnapshot(
        val offset: Long,
        val receipt: Instant,
        val aircraft: MutableList<Aircraft> = mutableListOf()
    )
}

internal data class ReplayFrame(val offsetMillis: Long, val event: DataSourceEvent)
