package com.yenot.atm01.data.diagnostics

import android.app.Activity
import android.app.ActivityManager
import android.graphics.Point
import android.os.Build
import android.os.Process
import android.os.StatFs
import android.os.SystemClock

internal data class DeviceDiagnostics(
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val apiLevel: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val availableRamBytes: Long,
    val totalRamBytes: Long,
    val freeStorageBytes: Long,
    val processElapsedMillis: Long
)

internal fun readDeviceDiagnostics(activity: Activity): DeviceDiagnostics {
    val size = displaySize(activity)
    val manager = activity.getSystemService(ActivityManager::class.java)
    val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
    return DeviceDiagnostics(
        manufacturer = Build.MANUFACTURER,
        model = Build.MODEL,
        androidVersion = Build.VERSION.RELEASE,
        apiLevel = Build.VERSION.SDK_INT,
        screenWidth = size.x,
        screenHeight = size.y,
        availableRamBytes = memory.availMem,
        totalRamBytes = memory.totalMem,
        freeStorageBytes = StatFs(activity.filesDir.absolutePath).availableBytes,
        processElapsedMillis = (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()).coerceAtLeast(0L)
    )
}

@Suppress("DEPRECATION")
private fun displaySize(activity: Activity): Point {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bounds = activity.windowManager.maximumWindowMetrics.bounds
        return Point(bounds.width(), bounds.height())
    }
    return Point().also { activity.windowManager.defaultDisplay.getRealSize(it) }
}
