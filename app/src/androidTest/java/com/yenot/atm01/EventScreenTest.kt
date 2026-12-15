package com.yenot.atm01

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.lifecycle.ViewModelProvider
import com.yenot.atm01.ui.main.MainScreenViewModel
import com.yenot.atm01.ui.sources.SourceAction
import com.yenot.atm01.core.domain.settings.InstrumentSettings
import com.yenot.atm01.core.domain.simulator.SimulatorScenario
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

class EventScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun click(label: String) {
        ui.waitUntil(10000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(label).performClick()
    }

    private fun capture(name: String) {
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("captures") != "yes") return
        val bitmap = ui.onRoot().captureToImage().asAndroidBitmap()
        ui.activity.cacheDir.resolve("$name.png").outputStream().use {
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun settingsDraftSections() {
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[MainScreenViewModel::class.java] }
        val desk = requireNotNull(vm.events)
        ui.waitUntil(5000) { desk.options.value != null }
        val before = desk.options.value
        click("SETTINGS")
        fun section(name: String) = ui.onNodeWithTag("settings-$name").performScrollTo().performClick()
        section("DATA SOURCES")
        capture("auto")
        section("EVENTS")
        capture("settings")
        section("SOUND")
        ui.onNodeWithText("SIM SOUND",substring = true).performClick()
        section("HISTORY")
        click("3 d")
        section("UNITS")
        click("CANCEL")
        ui.runOnIdle { check(desk.options.value == before) }
    }

