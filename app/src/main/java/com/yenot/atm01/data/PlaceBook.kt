package com.yenot.atm01.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.yenot.atm01.core.domain.control.ControlCommand.Radar.Place
import com.yenot.atm01.core.model.GeoPoint
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

data class Favorite(val key: String, val name: String, val point: GeoPoint, val site: Long?)
enum class HomeKind { MANUAL, CURRENT, LAST }
data class Home(val point: GeoPoint, val kind: HomeKind, val measuredAt: Long? = null,
                val elapsedNanos: Long? = null, val boot: Int? = null)
data class SavedPlaces(val home: Home? = null, val auto: Boolean = false, val list: List<Favorite> = emptyList())

internal class PlaceBook private constructor(file: File) {
    companion object {
        private val stores = mutableMapOf<File,PlaceBook>()
        @Synchronized fun at(file: File) = stores.getOrPut(file) { PlaceBook(file) }
    }
    private val store = PreferenceDataStoreFactory.create { file }
    private val key = stringPreferencesKey("places_v1")
    private fun JSONObject.point() = GeoPoint(getDouble("lat"),getDouble("lon"))
    private fun GeoPoint.json() = JSONObject().put("lat",latitudeDegrees).put("lon",longitudeDegrees)
    private fun decode(raw: String?): SavedPlaces {
        if (raw == null) return SavedPlaces()
        val obj = JSONObject(raw)
        val home = obj.optJSONObject("home")?.let { Home(it.point(), HomeKind.valueOf(it.getString("kind")),
            it.optLong("measuredAt").takeIf { ms -> ms > 0 },
            it.optLong("elapsedNanos").takeIf { ns -> ns > 0 },
            it.optInt("boot", -1).takeIf { count -> count >= 0 }) }
        val rows = obj.getJSONArray("favorites")
        return SavedPlaces(home,obj.getBoolean("auto"),List(rows.length()) {
            val row = rows.getJSONObject(it)
            Favorite(row.getString("key"),row.getString("name"),row.point(),
                if (row.has("site")) row.getLong("site") else null)
        })
    }

    suspend fun load(): SavedPlaces {
        val saved = decode(store.data.first()[key])
        return if (saved.home?.kind == HomeKind.CURRENT) saved.copy(home=saved.home.copy(kind=HomeKind.LAST)) else saved
    }

    suspend fun save(s: SavedPlaces) {
        val obj = JSONObject().put("auto",s.auto)
        s.home?.let { obj.put("home",it.point.json().put("kind",it.kind.name).put("measuredAt",it.measuredAt)
            .put("elapsedNanos",it.elapsedNanos).put("boot",it.boot)) }
        val rows = JSONArray()
        for (f in s.list) rows.put(f.point.json().put("key",f.key).put("name",f.name).put("site",f.site))
        obj.put("favorites",rows)
        store.edit { it[key] = obj.toString() }
    }
}

internal fun SavedPlaces.change(cmd: Place): SavedPlaces {
    val items = list.toMutableList()
    when (cmd) {
        is Place.ManualHome -> return copy(home=Home(cmd.point,HomeKind.MANUAL),auto=false)
        is Place.Add -> {
            require(cmd.name.isNotBlank())
            if (cmd.site != null && items.any { it.site == cmd.site }) return this
            items.add(Favorite(UUID.randomUUID().toString(),cmd.name.trim(),cmd.point,cmd.site))
        }
        is Place.Delete -> items.removeAll { it.key == cmd.key }
        is Place.Rename -> {
            require(cmd.name.isNotBlank())
            val i = items.indexOfFirst { it.key == cmd.key }
            if (i>=0) items[i] = items[i].copy(name=cmd.name.trim())
        }
        is Place.Move -> {
            val i = items.indexOfFirst { it.key == cmd.key }
            if (i>=0 && i+cmd.step in items.indices) items.add(i+cmd.step,items.removeAt(i))
        }
        else -> error("Unsupported place command")
    }
    return copy(list=items)
}
