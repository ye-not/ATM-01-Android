package com.yenot.atm01.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import android.database.sqlite.SQLiteException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Only called from worker dispatchers. The immutable asset is independent of the tile cache. */
internal class AssetDatabase(private val name: String) {
    @Volatile private var opened: SQLiteDatabase? = null

    private var failed = false

    @Synchronized
    fun open(context: Context): SQLiteDatabase {
        opened?.takeIf { it.isOpen }?.let { return it }
        // Avoid retrying a broken installation for every tile in the viewport.
        if (failed) throw IOException("Layer unavailable")
        val dir = context.noBackupFilesDir
        val file = File(dir, "$name.db")
        val marker = File(dir, "$name.sha256")
        try {
            val expected = context.assets.open("night/$name.sha256").bufferedReader().use { it.readText().trim() }
            val installed = try {
                file.isFile && marker.isFile && marker.readText() == expected && file.sha256() == expected
            } catch (_: IOException) { false }
            if (installed) {
                try {
                    return connect(file)
                } catch (_: SQLiteException) {
                    // One fresh installation below, even when the version marker matched.
                }
            }
            val tmp = File(dir, "$name.part")
            context.assets.open("night/$name.db").use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            if (tmp.sha256() != expected) throw IOException("Invalid asset")
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            marker.writeText(expected)
            return connect(file)
        } catch (error: Exception) {
            failed = true
            throw IOException("Layer unavailable", error)
        }
    }

    private fun connect(file: File): SQLiteDatabase {
        val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            db.compileStatement("SELECT count(*) FROM sqlite_master").use { it.simpleQueryForLong() }
            opened = db
            return db
        } catch (error: Exception) {
            db.close()
            throw error
        }
    }

    private fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
