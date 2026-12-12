package com.yenot.atm01.data.live

import android.content.Context
import com.yenot.atm01.core.domain.datasource.LivePolling

internal fun liveEntry(@Suppress("UNUSED_PARAMETER") context: Context): LiveEntry? =
    if (standbyProviders.none { it.policy.enabled }) null
    else LiveEntry("START LIVE", false) { LivePolling(standbyProviders.map { it.source() }) }
