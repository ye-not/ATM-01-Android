package com.yenot.atm01.core.domain.maps

import com.google.protobuf.CodedOutputStream
import com.yenot.atm01.core.domain.radar.RadarGeometry
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class MvtDecoderTest {
    private val source = XyzTile(2, 1, 1)

    @Test
    fun decodesMixedGeometryAndLayerExtent() = runTest {
        val points = feature(1, commands(1, listOf(128 to 128, -8 to 96)))
        val line = feature(2, commands(2, listOf(5 to 5, 95 to 95), listOf(120 to 82, 240 to 60)), packed = false)
        val areas = feature(3, commands(3,
            listOf(10 to 10, 100 to 10, 100 to 100, 10 to 100),
            listOf(30 to 30, 30 to 80, 80 to 80, 80 to 30),
            listOf(160 to 10, 245 to 10, 245 to 105, 160 to 105)
        ))
        val decoded = MvtDecoder.decode(source, tile(layer("survey", points, line, areas, extent = 256)))!!
        assertEquals(5, decoded.size)
        assertTrue(decoded.all { it.layer == "survey" })
        val markers = decoded[0].geometry as MapGeometry.Points
        assertEquals(-45.0, markers.positions[0].longitudeDegrees, 1e-10)
        assertEquals(40.9798980696, markers.positions[0].latitudeDegrees, 1e-10)
        assertTrue(markers.positions[1].longitudeDegrees < -90.0)
        assertEquals(source.toGeographic(95.0, 95.0, 256), (decoded[1].geometry as MapGeometry.Line).positions.last())
        assertEquals(source.toGeographic(120.0, 82.0, 256), (decoded[2].geometry as MapGeometry.Line).positions.first())
        val polygon = decoded[3].geometry as MapGeometry.Polygon
        assertEquals(1, polygon.holes.size)
        assertEquals(polygon.exterior.first(), polygon.exterior.last())
        assertEquals(polygon.holes.single().first(), polygon.holes.single().last())
        assertTrue((decoded[4].geometry as MapGeometry.Polygon).holes.isEmpty())
    }

    @Test
    fun ignoresInvalidFeaturesAndUnsupportedLayerVersions() = runTest {
        val valid = feature(1, intArrayOf(9, 0, 0))
        val missingParameter = feature(1, intArrayOf(9, 1))
        val invalidCommand = feature(2, intArrayOf(9, 0, 0, 11, 0, 10))
        val brokenFeature = byteArrayOf(34, 30, 9)
        val unsupportedType = feature(4, intArrayOf(9, 0, 0))
        val badCoordinate = feature(1, intArrayOf(9, -1, 0))
        val decoded = MvtDecoder.decode(source, tile(
            layer("wrong-version", valid, version = 1),
            layer("bad-extent", valid, extent = 0),
            layer("good", missingParameter, invalidCommand, brokenFeature, unsupportedType, badCoordinate, valid)
        ))!!
        assertEquals(listOf("good"), decoded.map { it.layer })
    }

    @Test
    fun checksPolygonClosureAndHoleOrder() = runTest {
        val outer = listOf(10 to 10, 100 to 10, 100 to 100, 10 to 100)
        val hole = listOf(30 to 30, 30 to 80, 80 to 80, 80 to 30)
        val unclosed = feature(3, commands(3, outer).dropLast(1).toIntArray())
        val holeFirst = feature(3, commands(3, hole, outer))
        val displacedHole = feature(3, commands(3, outer, hole.map { (x, y) -> x + 120 to y }))
        val valid = feature(3, commands(3, outer, hole))
        val decoded = MvtDecoder.decode(source, tile(layer("areas", unclosed, holeFirst, displacedHole, valid)))!!
        assertEquals(1, decoded.size)
        assertEquals(1, (decoded.single().geometry as MapGeometry.Polygon).holes.size)
    }

    @Test
    fun keepsTwoHolesThroughProjectionAndSkipsDegenerateNeighbour() = runTest {
        val tileId = XyzTile(8, 154, 79)
        val outer = listOf(100 to 100, 900 to 100, 900 to 900, 100 to 900)
        val hole = listOf(200 to 200, 200 to 400, 400 to 400, 400 to 200)
        val other = hole.map { (x, y) -> x + 350 to y + 350 }
        val flat = feature(3, commands(3, listOf(10 to 10, 20 to 20, 30 to 30)))
        val valid = feature(3, commands(3, outer, hole, other))
        val areas = MvtDecoder.decode(tileId, tile(layer("water", flat, valid)))!!
        val radar = RadarGeometry(tileId.toGeographic(500.0, 500.0, 4096), 1340.0, 800.0, 37040.0)
        val polygon = radar.projectMap(areas).single().geometry as ProjectedMapGeometry.Polygon
        assertEquals(2, polygon.holes.size)
        for ((ring, expected) in polygon.holes.zip(listOf(hole, other))) {
            assertEquals(ring.first(), ring.last())
            assertEquals(expected.map { (x, y) ->
                radar.toScreen(tileId.toGeographic(x.toDouble(), y.toDouble(), 4096))
            }, ring.dropLast(1))
        }
    }

    @Test
    fun rejectsBrokenTileFramingObsoleteGroupsAndCostOverruns() = runTest {
        assertNull(MvtDecoder.decode(source, byteArrayOf(26, 12, 4)))
        assertNull(MvtDecoder.decode(source, byteArrayOf(11, 12)))
        assertNull(MvtDecoder.decode(source, ByteArray(MvtDecoder.MAX_TILE_BYTES + 1)))
        val marker = feature(1, intArrayOf(9, 0, 0))
        assertNull(MvtDecoder.decode(source, tile(layer("too-many", *Array(4097) { marker }))))
        val wide = feature(2, commands(2, listOf(-4096 to 0, 8192 to 0)))
        assertNull(MvtDecoder.decode(XyzTile(0, 0, 0), tile(layer("too-dense", *Array(130) { wide }))))
        assertEquals(emptyList<MapFeature>(), MvtDecoder.decode(source, byteArrayOf()))
    }

    @Test
    fun joinsBufferedTileEdgesAndWrapsTheDateLineAtHighLatitude() = runTest {
        suspend fun endpoint(tile: XyzTile, fromX: Int, toX: Int): List<com.yenot.atm01.core.model.GeoPoint> {
            val line = feature(2, commands(2, listOf(fromX to 2030, toX to 2048)))
            return (MvtDecoder.decode(tile, tile(layer("river", line)))!!.single().geometry as MapGeometry.Line).positions
        }
        val normalWest = endpoint(XyzTile(8, 124, 19), 4000, 4096)
        val normalEast = endpoint(XyzTile(8, 125, 19), 96, 0)
        assertEquals(normalWest.last(), normalEast.last())
        val radar = RadarGeometry(normalWest.last(), 1340.0, 800.0, 18520.0)
        val joined = radar.projectMap(listOf(normalWest, normalEast.reversed()).map {
            MapFeature("river", MapGeometry.Line(it))
        }).map { (it.geometry as ProjectedMapGeometry.Lines).segments.single() }
        assertEquals(joined.first().end, joined.last().start)
        assertEquals(radar.viewport.center, joined.first().end)
        val west = endpoint(XyzTile(8, 255, 19), 4000, 4096)
        val east = endpoint(XyzTile(8, 0, 19), 96, 0)
        assertEquals(west.last(), east.last())
        assertEquals(-180.0, west.last().longitudeDegrees, 0.0)
        assertTrue(west.last().latitudeDegrees > 81.0)
    }

    private fun tile(vararg layers: ByteArray) = proto { layers.forEach { writeByteArray(3, it) } }

    private fun layer(name: String, vararg features: ByteArray, version: Int = 2, extent: Int = 4096) = proto {
        features.forEach { writeByteArray(2, it) }
        writeUInt32(15, version)
        writeUInt32(5, extent)
        writeString(1, name)
    }

    private fun feature(type: Int, words: IntArray, packed: Boolean = true) = proto {
        if (packed) writeByteArray(4, proto { words.forEach(::writeUInt32NoTag) })
        else words.forEach { writeUInt32(4, it) }
        writeEnum(3, type)
    }

    private fun commands(type: Int, vararg paths: List<Pair<Int, Int>>): IntArray = buildList {
        var x = 0
        var y = 0
        fun position(next: Pair<Int, Int>) {
            val dx = next.first - x
            val dy = next.second - y
            add((dx shl 1) xor (dx shr 31))
            add((dy shl 1) xor (dy shr 31))
            x = next.first
            y = next.second
        }
        for (path in paths) {
            if (type == 1) {
                add((path.size shl 3) or 1)
                path.forEach(::position)
            } else {
                add(9)
                position(path.first())
                add(((path.size - 1) shl 3) or 2)
                path.drop(1).forEach(::position)
                if (type == 3) add(15)
            }
        }
    }.toIntArray()

    @Test fun resolvesOpenMapTilesAttributesAndFiltersUnrelatedLayers() = runTest {
        fun tagged(layer: String, kind: String) = proto {
            writeString(1, layer)
            writeByteArray(2, feature(1, commands(1, listOf(128 to 128))) +
                proto { writeByteArray(2, byteArrayOf(0,0,1,1)) })
            writeString(3, "class")
            writeString(3, "name")
            writeByteArray(4, proto { writeString(1, kind) })
            writeByteArray(4, proto { writeString(1, "Example") })
            writeUInt32(5, 4096)
            writeUInt32(15, 2)
        }
        val data = tile(tagged("transportation","primary"), tagged("place","city"),
            tagged("water","lake"), tagged("aeroway","taxiway"), tagged("poi","shop"))
        val layers = MvtDecoder.decode(source, data, openMapTiles = true)!!.map { it.layer }
        assertEquals(listOf("roads","place:Example","water","taxiway"), layers)
        assertEquals(listOf("water"), layers.filter(MapProfile.ATC::accepts))
        assertEquals(listOf("water","taxiway"), layers.filter(MapProfile.NAV::accepts))
        assertEquals(layers, layers.filter(MapProfile.GEO::accepts))
    }

    private fun proto(write: CodedOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        CodedOutputStream.newInstance(bytes).apply {
            write()
            flush()
        }
        return bytes.toByteArray()
    }
}
