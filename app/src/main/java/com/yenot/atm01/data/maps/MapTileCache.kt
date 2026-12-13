package com.yenot.atm01.data.maps

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import com.yenot.atm01.core.domain.maps.MvtDecoder
import com.yenot.atm01.core.domain.maps.TileCache
import com.yenot.atm01.core.domain.maps.TileKey
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.zip.CRC32

enum class MapCacheSize(val mib: Int) { M256(256), M512(512), G1(1024), G2(2048), G5(5120) }

/** One database per installation. The limit covers payloads and a conservative per-row allowance. */
internal class MapTileCache(private val file: File, @Volatile private var limit: Long) : TileCache, Closeable {
    constructor(file: File, size: MapCacheSize = MapCacheSize.M512) : this(file, size.mib * 1024L * 1024)

    private var database: SQLiteDatabase? = null

    private fun open(): SQLiteDatabase {
        database?.let { return it }
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            db.execSQL("PRAGMA auto_vacuum=FULL")
            db.execSQL("""CREATE TABLE IF NOT EXISTS tiles(
                id TEXT PRIMARY KEY, body BLOB NOT NULL, crc INTEGER NOT NULL,
                expires INTEGER NOT NULL, touched INTEGER NOT NULL, cost INTEGER NOT NULL)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS lru ON tiles(touched)")
            db.execSQL("CREATE TABLE IF NOT EXISTS usage(total INTEGER NOT NULL)")
            db.execSQL("INSERT INTO usage SELECT 0 WHERE NOT EXISTS (SELECT 1 FROM usage)")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS added AFTER INSERT ON tiles
                BEGIN UPDATE usage SET total=total+NEW.cost; END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS removed AFTER DELETE ON tiles
                BEGIN UPDATE usage SET total=total-OLD.cost; END""")
            // Reopening with a smaller budget must evict even without a new download.
            db.trim()
            database = db
            return db
        } catch (error: Exception) {
            db.close()
            throw error
        }
    }

    @Synchronized
    private fun <T> transaction(action: SQLiteDatabase.() -> T): T = try {
        val db = open()
        db.beginTransaction()
        try {
            db.action().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    } catch (error: SQLiteException) {
        close()
        throw IOException("Map cache unavailable", error)
    }

    private fun TileKey.id() = "${source.length}:$source:${revision.length}:$revision:${tile.zoom}/${tile.x}/${tile.y}"
    private fun checksum(bytes: ByteArray) = CRC32().apply { update(bytes) }.value
    private val next = "(SELECT COALESCE(MAX(touched),0)+1 FROM tiles)"

    override fun read(key: TileKey, now: Long): ByteArray? = transaction {
        val args = arrayOf(key.id())
        val bytes = rawQuery("""SELECT expires,length(body),crc,
            CASE WHEN length(body)<=${MvtDecoder.MAX_TILE_BYTES} THEN body END FROM tiles WHERE id=?""", args).use {
            if (!it.moveToFirst()) return@transaction null
            if (it.getLong(0) <= now || it.getLong(1) !in 0L..MvtDecoder.MAX_TILE_BYTES.toLong()) null
            else it.getBlob(3).takeIf { data -> checksum(data) == it.getLong(2) }
        }
        if (bytes == null) delete("tiles", "id=?", args)
        else execSQL("UPDATE tiles SET touched=$next WHERE id=?", args)
        bytes
    }

    override fun write(key: TileKey, bytes: ByteArray, expires: Long) {
        val id = key.id()
        val cost = bytes.size + id.toByteArray().size + 128L
        if (cost > limit || bytes.size > MvtDecoder.MAX_TILE_BYTES) return
        transaction {
            delete("tiles", "id=?", arrayOf(id))
            execSQL("INSERT INTO tiles VALUES(?,?,?,?,$next,?)", arrayOf(id, bytes, checksum(bytes), expires, cost))
            trim()
        }
    }

    private fun SQLiteDatabase.trim() {
        var excess = compileStatement("SELECT total FROM usage").use { it.simpleQueryForLong() } - limit
        if (excess <= 0) return
        var cutoff = 0L
        rawQuery("SELECT touched,cost FROM tiles ORDER BY touched", null).use {
            while (excess > 0 && it.moveToNext()) {
                excess -= it.getLong(1)
                cutoff = it.getLong(0)
            }
        }
        delete("tiles", "touched<=?", arrayOf(cutoff.toString()))
    }

    fun usage() = transaction { compileStatement("SELECT total FROM usage").use { it.simpleQueryForLong() } }

    fun resize(mib: Int) = transaction {
        require(MapCacheSize.entries.any { it.mib == mib })
        limit = mib * 1024L * 1024
        trim()
    }

    override fun clear() = transaction { execSQL("DELETE FROM tiles") }

    @Synchronized
    override fun close() {
        database?.close()
        database = null
    }
}
