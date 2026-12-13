package com.yenot.atm01

class OfflineMapRunner : androidx.test.runner.AndroidJUnitRunner() {
    override fun onCreate(arguments: android.os.Bundle) {
        instrumentationMaps = true
        super.onCreate(arguments)
    }
}
