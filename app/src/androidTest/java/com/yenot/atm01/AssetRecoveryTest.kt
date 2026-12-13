package com.yenot.atm01

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.data.AssetDatabase
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class AssetRecoveryTest {
    @Test fun matchingMarkerDoesNotHideDamageAndFailedRepairIsBounded() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(target.cacheDir.toPath(), "recovery").toFile()
        val isolated = object : ContextWrapper(target) {
            override fun getNoBackupFilesDir(): File = dir
        }
        try {
            for ((name, table) in listOf("air" to "sites", "vko" to "tiles")) {
                val file = dir.resolve("$name.db")
                dir.resolve("$name.sha256").writeText(target.assets.open("night/$name.sha256")
                    .bufferedReader().use { it.readText().trim() })
                file.writeText("broken")
                val layer = AssetDatabase(name)
                layer.open(isolated).use { db ->
                    assertSame(db, layer.open(isolated))
                    assertTrue(db.compileStatement("SELECT count(*) FROM $table").use { it.simpleQueryForLong() } > 0)
                }
                file.writeText("broken again")
                val blocked = dir.resolve("$name.part")
                assertTrue(blocked.mkdir())
                val failed = AssetDatabase(name)
                fun unavailable() {
                    try {
                        failed.open(isolated).close()
                        fail("Expected unavailable layer")
                    } catch (_: IOException) { }
                }
                unavailable()
                assertTrue(blocked.delete())
                unavailable()
                assertEquals("broken again", file.readText())
                AssetDatabase(name).open(isolated).close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
