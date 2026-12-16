package com.yenot.atm01.data

import android.database.sqlite.SQLiteDatabase
import com.yenot.atm01.core.domain.events.*
import java.io.Closeable
import java.io.File
import java.time.Duration

internal data class Record(val id: String, val session: String, val mode: String, val source: String,
    val track: String, val category: String, val reason: String, val status: String,
    val start: Long, val updated: Long, val label: String, val baro: Double?, val geo: Double?, val revision: Int, val unread: Boolean = true)

internal data class Sample(val session: String, val time: Long, val lat: Double, val lon: Double,
                           val baro: Double?, val geo: Double?)

/** Serialized by the event writer. Session times are distinct from the UTC retention clock. */
internal class EventStore(private val dir: File, private val limit: Long = 256L * 1024 * 1024) : Closeable {
    private val files = mutableMapOf<String,SQLiteDatabase>()
    private fun db(name: String) = files.getOrPut(name) {
        val file = dir.resolve("$name.db")
        val database = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.CREATE_IF_NECESSARY,
            { throw android.database.sqlite.SQLiteException("Database unavailable") })
        try {
            if (database.version == 0) {
                database.execSQL("PRAGMA auto_vacuum=FULL")
                database.transaction {
                    if (name == "events") {
                        execSQL("""CREATE TABLE episodes(id TEXT, session TEXT, mode TEXT, source TEXT,
                            track TEXT, category TEXT, reason TEXT, status TEXT, start INTEGER, updated INTEGER,
                            label TEXT, baro REAL, geo REAL, saved INTEGER, revision INTEGER, PRIMARY KEY(id,revision))""")
                        execSQL("CREATE INDEX period ON episodes(saved)")
                        execSQL("CREATE INDEX categoryTime ON episodes(category,saved)")
                        execSQL("CREATE INDEX aircraft ON episodes(session,track,saved)")
                    } else {
                        execSQL("""CREATE TABLE points(session TEXT, track TEXT, time INTEGER, lat REAL,
                            lon REAL, baro REAL, geo REAL, saved INTEGER, PRIMARY KEY(session,track,time))""")
                        execSQL("CREATE INDEX oldest ON points(saved)")
                    }
                    version = 1
                }
            }
            if (name == "events" && database.version == 1) database.transaction {
                execSQL("ALTER TABLE episodes ADD COLUMN unread INTEGER NOT NULL DEFAULT 0")
                version = 2
            }
            check(database.version == if (name == "events") 2 else 1)
            if (name == "events") database.execSQL("UPDATE episodes SET status='INTERRUPTED' WHERE status IN ('ACTIVE','DATA_LOST')")
            database
        } catch (e: Exception) {
            database.close()
            throw e
        }
    }

    private inline fun SQLiteDatabase.transaction(block: SQLiteDatabase.() -> Unit) {
        beginTransaction()
        try {
            block()
            setTransactionSuccessful()
        } finally { endTransaction() }
    }

    val bytes get() = listOf("", "-wal", "-shm", "-journal").sumOf { dir.resolve("tracks.db$it").length() }

    private val cleared = mutableSetOf<String>()

    fun read(id: String, revision: Int) {
        db("events").execSQL("UPDATE episodes SET unread=0 WHERE id=? AND revision<=?",arrayOf<Any>(id,revision))
    }

    fun unread(): Map<String,Int> = db("events").rawQuery(
        "SELECT mode,count(DISTINCT id) FROM episodes WHERE unread=1 GROUP BY mode",null
    ).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getInt(1)) } }

    fun clear(mode: String, topic: Topic?) {
        require(mode in setOf("SIMULATOR","REPLAY"))
        val filter = if (topic == null) "mode=?" else "mode=? AND category=?"
        val args = listOfNotNull(mode,topic?.name).toTypedArray()
        val active = mutableSetOf<String>()
        db("events").transaction {
            rawQuery("SELECT DISTINCT id FROM episodes WHERE ($filter) AND status IN ('ACTIVE','DATA_LOST')",args)
                .use { while(it.moveToNext()) active += it.getString(0) }
            delete("episodes",filter,args)
        }
        cleared += active
    }

    fun save(owner: Journal, delta: Delta, saved: Long) {
        if (!owner.persistent) return
        require(delta.entries.all { it.mode == owner.mode && it.session == owner.session && it.source == owner.source })
        require(delta.fixes.all { it.source == owner.source })
        require(delta.entries.all { row ->
            row.aircraft?.let { it.sourceId == owner.source && it.providerId == null } ?: true
        })
        if (delta.entries.isNotEmpty() || delta.promotions.isNotEmpty()) db("events").transaction {
            for ((old,new) in delta.promotions)
                execSQL("UPDATE episodes SET track=? WHERE session=? AND track=?",arrayOf(new,owner.session,old))
            for (row in delta.entries) {
                if (row.id in cleared) {
                    if (row.status !in listOf("ACTIVE","DATA_LOST","CHANGED")) cleared.remove(row.id)
                    continue
                }
                val a = row.aircraft
                val label = listOfNotNull(a?.flight?.callsign,a?.identity?.registration,a?.identity?.aircraftType,
                    a?.identity?.icao24).joinToString(" ").take(128)
                execSQL("INSERT OR REPLACE INTO episodes VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,COALESCE((SELECT unread FROM episodes WHERE id=? AND revision=?),1))",
                    arrayOf<Any?>(row.id,row.session,row.mode.name,row.source,row.track,row.topic.name,row.reason,
                        row.status,row.start.toEpochMilli(),row.updated.toEpochMilli(),label,
                        a?.position?.barometricAltitudeMeters,a?.position?.geometricAltitudeMeters,saved,row.revision,row.id,row.revision))
            }
        }
        if (delta.fixes.isEmpty() && delta.promotions.isEmpty()) return
        val history = db("tracks")
        if (bytes > limit) {
            trim(history)
            check(bytes <= limit)
        }
        history.transaction {
            for ((old,new) in delta.promotions) {
                execSQL("UPDATE OR IGNORE points SET track=? WHERE session=? AND track=?",arrayOf(new,owner.session,old))
                execSQL("DELETE FROM points WHERE session=? AND track=?",arrayOf(owner.session,old))
            }
            for ((track,p) in delta.fixes) execSQL("INSERT OR IGNORE INTO points VALUES(?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(owner.session,track,requireNotNull(p.updatedAt).toEpochMilli(),p.latitude,p.longitude,
                    p.barometricAltitudeMeters,p.geometricAltitudeMeters,saved))
        }
        trim(history)
    }

    private fun trim(history: SQLiteDatabase) {
        if (bytes > limit) history.execSQL("DELETE FROM points WHERE rowid IN (SELECT rowid FROM points ORDER BY saved,rowid LIMIT 512)")
    }

    fun prune(now: Long, retention: Duration?) {
        if (retention == null) return
        val events = db("events")
        for (system in listOf(true,false)) {
            val condition = if (system) "category='SYSTEM'" else "category!='SYSTEM'"
            val cutoff = now - Duration.ofDays(if (system) 7 else 90).toMillis()
            events.execSQL("DELETE FROM episodes WHERE rowid IN (SELECT rowid FROM episodes WHERE $condition AND saved<=? ORDER BY saved LIMIT 512)",arrayOf(cutoff))
        }
        val history = db("tracks")
        history.execSQL("DELETE FROM points WHERE rowid IN (SELECT rowid FROM points WHERE saved<=? ORDER BY saved LIMIT 512)",
            arrayOf<Any?>(now - retention.toMillis()))
        trim(history)
    }

    fun list(since: Long, topic: Topic?, track: String? = null, session: String? = null, offset: Int = 0): Pair<Int,List<Record>> {
        val args = mutableListOf(since.toString())
        var clause = "saved>=?"
        if (topic != null) { clause += " AND category=?"; args += topic.name }
        if (track != null) {
            clause += " AND track=? AND session=?"
            args += track
            args += requireNotNull(session)
        }
        val database = db("events")
        val count = database.rawQuery("SELECT count(DISTINCT id) FROM episodes WHERE $clause",args.toTypedArray())
            .use { it.moveToFirst(); it.getInt(0) }
        return count to database.rawQuery("SELECT * FROM episodes WHERE $clause ORDER BY saved DESC,rowid DESC LIMIT 201 OFFSET ${offset.coerceAtLeast(0)}",
            args.toTypedArray()).use { c -> buildList {
            while (c.moveToNext()) add(Record(c.getString(0),c.getString(1),c.getString(2),c.getString(3),
                c.getString(4),c.getString(5),c.getString(6),c.getString(7),c.getLong(8),c.getLong(9),
                c.getString(10),if (c.isNull(11)) null else c.getDouble(11),if (c.isNull(12)) null else c.getDouble(12),c.getInt(14),c.getInt(15)!=0))
        } }
    }

    fun history(session: String, track: String, since: Long, before: Long = Long.MAX_VALUE, span: Long = Long.MAX_VALUE) = db("tracks").rawQuery(
        "SELECT * FROM points WHERE session=? AND track=? AND saved>? AND time<? AND time >= (SELECT MAX(time) FROM points WHERE session=? AND track=?) - ? ORDER BY time DESC LIMIT 501",
        arrayOf(session,track,since.toString(),before.toString(),session,track,span.toString())).use { c -> buildList {
        while (c.moveToNext()) add(Sample(session,c.getLong(2),c.getDouble(3),c.getDouble(4),
            if (c.isNull(5)) null else c.getDouble(5),if (c.isNull(6)) null else c.getDouble(6)))
    } }

    override fun close() { files.values.forEach { it.close() }; files.clear() }
}
