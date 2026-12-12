package com.yenot.atm01.data.live

internal fun liveEntry(): LiveEntry = LiveEntry("START LIVE TEST", true) { SyntheticLive.session() }
