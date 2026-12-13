package com.yenot.atm01.core.domain.maps

import com.google.protobuf.CodedInputStream
import com.google.protobuf.InvalidProtocolBufferException
import com.yenot.atm01.core.model.GeoPoint
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlin.math.ceil

/** Reads the geometry fields of an uncompressed MVT 2.x tile. Optional source-specific attributes are resolved before projecting geometry. */
object MvtDecoder {
    const val MAX_TILE_BYTES = 1_048_576
    private const val MAX_LAYERS = 64
    private const val MAX_FEATURES = 4096
    private const val MAX_EXTENT = 65_536
    private const val MAX_GEOMETRY_WORDS = 16_384
    private const val MAX_TILE_VERTICES = 65_536

    /** Null denotes an unreadable tile or a tile exceeding the cost bounds. */
    suspend fun decode(tile: XyzTile, bytes: ByteArray, openMapTiles: Boolean = false): List<MapFeature>? {
        if (bytes.size > MAX_TILE_BYTES) return null
        val budget = DecodeBudget(currentCoroutineContext())
        val input = CodedInputStream.newInstance(bytes)
        return try {
            buildList {
                var layerCount = 0
                input.readFields { tag ->
                    budget.checkActive()
                    if (tag == 26) { // Tile.layers
                        require(++layerCount <= MAX_LAYERS)
                        val bytes = input.readByteArray()
                        val schema = if (openMapTiles) OpenMapTiles.parse(bytes) ?: return@readFields else null
                        addAll(readLayer(tile, bytes, budget, schema))
                    } else input.skipFieldChecked(tag)
                }
            }
        } catch (_: InvalidProtocolBufferException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: TileBudgetExceeded) {
            null
        }
    }