    @Test fun replayHistoryCanBePlottedWithoutChangingRadar() {
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[MainScreenViewModel::class.java] }
        val desk = requireNotNull(vm.events)
        ui.runOnIdle { vm.controlSource(SourceAction.StartReplay(com.yenot.atm01.ui.sources.BuiltInRecording.SYNTHETIC_DEMO)) }
        try {
            ui.waitUntil(15000) { vm.state.value.radar.airspace.targets.size == 3 && desk.current.value != null }
            val key = vm.state.value.radar.airspace.targets.entries.single {
                it.value.latestObservation.flight?.callsign == "TEST1"
            }.key
            val session = requireNotNull(desk.current.value).session
            val track = key.kind.name + ":" + key.value
            ui.waitUntil(15000) { runBlocking { desk.points(session,track,Long.MAX_VALUE,60000L).size >= 2 } }
            runBlocking { vm.dispatch(com.yenot.atm01.core.domain.control.CommandRequest(
                com.yenot.atm01.core.domain.control.ControlCommand.Radar.SelectTrack(key),
                com.yenot.atm01.core.domain.control.InputOrigin.TOUCHSCREEN,java.time.Instant.now())) }
            val original = vm.state.value.radar.navigation
            click("HISTORY")
            ui.waitUntil(5000) { ui.onAllNodesWithText("FL052",substring = true).fetchSemanticsNodes().isNotEmpty() }
            click("1 MIN")
            click("PLOT")
            click("RETURN")
            click("CLOSE")
            check(vm.state.value.radar.navigation == original)
        } finally { ui.runOnIdle { vm.controlSource(SourceAction.Stop) } }
    }

    @Test fun denseImpulseSwitch() {
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[MainScreenViewModel::class.java] }
        val repo = ui.activity.instrumentRepository
        val previous = runBlocking { repo.settings.first() }
        val window = ui.activity.window
        try {
            runBlocking { repo.update { it.copy(vectorAnimation = true, radar = InstrumentSettings().radar) } }
            ui.runOnIdle { vm.controlSource(SourceAction.StartSimulator(SimulatorScenario.DENSE_TRAFFIC,100)) }
            ui.waitUntil(15000) { vm.state.value.radar.airspace.targets.size >= 90 }
            for (enabled in listOf(true,false)) {
                runBlocking { repo.update { it.copy(vectorAnimation = enabled) } }
                ui.waitUntil(5000) { vm.settings.value?.vectorAnimation == enabled }
                ui.waitUntil(10000) {
                    ui.onAllNodesWithTag("aircraftVectors",useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }
                val frames = java.util.concurrent.ConcurrentLinkedQueue<Long>()
                val listener = android.view.ViewTreeObserver.OnDrawListener { frames.add(System.nanoTime()) }
                ui.runOnUiThread { window.decorView.viewTreeObserver.addOnDrawListener(listener) }
                val startCpu = android.os.Process.getElapsedCpuTime()
                val start = android.os.SystemClock.elapsedRealtime()
                try {
                    ui.waitUntil(10000) { android.os.SystemClock.elapsedRealtime() - start >= 2500 }
                } finally {
                    ui.runOnUiThread { window.decorView.viewTreeObserver.removeOnDrawListener(listener) }
                }
                val wall = android.os.SystemClock.elapsedRealtime() - start
                val cpu = android.os.Process.getElapsedCpuTime() - startCpu
                val sorted = frames.toList().zipWithNext { a,b -> b-a }.sorted()
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendStatus(0,android.os.Bundle().apply {
                    putString("pulse","enabled=$enabled wallMs=$wall cpuMs=$cpu samples=${sorted.size} medianNs=${sorted.getOrNull(sorted.size/2)}")
                })
                capture("dense-$enabled")
            }
        } finally {
            ui.runOnIdle { vm.controlSource(SourceAction.Stop) }
            runBlocking { repo.update { previous } }
        }
    }

    @Test fun simulatorToCardAndHistory() {
        click("DIAG")
        click("SCENARIO · NORMAL")
        click("EMERGENCY")
        click("START SIMULATOR")
        click("BACK")
        ui.waitUntil(20000) { ui.onAllNodesWithText("EVENTS · 7500",substring=true).fetchSemanticsNodes().isNotEmpty() }
        capture("alarm")
        ui.onNodeWithText("EVENTS · 7500",substring=true).performClick()
        ui.onNodeWithText("GLOBAL EMERGENCY · UNAVAILABLE",substring=true).assertExists()
        click("· EMERGENCY")
        ui.waitUntil(10000) { ui.onAllNodesWithText("EMERGENCY   7500",substring=true).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText("EMERGENCY   7500",substring=true)[0].performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("HISTORY ·",substring=true).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(5000) { ui.onAllNodesWithText("BARO ",substring=true).fetchSemanticsNodes().size >= 2 }
        capture("events")
        ui.onNodeWithText("PLOT").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("RETURN").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("RETURN").assertIsDisplayed()
        val instrument = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("captures") == "yes") {
            ui.waitForIdle()
            ui.activity.cacheDir.resolve("history.png").outputStream().use {
                instrument.uiAutomation.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            }
        }
        click("RETURN")
        click("SELECT + FOLLOW")
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[MainScreenViewModel::class.java] }
        ui.waitUntil(5000) { vm.state.value.radar.followEnabled && vm.state.value.radar.selectedTrackKey != null }
        ui.waitUntil(5000) { vm.state.value.radar.navigation.center != vm.state.value.radar.navigation.reference }
        click("STOP FOLLOW")
        ui.waitUntil(5000) { !vm.state.value.radar.followEnabled }
        capture("card")
        click("FOLLOW")
        ui.waitUntil(5000) { vm.state.value.radar.followEnabled && vm.state.value.radar.navigation.center != vm.state.value.radar.navigation.reference }
        capture("follow")
        click("WATCHLIST")
        val desk = requireNotNull(vm.events)
        val before = requireNotNull(desk.options.value)
        try {
            ui.onNodeWithText("SAVE RULE").assertIsEnabled().performClick()
            ui.waitUntil(5000) { desk.options.value?.rules?.size == before.rules.size + 1 }
            click("DISABLE")
            click("ENABLE")
            click("EDIT")
            click("CANCEL")
            click("DELETE")
            ui.waitUntil(5000) { desk.options.value == before }
        } finally {
            if (desk.options.value != before) runBlocking { check(desk.save(before)) }
        }
        click("SPECIAL")
        ui.onNodeWithText("Factory · 10 families · Mictronics · ODC-By 1.0").assertExists()
        capture("special")
        click("CLOSE")
        ui.onNodeWithContentDescription("Clear aircraft selection").performClick()
        ui.waitUntil(5000) { !vm.state.value.radar.followEnabled && vm.state.value.radar.selectedTrackKey == null }
        click("DIAG")
        click("STOP")
        click("BACK")
    }
}
