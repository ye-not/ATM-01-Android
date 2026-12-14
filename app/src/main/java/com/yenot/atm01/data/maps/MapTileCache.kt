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

/** Reserve space for indexes, page slack and the rollback journal before accepting payloads. */
internal class MapTileCache(private val file: File, @Volatile private var limit: Long) : TileCache, Closeable {
    constructor(file: File, size: MapCacheSize = MapCacheSize.M512) : this(file, size.mib * 1024L * 1024)

    @Volatile override var generation = 0L
        private set
    @Volatile var ready = false
        private set
    // Do not reclaim another application's cache for optional map data.
    internal var available: () -> Long = {
        try { android.os.StatFs(file.absoluteFile.parent!!).availableBytes }
        catch (_: IllegalArgumentException) { 0L }
    }
    private var resizeCeiling = 0L
    private val pageBudget get() = limit * 45 / 100
    val capacity get() = limit
    @Volatile internal var peakBytes = 0L
        private set
    fun physical() = listOf("", "-wal","-shm","-journal").sumOf { File(file.path + it).length() }
    // Small logical budgets are only used by the legacy row-cost tests.
    private val payload get() = if (limit < 65536) limit else limit / 3

    @Synchronized override fun commit(expected: Long,key: TileKey,bytes: ByteArray) {
        if (ready && expected == generation) {
            try { write(key,bytes,Long.MAX_VALUE) }
            catch (e: IOException) { ready = false; throw e }
        }
    }

    private var database: SQLiteDatabase? = null

    private fun open(): SQLiteDatabase {
        database?.let { return it }
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            db.disableWriteAheadLogging()
            db.rawQuery("PRAGMA journal_mode=DELETE",null).use {
                if (!it.moveToFirst() || !it.getString(0).equals("delete",true)) throw IOException("Rollback journal unavailable")
            }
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
            if (limit >= 65536) {
                db.setMaximumSize(pageBudget / db.pageSize * db.pageSize)
                if (resizeCeiling == 0L && physical() > limit) throw IOException("Map cache over limit")
            }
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
            db.action().also {
                val used = physical()
                peakBytes = maxOf(peakBytes, used)
                if (limit >= 65536 && used > maxOf(limit,resizeCeiling)) throw IOException("Transaction over limit")
                db.setTransactionSuccessful()
            }
        } finally {
            db.endTransaction()
        }
    } catch (error: SQLiteException) {
        ready = false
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
        if (cost > payload || bytes.size > MvtDecoder.MAX_TILE_BYTES) return
        transaction {
            delete("tiles", "id=?", arrayOf(id))
            trim(cost)
            if (limit >= 65536 && available() < bytes.size * 3L + 65536) throw IOException("Storage full")
            execSQL("INSERT INTO tiles VALUES(?,?,?,?,$next,?)", arrayOf(id, bytes, checksum(bytes), expires, cost))
            trim()
        }
    }

    private fun SQLiteDatabase.trim(reserve: Long = 0) {
        var excess = compileStatement("SELECT total FROM usage").use { it.simpleQueryForLong() } + reserve - payload
        if (excess <= 0) return
        var cutoff = 0L
        rawQuery("SELECT touched,cost FROM tiles WHERE id NOT LIKE '8:metadata:%' ORDER BY touched", null).use {
            while (excess > 0 && it.moveToNext()) {
                excess -= it.getLong(1)
                cutoff = it.getLong(0)
            }
        }
        delete("tiles", "id NOT LIKE '8:metadata:%' AND touched<=?", arrayOf(cutoff.toString()))
    }

    fun usage() = transaction { compileStatement("SELECT total FROM usage").use { it.simpleQueryForLong() } }

    fun resize(mib: Int) {
        require(MapCacheSize.entries.any { it.mib == mib })
        resizeBytes(mib * 1024L * 1024)
    }

    @Synchronized internal fun resizeBytes(bytes: Long) {
        ready = false
        generation++
        require(bytes > 0)
        // The rollback journal during a reduction belongs to the old budget.
        // Confirm the smaller limit only after the transaction has committed.
        val previous = limit
        resizeCeiling = previous
        try {
            limit = bytes
            transaction { trim() }
            val db = open()
            if (physical() > pageBudget) transaction { execSQL("DELETE FROM tiles") }
            if (physical() > pageBudget) throw IOException("Resize unconfirmed")
            val aligned = pageBudget / db.pageSize * db.pageSize
            if (db.setMaximumSize(aligned) > aligned) throw IOException("Page limit unconfirmed")
            peakBytes = physical()
            ready = true
        } catch (e: SQLiteException) {
            throw IOException("Resize unavailable",e)
        } finally {
            if (!ready) limit = previous
            resizeCeiling = 0
        }
    }

    @Synchronized override fun clear() {
        generation++
        transaction { execSQL("DELETE FROM tiles") }
        if (usage() != 0L || (limit >= 65536 && physical() > limit)) throw IOException("Clear unconfirmed")
    }

    @Synchronized
    override fun close() {
        database?.close()
        database = null
    }
}
