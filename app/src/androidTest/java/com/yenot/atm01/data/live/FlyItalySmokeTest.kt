package com.yenot.atm01.data.live

import android.graphics.Bitmap
import android.os.SystemClock
import android.text.Html
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.MainActivity
import com.yenot.atm01.core.domain.control.*
import com.yenot.atm01.core.domain.datasource.*
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.radar.sampleRadarMotion
import com.yenot.atm01.core.domain.settings.ObservationCenter
import com.yenot.atm01.core.domain.tracking.TrackState
import com.yenot.atm01.core.domain.tracking.TrackingClock
import com.yenot.atm01.core.domain.tracking.TrackKey
import com.yenot.atm01.core.model.Aircraft
import com.yenot.atm01.data.settings.DataStoreSettingsRepository
import com.yenot.atm01.ui.main.MainScreenViewModel
import com.yenot.atm01.ui.sources.SourceAction
import java.io.File
import java.time.Instant
import javax.net.ssl.HttpsURLConnection
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Rule
import org.junit.Test

/** Explicit opt-in only, in an isolated debug installation. No HTTP body or identifier is exported. */
class FlyItalySmokeTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val report = File(context.filesDir, "fly-summary.txt")
    private val area = AircraftQuery(55.73, 37.25, 75000.0)
    private lateinit var model: MainScreenViewModel
    private val radar get() = model.state.value.radar
    private val known = mutableMapOf<String, Aircraft>()
    private val fields = mutableMapOf<String, Int>()
    private var rows = 0
    private var peak = 0
    private var moved = 0
    private var aligned = 0
    private var comparable = 0
    private var attempts = 0
    private var successes = 0
    private var failures = 0
    @Volatile private var deadline = Long.MAX_VALUE
    @Volatile private var halted = false
    private val verified = CompletableDeferred<Unit>()

    @Test
    fun compareTrackingClockWithAndroid() {
        val clock = TrackingClock.system()
        val start = clock.now()
        SystemClock.sleep(250)
        val current = clock.now()
        val wall = System.currentTimeMillis()
        val projected = start.utc.plus(current.elapsed.minus(start.elapsed))
        val delta = maxOf(abs(current.utc.toEpochMilli() - wall), abs(projected.toEpochMilli() - wall))
        instrumentation.sendStatus(0, android.os.Bundle().apply {
            putString("clockCheck", "device=$wall tracking=${current.utc} projected=$projected maxDeltaMs=$delta")
        })
        check(delta <= 2000)
    }

    private fun record(data: List<Aircraft>) {
        peak = maxOf(peak, data.distinctBy { it.identity.id }.size)
        for (a in data) {
            rows++
            fun field(name: String, value: Any?) {
                if (value != null) fields[name] = (fields[name] ?: 0) + 1
            }
            field("icao", a.identity.icao24)
            field("callsign", a.flight.callsign)
            field("type", a.identity.aircraftType)
            field("registration", a.identity.registration)
            field("position", a.position)
            field("positionTime", a.position?.updatedAt)
            val fixTime = a.position?.updatedAt
            if (fixTime != null && fixTime > a.receivedAt) field("futurePosition", true)
            if (a.lastSeenAt?.isAfter(a.receivedAt) == true) field("futureContact", true)
            if (fixTime != null && fixTime <= a.receivedAt.minusSeconds(10)) field("staleAtReceipt", true)
            field("baro", a.position?.barometricAltitudeMeters)
            field("geom", a.position?.geometricAltitudeMeters)
            field("gs", a.motion.groundSpeedMetersPerSecond)
            field("track", a.motion.trackDegrees)
            field("heading", a.motion.headingDegrees)
            field("vertical", a.motion.verticalRateMetersPerSecond)
            field("squawk", a.squawk)
            field("seen", a.lastSeenAt)
            val previous = known.put(a.identity.id, a) ?: continue
            val old = previous.position ?: continue
            val fix = a.position ?: continue
            if ((fix.updatedAt ?: continue) <= (old.updatedAt ?: continue)) continue
            val delta = SphericalGeodesy.inverse(old.coordinates, fix.coordinates)
            if (delta.distanceMeters < 50) continue
            moved++
            val course = a.motion.trackDegrees ?: continue
            val direction = delta.initialAzimuthDegrees ?: continue
            comparable++
            if (abs((course - direction + 540) % 360 - 180) <= 30) aligned++
        }
    }

    private fun source(token: String, limit: Int): PollingSource {
        val https = AircraftHttps(4000, 5000) { url ->
            check(url.toExternalForm() == "https://api.flyitalyadsb.com/v2/lat/55.73/lon/37.25/dist/75")
            (url.openConnection() as HttpsURLConnection).apply {
                setRequestProperty("User-Agent", "ATM-01/0.0.4 (Android; private smoke test)")
            }
        }
        var status: Int? = null
        val adapter = LiveAdapter(Provider.FlyItaly(), { token }, AircraftHttp { url, key ->
            https.get(url, key).also { status = it.status }
        })
        val bounded = object : AircraftDataSource by adapter {
            override fun observeAircraft(query: AircraftQuery) = flow {
                check(query == area)
                if (attempts > 0) verified.await()
                val start = SystemClock.elapsedRealtime()
                if (halted || attempts >= limit || start >= deadline) awaitCancellation()
                if (attempts == 0) deadline = start + 300000L
                attempts++
                status = null
                val result = withTimeoutOrNull(minOf(12000L, deadline - start)) {
                    adapter.observeAircraft(area).single()
                } ?: DataSourceEvent.Failure(info.id, DataSourceError(DataSourceErrorType.TIMEOUT, occurredAt = Instant.now()))
                val end = SystemClock.elapsedRealtime()
                val list = (result as? DataSourceEvent.Snapshot)?.data?.aircraft
                val error = (result as? DataSourceEvent.Failure)?.error?.type
                if (list != null) {
                    val received = result.data.receivedAt
                    val times = list.mapNotNull { it.position?.updatedAt }
                    val contacts = list.mapNotNull { it.lastSeenAt }
                    fun ages(values: List<Instant>): String {
                        val ms = values.map { received.toEpochMilli() - it.toEpochMilli() }
                        return "${ms.minOrNull()}..${ms.maxOrNull()}"
                    }
                    report.appendText("utc=$received tracker=${model.state.value.sourceMotionTime?.invoke()?.now} " +
                        "posMs=${ages(times)} contactMs=${ages(contacts)} firstFix=${times.minOrNull()} lastFix=${times.maxOrNull()}\n")
                    record(list)
                    successes++
                    failures = 0
                } else {
                    failures++
                    if (attempts == 1 || failures >= 2 ||
                        error !in listOf(DataSourceErrorType.NETWORK, DataSourceErrorType.TIMEOUT, DataSourceErrorType.SERVER)
                    ) halted = true
                }
                report.appendText("attempt=$attempts http=$status ms=${end-start} count=${list?.size} error=$error\n")
                if (list != null) report.appendText("unique=${known.size} peak=$peak rows=$rows fields=$fields\n")
                if (attempts >= limit || end >= deadline) halted = true
                emit(result)
            }
        }
        return PollingSource(bounded, PollPolicy(true, 10000, 10000, 75000.0, 1000.0))
    }

    private fun picture(name: String) {
        compose.waitForIdle()
        val image = instrumentation.uiAutomation.takeScreenshot()
        File(context.filesDir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    private suspend fun command(action: ControlCommand) {
        model.dispatch(CommandRequest(action, InputOrigin.DIAGNOSTICS, Instant.now()))
    }

    private suspend fun observe() {
        var started = false
        var selected = false
        var diagnostics = false
        var peakTracks = 0
        val accepted = mutableSetOf<TrackKey>()
        var checked = 0L
        fun captureDiagnostics() {
            compose.onNodeWithText("DIAG").performClick()
            compose.waitForIdle()
            picture("fly-diagnostics")
            compose.onNodeWithText("BACK").performClick()
        }
        var previous = radar.airspace.targets.keys
        var disappeared = 0
        var extrapolation = false
        var trail = false
        val stages = mutableSetOf<TrackState>()
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < 312000 && SystemClock.elapsedRealtime() < deadline) {
            delay(250)
            val stats = model.sourceControls.value.live.providers.firstOrNull { it.enabled }
            if (stats == null) {
                if (started) break
                continue
            }
            started = true
            // The provider publishes its counters before the tracker receives the same snapshot.
            if (stats.successes > checked) delay(700)
            val frame = radar.airspace
            accepted.addAll(frame.targets.keys)
            if (stats.successes != checked) {
                checked = stats.successes
                report.appendText("success=$checked tracked=${frame.targets.size} accepted=${accepted.size}\n")
            }
            peakTracks = maxOf(peakTracks, frame.targets.size)
            disappeared += (previous - frame.targets.keys).size
            previous = frame.targets.keys
            stages.addAll(frame.targets.values.map { it.state })
            trail = trail || frame.history.tracks.values.any { it.size > 1 }
            val time = model.state.value.sourceMotionTime?.invoke()
            extrapolation = extrapolation || frame.targets.values.any {
                val sample = sampleRadarMotion(it, time)
                sample != null && sample.observed != sample.displayed
            }
            if (stats.successes > 0 && !verified.isCompleted) {
                picture("fly-radar")
                val symbols = compose.onAllNodesWithTag("aircraftSymbols").fetchSemanticsNodes().isNotEmpty()
                report.appendText("initialTracks=${frame.targets.size} symbols=$symbols\n")
                if ((stats.count ?: 0) > 0 && frame.targets.isEmpty()) {
                    halted = true
                    captureDiagnostics()
                    report.appendText("stopped: nonempty response with no accepted tracks\n")
                    break
                }
                verified.complete(Unit)
            }
            if (halted || ((stats.count ?: 0) > 0 && frame.targets.isEmpty() && stats.streak == 0)) {
                halted = true
                if (!diagnostics) captureDiagnostics()
                break
            }
            if (!selected && stats.successes >= 2) {
                val key = frame.targets.entries.firstOrNull {
                    it.value.positionObservation != null && it.value.state == TrackState.CURRENT
                }?.key
                if (key != null) {
                    command(ControlCommand.Radar.SelectTrack(key))
                    val range = radar.rangeMeters
                    command(ControlCommand.Radar.ChangeZoom(1))
                    delay(800)
                    report.appendText("follow=${radar.followEnabled} zoom=${radar.rangeMeters < range}\n")
                    command(ControlCommand.Radar.ChangeZoom(-1))
                    selected = true
                }
            }
            if (!diagnostics && stats.successes >= 3) {
                if (frame.targets.isNotEmpty()) picture("fly-radar")
                for (tag in listOf("aircraftSymbols", "aircraftTags", "aircraftVectors", "aircraftTrails")) {
                    report.appendText("$tag=${compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}\n")
                }
                captureDiagnostics()
                diagnostics = true
            }
            if (stats.successes >= 4 && selected && radar.followEnabled) command(ControlCommand.Radar.Recenter)
        }
        report.appendText("peakTracks=$peakTracks accepted=${accepted.size} disappeared=$disappeared stages=$stages trail=$trail extrapolated=$extrapolation\n")
    }

    @Test
    fun authorizedFlyItalyOnly() {
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("flyTrial") != "approved") return
        check(context.packageName == "com.yenot.atm01.liveadaptertest")
        val limit = args.getString("maxRequests")!!.toInt()
        require(limit in 1..31)
        val file = File(context.noBackupFilesDir, "trial-flyitalyadsb")
        val token = try {
            check(file.length() in 1..4096)
            file.readText().trim()
        } finally {
            file.delete()
        }
        check(!file.exists() && token.isNotBlank())
        // Require a fresh host UTC sample. Never adjust device time or observation timestamps.
        val hostSeconds = requireNotNull(args.getString("hostEpochSeconds")?.toLongOrNull())
        check(Instant.now().epochSecond - hostSeconds in -2L..10L) { "Verify emulator UTC before trial" }
        report.writeText("FlyItalyADSB 55.73 37.25 75km limit=$limit\n")
        val repository = DataStoreSettingsRepository(context)
        runBlocking { repository.update { it.copy(observationCenter = ObservationCenter(55.73, 37.25)) } }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                model = ViewModelProvider(activity)[MainScreenViewModel::class.java]
                val credit = TextView(activity).apply {
                    text = Html.fromHtml("""<a href="https://flyitalyadsb.com/">FlyItalyADSB</a> · <a href="https://creativecommons.org/licenses/by-sa/4.0/">CC BY-SA 4.0</a>""", 0)
                    movementMethod = LinkMovementMethod.getInstance()
                    setLinkTextColor(0xff8ed6ac.toInt())
                    setBackgroundColor(0xff101619.toInt())
                    textSize = 11f
                }
                activity.addContentView(credit, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            }
            compose.waitUntil(10000) { radar.navigation.center == ObservationCenter(55.73, 37.25).coordinates }
            val sources = standbyProviders.map { if (it.provider is Provider.FlyItaly) source(token, limit) else it.source() }
            check(sources.count { it.stats.value.enabled } == 1)
            try {
                model.controlSource(SourceAction.StartLive(LivePolling(sources), MutableStateFlow(area)))
                runBlocking { observe() }
            } finally {
                halted = true
                model.controlSource(SourceAction.Stop)
                compose.waitUntil(15000) { model.sourceControls.value.type == null && radar.airspace.targets.isEmpty() }
                val air = known.values.count { it.motion.onGround == false }
                val ground = known.values.count { it.motion.onGround == true }
                report.appendText("stopped=true attempts=$attempts successes=$successes unique=${known.size} peak=$peak air=$air ground=$ground rows=$rows moved=$moved aligned=$aligned/$comparable fields=$fields\n")
            }
        }
    }
}
