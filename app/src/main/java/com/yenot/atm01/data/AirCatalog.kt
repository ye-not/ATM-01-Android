package com.yenot.atm01.data

import android.content.Context
import android.database.Cursor
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.model.GeoPoint
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class Site(
    val id: Long, val ident: String, val kind: String, val name: String, val point: GeoPoint,
    val elevationM: Double?, val country: String?, val region: String?, val city: String?,
    val icao: String?, val iata: String?, val service: String?, val frequencyKHz: Double?,
    val dmeKHz: Double?, val channel: String?
) {
    val code get() = icao ?: iata ?: ident
    val beacon get() = id < 0
}

internal data class Strip(
    val ends: String, val start: GeoPoint?, val end: GeoPoint?, val lengthM: Double?,
    val widthM: Double?, val surface: String?, val closed: Boolean?, val displacedM: Pair<Double?, Double?>
)
internal data class SiteCard(val site: Site, val strips: List<Strip>, val radio: List<String>)
internal data class ChartSite(val site: Site, val strips: List<Strip>)

internal class AirCatalog(context: Context) {
    private val app = context.applicationContext
    private companion object { val database = AssetDatabase("air") }
    private val db get() = database.open(app)
    private fun Cursor.number(i: Int) = if (isNull(i)) null else getDouble(i)
    private fun Cursor.point(i: Int): GeoPoint? {
        val lat = number(i)?.takeIf { abs(it) <= 90 } ?: return null
        val lon = number(i+1)?.takeIf { abs(it) <= 180 } ?: return null
        return GeoPoint(lat, lon)
    }
    private fun Cursor.site() = Site(getLong(0),getString(1),getString(2),getString(3),point(4)!!,
        number(6),getString(7),getString(8),getString(9),getString(10),getString(11),getString(12),
        number(13),number(14),getString(15))

    fun counts() = listOf("sites WHERE id>0","sites WHERE id<0","strips","radio").map { table ->
        db.compileStatement("SELECT count(*) FROM $table").use { it.simpleQueryForLong() }
    }

    fun search(query: String): List<Site> {
        val term = query.trim()
        if (term.isEmpty()) return emptyList()
        return db.rawQuery("""SELECT * FROM sites WHERE id>0 AND instr(terms,?)>0
            ORDER BY CASE WHEN icao=? OR iata=? OR ident=? THEN 0 WHEN kind='large_airport' THEN 1 ELSE 2 END,
            name LIMIT 30""", arrayOf(term.lowercase(),term.uppercase(),term.uppercase(),term.uppercase())).use { c ->
            buildList { while (c.moveToNext()) add(c.site()) }
        }
    }

    private fun strips(id: Long) = db.rawQuery("SELECT * FROM strips WHERE site=?",arrayOf(id.toString())).use { c ->
        buildList {
            while (c.moveToNext()) {
                val start = c.point(4)
                val end = c.point(6)
                val length = c.number(8)?.takeIf { it > 0 }
                val valid = start != null && end != null &&
                    SphericalGeodesy.inverse(start, end).distanceMeters.let {
                        it > 0 && it <= 20000 && (length == null || abs(it - length) <= max(300.0, length / 2))
                    }
                add(Strip((c.getString(2) ?: "—") + " / " + (c.getString(3) ?: "—"),
                    start.takeIf { valid }, end.takeIf { valid }, length, c.number(9), c.getString(10),
                    c.number(11)?.let { it != 0.0 }, c.number(12) to c.number(13)))
            }
        }
    }

    fun card(id: Long): SiteCard? {
        val site = db.rawQuery("SELECT * FROM sites WHERE id=?",arrayOf(id.toString())).use {
            if (it.moveToFirst()) it.site() else return null
        }
        val radio = db.rawQuery("SELECT role,description,mhz FROM radio WHERE site=?",arrayOf(id.toString())).use { c ->
            buildList { while (c.moveToNext()) add(listOfNotNull(c.getString(0),c.getString(1),
                c.number(2)?.let { "$it MHz" }).distinct().joinToString(" · ")) }
        }
        return SiteCard(site,strips(id),radio)
    }

    // Latitude index and wrapped longitude filter bound I/O. Rank visible candidates by spherical distance.
    private suspend fun within(center: GeoPoint, meters: Double, condition: String, limit: Int,
                               visible: (GeoPoint) -> Boolean): List<Site> {
        val lat = center.latitudeDegrees
        val angle = meters / 6371008.8
        val dy = Math.toDegrees(angle)
        val dx = if (abs(lat)+dy >= 90) 180.0 else Math.toDegrees(asin(sin(angle)/cos(Math.toRadians(lat))))
        val lon = center.longitudeDegrees.toString()
        val best = java.util.PriorityQueue<Pair<Double,Site>>(compareByDescending { it.first })
        val job = currentCoroutineContext()
        db.rawQuery("""SELECT * FROM sites WHERE lat BETWEEN ? AND ? AND
            (abs(lon-?)<=CAST(? AS REAL) OR abs(lon-?)>=CAST(? AS REAL)) AND ($condition)""",
            arrayOf((lat-dy).toString(),(lat+dy).toString(),lon,dx.toString(),lon,(360-dx).toString())).use { c ->
            while (c.moveToNext()) {
                job.ensureActive()
                val p = c.point(4) ?: continue
                val distance = SphericalGeodesy.inverse(center,p).distanceMeters
                if (distance > meters || (best.size >= limit && best.peek()!!.first <= distance) || !visible(p)) continue
                best.add(distance to c.site())
                if (best.size > limit) best.poll()
            }
        }
        return best.sortedBy { it.first }.map { it.second }
    }

    suspend fun nearest(point: GeoPoint): List<Site> {
        var radius = 25000.0
        while (true) {
            val result = within(point,radius,"id>0 AND kind!='closed'",12) { true }
            if (result.size == 12 || radius >= 20100000) return result
            radius *= 2
        }
    }

    suspend fun chart(g: RadarGeometry): List<ChartSite> {
        val nm = g.viewport.rangeMeters / 1852
        val airport = when {
            nm > 80 -> "kind='large_airport'"
            nm > 20 -> "kind IN ('large_airport','medium_airport')"
            else -> "kind IN ('large_airport','medium_airport','small_airport','seaplane_base')"
        }
        suspend fun group(sql: String, cap: Int) = within(g.projection.center,
            g.viewport.maxCornerDistanceMeters,sql,cap,g::isVisible)
        val airports = group("id>0 AND $airport",32)
        val aids = if (nm <= 80) group("id<0 AND kind!='TACAN'",24) else emptyList()
        return (airports + aids).map { ChartSite(it, if (nm <= 10 && !it.beacon) strips(it.id) else emptyList()) }
    }
}
