package com.yenot.atm01.core.domain.maps

import com.google.protobuf.CodedInputStream
import com.google.protobuf.InvalidProtocolBufferException

/** OpenMapTiles 3.x. Resolve only attributes used by the radar. */
internal class OpenMapTiles private constructor(
    private val layer: String, private val keys: List<String>, private val values: List<String?>
) {
    companion object {
        private val layers = setOf("water", "waterway", "boundary", "transportation", "building",
            "landcover", "landuse", "park", "aeroway", "place")

        fun parse(bytes: ByteArray): OpenMapTiles? {
            val input = CodedInputStream.newInstance(bytes)
            var layer = ""
            val keys = mutableListOf<String>()
            val values = mutableListOf<String?>()
            while (!input.isAtEnd) {
                when (val tag = input.readTag()) {
                    10 -> layer = input.readStringRequireUtf8()
                    26 -> {
                        if (keys.size >= 512) return null
                        keys.add(input.readStringRequireUtf8())
                    }
                    34 -> {
                        if (values.size >= 16384) return null
                        val value = CodedInputStream.newInstance(input.readByteArray())
                        values.add(when (value.readTag()) {
                            10 -> value.readStringRequireUtf8().take(80)
                            32, 40 -> value.readInt64().toString()
                            48 -> value.readSInt64().toString()
                            else -> null
                        })
                    }
                    else -> if (tag and 7 in 3..4 || !input.skipField(tag)) return null
                }
            }
            return if (layer in layers) OpenMapTiles(layer, keys, values) else null
        }
    }

    fun style(feature: ByteArray, zoom: Int): String? {
        var kind: String? = null
        var name: String? = null
        var level: Int? = null
        val input = CodedInputStream.newInstance(feature)
        try {
            while (!input.isAtEnd) {
                val tag = input.readTag()
                if (tag == 18) {
                    val limit = input.pushLimit(input.readRawVarint32())
                    while (input.bytesUntilLimit > 0) {
                        val key = keys.getOrNull(input.readUInt32()) ?: return null
                        val value = values.getOrNull(input.readUInt32())
                        when (key) {
                            "class" -> kind = value
                            "name" -> name = value
                            "admin_level" -> level = value?.toIntOrNull()
                        }
                    }
                    input.popLimit(limit)
                } else if (tag and 7 in 3..4 || !input.skipField(tag)) return null
            }
        } catch (_: InvalidProtocolBufferException) { return null }
        return when (layer) {
            "water" -> "water"
            "waterway" -> "water".takeIf { kind == "river" || kind == "canal" }
            "boundary" -> "boundary".takeIf { (level ?: 99) <= 4 }
            "building" -> "buildings".takeIf { zoom >= 13 }
            "place" -> name?.takeIf { it.isNotBlank() && (kind == "city" || kind == "town" ||
                zoom >= 11 && kind == "village") }?.let { "place:$it" }
            "transportation" -> when (kind) {
                "motorway", "trunk", "primary", "secondary" -> "roads"
                "tertiary", "minor" -> "minor".takeIf { zoom >= 11 }
                else -> null
            }
            "aeroway" -> kind?.takeIf { it == "taxiway" || it == "apron" }
            "landuse" -> "urban".takeIf { kind == "residential" || kind == "industrial" || kind == "commercial" }
            "landcover" -> "land".takeIf { kind == "wood" || kind == "grass" }
            "park" -> "land"
            else -> null
        }
    }
}
