package com.yenot.atm01.data

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import com.yenot.atm01.core.model.GeoPoint
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal data class FixResult(val home: Home?,val status: String)
internal interface LocationInput {
    fun problem(): String?
    fun last(): Home?
    suspend fun single(): Home?
    fun now() = FixTime(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtimeNanos(), null)
}

internal data class FixTime(val utc: Long, val nanos: Long, val boot: Int?) {
    private fun Home.wall() = measuredAt?.takeIf { it in 1..utc }
    private fun Home.monotonic() = elapsedNanos?.takeIf { boot != null && boot == this@FixTime.boot && it in 1..nanos }

    fun remaining(home: Home): Long {
        if (home.kind != HomeKind.CURRENT) return 0
        val wall = home.wall() ?: return 0
        val age = home.monotonic()?.let { (nanos - it) / 1_000_000 } ?: (utc - wall)
        return (300_000L - age).coerceAtLeast(0)
    }

    fun choose(previous: Home?, incoming: Home?): Home? {
        if (incoming == null) return previous
        val valid = incoming.wall()
        val candidate = incoming.copy(
            measuredAt = valid,
            elapsedNanos = incoming.monotonic().takeIf { valid != null },
            kind = if (remaining(incoming) > 0) HomeKind.CURRENT else HomeKind.LAST
        )
        if (previous == null) return candidate
        if (valid == null) return previous
        val before = previous.monotonic()
        val after = incoming.monotonic()
        val newer = if (before != null && after != null) after > before else valid > (previous.wall() ?: 0L)
        return if (newer) candidate else previous
    }
}

internal suspend fun LocationInput.locate(timeout: Long = 12000): FixResult {
    return try {
        val problem = problem()
        if (problem == "PERMISSION DENIED") return FixResult(null,problem)
        val point = if (problem == null) withTimeoutOrNull(timeout) { single() } else null
        if (point != null) FixResult(now().choose(null, point),"LOCATION UPDATED")
        else FixResult(last()?.let { now().choose(null, it.copy(kind = HomeKind.LAST)) },
            problem ?: "LOCATION TIMEOUT")
    } catch (_: SecurityException) { FixResult(null,"PERMISSION DENIED") }
      catch (_: IllegalArgumentException) { FixResult(null,"PROVIDER UNAVAILABLE") }
}

internal class DeviceLocation(private val app: Context) : LocationInput {
    private val manager get() = app.getSystemService(LocationManager::class.java)
    private fun granted(p: String) = app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun sources(): List<String> = buildList {
        if (granted(ACCESS_FINE_LOCATION)) add(LocationManager.GPS_PROVIDER)
        if (granted(ACCESS_COARSE_LOCATION)) add(LocationManager.NETWORK_PROVIDER)
    }.filter { manager?.allProviders?.contains(it) == true }

    override fun problem(): String? = when {
        !granted(ACCESS_COARSE_LOCATION) && !granted(ACCESS_FINE_LOCATION) -> "PERMISSION DENIED"
        sources().isEmpty() -> "NO PROVIDER"
        sources().none { manager?.isProviderEnabled(it)==true } -> "LOCATION DISABLED"
        else -> null
    }
    private val boot by lazy {
        try {
            android.provider.Settings.Global.getInt(app.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
                .takeIf { it >= 0 }
        } catch (_: SecurityException) { null }
    }
    override fun now() = FixTime(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtimeNanos(), boot)
    private fun Location.fix(kind: HomeKind) = Home(GeoPoint(latitude, longitude), kind, time,
        elapsedRealtimeNanos.takeIf { it in 1..android.os.SystemClock.elapsedRealtimeNanos() }, boot)

    override fun last(): Home? {
        return sources().mapNotNull { provider ->
            if (app.checkSelfPermission(ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                app.checkSelfPermission(ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException()
            }
            manager?.getLastKnownLocation(provider)?.fix(HomeKind.LAST)
        }.reduceOrNull { best, fix -> now().choose(best, fix) ?: best }
    }

    @Suppress("DEPRECATION")
    override suspend fun single(): Home? = suspendCancellableCoroutine { wait ->
        val service = manager
        val provider = sources().firstOrNull { service?.isProviderEnabled(it)==true }
        if (service == null || provider == null) {
            wait.resume(null)
            return@suspendCancellableCoroutine
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (wait.isActive) wait.resume(location.fix(HomeKind.CURRENT))
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {
                runCatching { service.removeUpdates(this) }
                if (wait.isActive) wait.resume(null)
            }
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        if (app.checkSelfPermission(ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            app.checkSelfPermission(ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException()
        }
        service.requestSingleUpdate(provider,listener,Looper.getMainLooper())
        wait.invokeOnCancellation { runCatching { service.removeUpdates(listener) } }
    }
}
