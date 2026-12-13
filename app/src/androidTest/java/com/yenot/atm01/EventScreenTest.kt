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
        click("SELECT + FOLLOW")
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[MainScreenViewModel::class.java] }
        ui.waitUntil(5000) { vm.state.value.radar.followEnabled && vm.state.value.radar.selectedTrackKey != null }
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
        ui.onNodeWithText("Ил-76",substring=true).assertExists()
        capture("special")
        click("CLOSE")
        click("DIAG")
        click("STOP")
        click("BACK")
    }
}