    private fun readLayer(tile: XyzTile, bytes: ByteArray, budget: DecodeBudget, schema: OpenMapTiles?): List<MapFeature> {
        val input = CodedInputStream.newInstance(bytes)
        var name: String? = null
        var version = 0
        var extent = 0
        val features = mutableListOf<Pair<ByteArray, String?>>()
        try {
            input.readFields { tag ->
                budget.checkActive()
                when (tag) {
                    10 -> name = input.readStringRequireUtf8()
                    18 -> {
                        val feature = input.readByteArray()
                        val style = schema?.style(feature, tile.zoom)
                        if (schema == null || style != null) {
                            budget.countFeature()
                            features += feature to style
                        }
                    }
                    40 -> extent = input.readUInt32()
                    120 -> version = input.readUInt32()
                    else -> input.skipFieldChecked(tag)
                }
            }
        } catch (_: InvalidProtocolBufferException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        val layer = name?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return emptyList()
        if (version != 2 || extent !in 1..MAX_EXTENT) return emptyList()
        return buildList {
            for ((feature, style) in features) {
                budget.checkActive()
                readFeature(tile, feature, extent, budget).forEach { add(MapFeature(style ?: layer, it)) }
            }
        }
    }

    private fun readFeature(tile: XyzTile, bytes: ByteArray, extent: Int, budget: DecodeBudget): List<MapGeometry> {
        val input = CodedInputStream.newInstance(bytes)
        val words = IntArray(minOf(bytes.size, MAX_GEOMETRY_WORDS))
        var length = 0
        var type = 0
        fun readWord() {
            require(length < words.size)
            words[length++] = input.readUInt32()
        }
        return try {
            input.readFields { tag ->
                when (tag) {
                    24 -> type = input.readEnum()
                    32 -> readWord()
                    34 -> {
                        val oldLimit = input.pushLimit(input.readRawVarint32())
                        while (input.bytesUntilLimit > 0) readWord()
                        input.popLimit(oldLimit)
                    }
                    else -> input.skipFieldChecked(tag)
                }
            }
            if (length == 0) emptyList() else {
                val commands = GeometryCommands(words, length, extent)
                when (type) {
                    1 -> {
                        val points = commands.readPoints(commands.readCommand(1))
                        require(commands.done)
                        points.forEach { _ -> budget.countVertex() }
                        listOf(MapGeometry.Points(points.map { tile.toGeographic(it.x.toDouble(), it.y.toDouble(), extent) }))
                    }
                    2 -> buildList {
                        while (!commands.done) {
                            val path = commands.readPath(minLineCount = 1)
                            add(MapGeometry.Line(geographicPath(tile, path, extent, budget)))
                        }
                    }
                    3 -> readPolygons(tile, commands, extent, budget)
                    else -> emptyList()
                }
            }
        } catch (_: InvalidProtocolBufferException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private fun readPolygons(
        tile: XyzTile,
        commands: GeometryCommands,
        extent: Int,
        budget: DecodeBudget
    ): List<MapGeometry.Polygon> = buildList {
        var exterior: List<GeoPoint>? = null
        var exteriorBounds: TileBounds? = null
        val holes = mutableListOf<List<GeoPoint>>()
        while (!commands.done) {
            val ring = commands.readPath(minLineCount = 2)
            require(commands.readCommand(7) == 1 && ring.first() != ring.last())
            val area = signedArea(ring)
            require(area != 0L)
            val bounds = TileBounds.of(ring)
            if (area > 0) { // A clockwise exterior has positive area in tile coordinates (Y down).
                exterior?.let { add(MapGeometry.Polygon(it, holes.toList())) }
                holes.clear()
                exterior = geographicPath(tile, ring + ring.first(), extent, budget)
                exteriorBounds = bounds
            } else {
                require(exteriorBounds?.contains(bounds) == true)
                holes += geographicPath(tile, ring + ring.first(), extent, budget)
            }
        }
        exterior?.let { add(MapGeometry.Polygon(it, holes.toList())) }
    }

    private fun geographicPath(
        tile: XyzTile,
        path: List<TilePoint>,
        extent: Int,
        budget: DecodeBudget
    ): List<GeoPoint> = buildList {
        // Split long edges in unwrapped tile space before normalizing longitude.
        val maxStep = extent * (1 shl tile.zoom).toDouble() / 180.0
        budget.countVertex()
        add(tile.toGeographic(path.first().x.toDouble(), path.first().y.toDouble(), extent))
        for (index in 1 until path.size) {
            val from = path[index - 1]
            val to = path[index]
            val dx = to.x - from.x
            val dy = to.y - from.y
            val steps = ceil(maxOf(abs(dx), abs(dy)) / maxStep).toInt().coerceAtLeast(1)
            for (step in 1..steps) {
                budget.countVertex()
                val fraction = step.toDouble() / steps
                add(tile.toGeographic(from.x + dx * fraction, from.y + dy * fraction, extent))
            }
        }
    }

    private fun signedArea(ring: List<TilePoint>): Long {
        var previous = ring.last()
        var twiceArea = 0L
        for (next in ring) {
            twiceArea += previous.x.toLong() * next.y - next.x.toLong() * previous.y
            previous = next
        }
        return twiceArea
    }

    private inline fun CodedInputStream.readFields(read: (Int) -> Unit) {
        while (true) {
            val tag = readTag()
            if (tag == 0) return
            read(tag)
        }
    }

    private fun CodedInputStream.skipFieldChecked(tag: Int) {
        require(tag and 7 !in 3..4 && skipField(tag)) // The MVT schema has no protobuf groups.
    }

    private class DecodeBudget(private val context: CoroutineContext) {
        private var features = 0
        private var vertices = 0

        fun checkActive() = context.ensureActive()

        fun countFeature() {
            if (++features > MAX_FEATURES) throw TileBudgetExceeded()
        }

        fun countVertex() {
            checkActive()
            if (++vertices > MAX_TILE_VERTICES) throw TileBudgetExceeded()
        }
    }

    private class TileBudgetExceeded : RuntimeException()

    private data class TilePoint(val x: Int, val y: Int)

    private data class TileBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun contains(other: TileBounds) =
            left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

        companion object {
            fun of(points: List<TilePoint>) = TileBounds(
                points.minOf { it.x }, points.minOf { it.y },
                points.maxOf { it.x }, points.maxOf { it.y }
            )
        }
    }

    private class GeometryCommands(private val words: IntArray, private val length: Int, extent: Int) {
        private var index = 0
        private var x = 0
        private var y = 0
        private val buffer = -extent.toLong()..2L * extent
        val done get() = index == length

        fun readCommand(id: Int): Int {
            require(index < length)
            val command = words[index++]
            val count = command ushr 3
            require(command and 7 == id && count > 0)
            return count
        }

        fun readPoints(count: Int): List<TilePoint> {
            require(count <= (length - index) / 2)
            return List(count) {
                val nextX = x.toLong() + zigZag(words[index++])
                val nextY = y.toLong() + zigZag(words[index++])
                require(nextX in buffer && nextY in buffer)
                x = nextX.toInt()
                y = nextY.toInt()
                TilePoint(x, y)
            }
        }

        fun readPath(minLineCount: Int): List<TilePoint> {
            require(readCommand(1) == 1)
            val start = readPoints(1).single()
            val count = readCommand(2)
            require(count >= minLineCount)
            val path = listOf(start) + readPoints(count)
            require(path.zipWithNext().none { (first, second) -> first == second })
            return path
        }

        private fun zigZag(word: Int): Int = (word ushr 1) xor -(word and 1)
    }
}
