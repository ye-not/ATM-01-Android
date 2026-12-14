package com.yenot.atm01

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.first
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.control.*
import com.yenot.atm01.core.domain.control.ControlCommand.Radar
import com.yenot.atm01.core.domain.control.ControlCommand.Radar.Place
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.simulator.SimulatorScenario
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.data.*
import com.yenot.atm01.ui.main.MainScreenViewModel
import com.yenot.atm01.ui.sources.*
import java.time.Instant
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PlacesTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val point = GeoPoint(55.636,37.324)
    private val vko = GeoPoint(55.591499,37.261501)

    @Test fun locationOutcomes() = runBlocking {
        if (context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_DENIED &&
            context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_DENIED) {
            assertEquals("PERMISSION DENIED",DeviceLocation(context).locate().status)
        }
        var problem: String? = "PERMISSION DENIED"
        var attempts = 0
        val input = object: LocationInput {
            override fun problem() = problem
            override fun last() = Home(point, HomeKind.LAST)
            override suspend fun single(): Home { attempts++; awaitCancellation() }
        }
        assertNull(input.locate().home)
        problem = "LOCATION DISABLED"
        assertEquals(Home(point,HomeKind.LAST),input.locate().home)
        problem = "NO PROVIDER"
        assertEquals("NO PROVIDER",input.locate().status)
        assertEquals(0,attempts)
        problem = null
        assertEquals("LOCATION TIMEOUT",input.locate(150).status)
        assertEquals(1,attempts)
    }

    private fun send(vm: MainScreenViewModel, command: Radar) = runBlocking {
        val result = vm.dispatch(CommandRequest(command, InputOrigin.TOUCHSCREEN, Instant.now()))
        assertEquals(CommandResult.Executed,result)
    }

    @Test fun olderLastCannotReplacePersistedMeasurement() = runBlocking {
        val book = PlaceBook.at(context.cacheDir.resolve("ordered-home.preferences_pb"))
        val saved = Home(point, HomeKind.CURRENT, 9000L, 8000000L, 4)
        book.save(SavedPlaces(saved, auto = true))
        val input = object : LocationInput {
            override fun problem() = "LOCATION DISABLED"
            override fun last() = Home(vko, HomeKind.LAST, 9500L, 7000000L, 4)
            override suspend fun single(): Home? = error("No active request expected")
            override fun now() = FixTime(10000L, 9000000L, 4)
        }
        val model = withContext(Dispatchers.Main) {
            MainScreenViewModel(com.yenot.atm01.ui.main.MainScreenState(), book = book, locator = input)
        }
        try {
            withTimeout(5000) { model.state.first { it.radar.homeStatus == "PREVIOUS HOME RETAINED" } }
            assertEquals(point, model.state.value.radar.navigation.home)
            assertEquals(saved.copy(kind = HomeKind.LAST), book.load().home)
        } finally { model.viewModelScope.cancel() }
    }

    @Test fun manualHomeWinsAgainstLateAuto() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val completed = CompletableDeferred<Unit>()
        val input = object : LocationInput {
            override fun problem(): String? = null
            override fun last(): Home? = null
            override suspend fun single(): Home = withContext(NonCancellable) {
                started.complete(Unit)
                release.await()
                completed.complete(Unit)
                Home(vko, HomeKind.CURRENT, System.currentTimeMillis())
            }
        }
        val book = PlaceBook.at(context.cacheDir.resolve("late-auto.preferences_pb"))
        book.save(SavedPlaces())
        val model = withContext(Dispatchers.Main) {
            MainScreenViewModel(com.yenot.atm01.ui.main.MainScreenState(), book = book, locator = input)
        }
        try {
            withTimeout(5000) {
                model.state.first { it.radar.places != null }
                val ref = model.state.value.radar.navigation.reference
                send(model, Place.Locate)
                started.await()
                send(model, Place.ManualHome(point))
                release.complete(Unit)
                completed.await()
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                assertEquals(Home(point, HomeKind.MANUAL), book.load().home)
                assertFalse(book.load().auto)
                assertEquals(ref, model.state.value.radar.navigation.reference)
                assertEquals(point, model.state.value.radar.navigation.home)
            }
        } finally {
            release.complete(Unit)
            model.viewModelScope.cancel()
        }
    }

    @Test fun manualHomeAndFollow() {
        val intent = Intent(context,RadarTestActivity::class.java).putExtra("scenario","map").putExtra("placeBook",true)
        ActivityScenario.launch<RadarTestActivity>(intent).use { activity ->
            lateinit var vm: MainScreenViewModel
            activity.onActivity { vm = ViewModelProvider(it)[MainScreenViewModel::class.java] }
            fun radar() = vm.state.value.radar
            ui.waitUntil(10000) { radar().places!=null && radar().airspace.targets.size==4 }
            val key = radar().airspace.targets.keys.first()
            send(vm,Radar.SelectTrack(key))
            assertFalse(radar().followEnabled)
            send(vm,Radar.ToggleFollow)
            ui.waitUntil(5000) { radar().navigation.center == radar().selectedAircraft?.position?.coordinates }
            val center = radar().navigation.center
            val ref = radar().navigation.reference
            val range = radar().rangeMeters
            for (name in listOf("ATC","GEO","NAV","OFF")) {
                send(vm,Radar.CycleMap)
                ui.waitUntil(5000) { radar().mapProfile.name == name }
                assertEquals(center,radar().navigation.center)
                assertEquals(range,radar().rangeMeters,0.0)
                assertEquals(key,radar().selectedTrackKey)
                assertTrue(radar().followEnabled)
            }
            send(vm,Place.Open(26401L))
            assertTrue(radar().followEnabled)
            assertEquals(key,radar().selectedTrackKey)
            send(vm,Place.ManualHome(point))
            assertEquals(ref,radar().navigation.reference)
            assertEquals(point,radar().navigation.home)
            send(vm,Place.Reference(vko))
            assertTrue(radar().followEnabled)
            assertEquals(center,radar().navigation.center)
            assertEquals(key,radar().selectedTrackKey)
            send(vm,Radar.Recenter)
            assertFalse(radar().followEnabled)
            assertEquals(vko,radar().navigation.center)
            assertEquals(key,radar().selectedTrackKey)
        }
    }

    @Test fun settingsApplyAndCancel() {
        val intent = Intent(context,RadarTestActivity::class.java).putExtra("scenario","night")
        ActivityScenario.launch<RadarTestActivity>(intent).use { activity ->
            lateinit var vm: MainScreenViewModel
            activity.onActivity { vm = ViewModelProvider(it)[MainScreenViewModel::class.java] }
            ui.waitUntil(10000) { vm.settingsAvailable.value && vm.state.value.radar.places != null }
            val ref = vm.state.value.radar.navigation.reference
            val old = vm.settings.value!!.cacheMiB
            val next = if (old == 256) 512 else 256
            val key = com.yenot.atm01.core.domain.maps.TileKey("test","v1",
                com.yenot.atm01.core.domain.maps.XyzTile(1,0,0))
            val file = java.io.File.createTempFile("settings",".db",context.cacheDir)
            try {
                com.yenot.atm01.data.maps.MapTileCache(file).use { cache ->
                    cache.write(key,byteArrayOf(1),Long.MAX_VALUE)
                    fun text(label:String) = ui.onNodeWithText(label).performClick()
                    fun edit() {
                        text("SETTINGS")
                        text("MAPS")
                        ui.onNodeWithContentDescription("Tile cache: $old MiB").performClick()
                        text("$next MiB")
                        text("CLEAR CACHE")
                        text("CONFIRM CLEAR")
                        activity.onActivity { vm.clearTiles = cache::clear }
                    }
                    edit()
                    text("CANCEL")
                    assertEquals(old,vm.settings.value!!.cacheMiB)
                    assertTrue(cache.usage()>0)
                    edit()
                    text("LOCATION")
                    text("MANUAL")
                    ui.onNodeWithText("HOME latitude").performTextReplacement("55.636")
                    ui.onNodeWithText("HOME longitude").performTextReplacement("37.324")
                    text("APPLY")
                    ui.waitUntil(10000) { vm.editor.value==null && vm.settings.value!!.cacheMiB==next }
                    assertEquals(0L,cache.usage())
                    assertEquals(ref,vm.state.value.radar.navigation.reference)
                    assertEquals(point,vm.state.value.radar.navigation.home)
                    assertTrue(context.assets.list("night")!!.none { it.startsWith("vko.") })
                    assertTrue(AirCatalog(context).search("EGLL").isNotEmpty())
                }
            } finally { android.database.sqlite.SQLiteDatabase.deleteDatabase(file) }
        }
    }

    @Test fun persistenceAndSimulator() {
        val intent = Intent(context,RadarTestActivity::class.java).putExtra("scenario","night")
        ActivityScenario.launch<RadarTestActivity>(intent).use { activity ->
            lateinit var vm: MainScreenViewModel
            fun restore() {
                activity.onActivity { vm = ViewModelProvider(it)[MainScreenViewModel::class.java] }
                ui.waitUntil(10000) { vm.state.value.radar.places!=null && vm.settingsAvailable.value }
            }
            restore()
            fun radar() = vm.state.value.radar
            fun book() = radar().places!!
            // Keyboard dismissal can move the dialog between pointer down and up.
            fun press(desc:String) = ui.onNodeWithContentDescription(desc).assertIsEnabled()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            fun waitTag(tag:String) = ui.waitUntil(20000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            book().list.forEach { send(vm,Place.Delete(it.key)) }
            val ref = radar().navigation.reference
            send(vm,Place.Locate)
            ui.waitUntil(5000) { book().home?.kind == HomeKind.CURRENT }
            assertEquals(point,radar().navigation.home)
            assertEquals(ref,radar().navigation.reference)
            press("Open places")
            waitTag("airportSearch")
            ui.onNodeWithTag("airportSearch").performTextInput("UUWW")
            waitTag("site-UUWW")
            ui.onNodeWithTag("site-UUWW").performClick()
            waitTag("runwayDiagram")
            ui.onNodeWithContentDescription("Favorite site").assertIsDisplayed().performTouchInput { click() }
            ui.waitUntil(5000) { book().list.size==1 }
            press("Set site reference")
            ui.waitUntil(5000) { radar().navigation.reference==vko && radar().openSite==null }
            send(vm,Place.Add("Test",point))
            val key=book().list.last().key
            send(vm,Place.Rename(key,"West field"))
            send(vm,Place.Move(key,-1))
            assertEquals("West field",book().list.first().name)
            press("Open places")
            press("FAVORITES")
            ui.onNodeWithTag("NAME").performTextInput("Delete")
            press("Save favorite")
            ui.waitUntil(5000) { book().list.size==3 }
            assertEquals(radar().navigation.center,book().list.last().point)
            ui.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("West field"))).performScrollToIndex(2)
            press("Delete Delete")
            ui.waitUntil(5000) { book().list.size==2 }
            press("Close places")
            assertEquals(2,book().list.size)
            activity.recreate()
            restore()
            assertEquals(vko,radar().navigation.reference)
            assertEquals("West field",book().list.first().name)
            repeat(3) {
                if (radar().mapProfile.name == "GEO") return@repeat
                val previous = radar().mapProfile
                press("Cycle map profile")
                ui.waitUntil(5000) { radar().mapProfile != previous }
            }
            assertEquals("GEO",radar().mapProfile.name)
            waitTag("radarMapLayer")
            waitTag("homeMark")
            activity.onActivity { vm.controlSource(SourceAction.StartSimulator(SimulatorScenario.NORMAL,6)) }
            ui.waitUntil(15000) { radar().airspace.targets.isNotEmpty() }
            waitTag("aircraftSymbols")
            press("Open places")
            press("FAVORITES")
            ui.onNodeWithText("West field").performClick()
            ui.waitUntil(5000) { radar().navigation.reference==point }
            send(vm,Place.Reference(vko))
            activity.onActivity { vm.controlSource(SourceAction.StartReplay(BuiltInRecording.SYNTHETIC_DEMO)) }
            ui.waitUntil(10000) { vm.sourceControls.value.type == DataSourceType.REPLAY }
            activity.onActivity { vm.controlSource(SourceAction.Stop) }
            ui.waitUntil(5000) { radar().airspace.targets.isEmpty() }
        }
    }
}
