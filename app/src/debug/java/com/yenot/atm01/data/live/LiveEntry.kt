package com.yenot.atm01.data.live

import android.content.Context
import com.yenot.atm01.core.domain.datasource.LivePolling
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only an explicitly provisioned private grant can replace the offline debug scene. */
internal fun liveEntry(context: Context): LiveEntry? {
    val directory = context.noBackupFilesDir
    fun grant(config: ProviderConfig) = File(directory, "trial-${config.provider.id}")
    val configured = standbyProviders.filter { grant(it).isFile }
    if (configured.isEmpty()) return LiveEntry("START LIVE TEST", true) { SyntheticLive.session() }
    val provider = configured.singleOrNull() ?: return null
    return LiveEntry("START LIVE · ${provider.provider.name} · 1 REQUEST", false) {
        withContext(Dispatchers.IO) {
            val file = grant(provider)
            val token = try {
                if (!file.isFile || file.length() > 4096) return@withContext null
                file.readText().trim().ifEmpty { null }
            } catch (_: IOException) {
                return@withContext null
            } finally {
                file.delete()
            }
            if (file.exists() || provider.provider is Provider.FlyItaly && token == null) return@withContext null
            LivePolling(standbyProviders.map { config ->
                if (config === provider) config.source { token } else config.source()
            })
        }
    }
}
