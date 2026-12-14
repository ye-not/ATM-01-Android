package com.yenot.atm01

import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.data.AirCatalog
import com.yenot.atm01.ui.main.MainScreenViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AirCatalogTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val vko = GeoPoint(55.591499,37.261501)

    @Test fun rejectsBadRunwaysWithoutDroppingCards() {
        val data = AirCatalog(context)
        fun card(code: String) = data.card(data.search(code).first { it.ident == code }.id)!!
        for (code in listOf("US-10378", "IN-0065", "WAJI", "YKDD")) {
            val strip = card(code).strips.single()
            assertNotNull(strip.lengthM)
            assertNull(strip.start)
            assertNull(strip.end)
        }
        assertTrue(card("LFQL").strips.all { it.lengthM == null && it.widthM == null })
        assertEquals(1, card("MT40").strips.count { it.widthM != null })
        assertTrue(card("VILD").radio.none { it.endsWith(" 0.0 MHz") })
        assertEquals(listOf(null, null, 391.0), listOf(-91209L,-91210L,-91211L).map { data.card(it)!!.site.frequencyKHz })
        for ((code, count) in mapOf("UUWW" to 2, "UUEE" to 3, "UUDD" to 3, "EGLL" to 2))
            assertEquals(count, card(code).strips.count { it.start != null && it.end != null })
    }

    @Test fun offlineCatalog() = runBlocking {
        val data = AirCatalog(context)
        for (code in listOf("UUWW","UUEE","UUDD","EGLL","RU-0231")) {
            val site = data.search(code.lowercase()).first()
            assertEquals(code,site.ident)
            val card = data.card(site.id)!!
            if (code=="RU-0231") {
                assertNull(site.iata)
                assertNull(site.icao)
            } else assertTrue(card.strips.isNotEmpty())
        }
        val site = data.search("vKo").first()
        assertEquals(vko,site.point)
        assertTrue(data.search("Vnuko").any { it.id==site.id })
        assertTrue(data.search("MoScow").isNotEmpty())
        assertEquals(30,data.search("Russia").size)
        assertEquals("UUWW",data.nearest(vko).first().ident)
        val card = data.card(site.id)!!
        assertEquals(2,card.strips.count { it.start!=null && it.end!=null })
        assertTrue(card.radio.isNotEmpty())
        val chart = data.chart(RadarGeometry(vko,900.0,480.0,18520.0))
        assertTrue(chart.any { it.strips.size==2 })
        assertTrue(chart.any { it.site.kind=="NDB" && it.site.frequencyKHz!=null })
    }

    @Test fun chartCardSearchAndReference() {
        val intent = Intent(context,RadarTestActivity::class.java).putExtra("scenario","vko").putExtra("rangeNm",10)
        ActivityScenario.launch<RadarTestActivity>(intent).use { activity ->
            lateinit var model: MainScreenViewModel
            activity.onActivity { model = ViewModelProvider(it)[MainScreenViewModel::class.java] }
            fun radar() = model.state.value.radar
            fun waitTag(tag:String) = ui.waitUntil(15000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            fun press(desc:String) = ui.onNodeWithContentDescription(desc).performClick()
            waitTag("radarViewport")
            fun search(code:String) {
                press("Open places")
                waitTag("airportSearch")
                ui.onNodeWithTag("airportSearch").performTextInput(code)
                waitTag("site-$code")
                ui.onNodeWithTag("site-$code").performClick()
                waitTag("runwayDiagram")
            }
            search("UUWW")
            press("Set site reference")
            ui.waitUntil(15000) { radar().navigation.center == vko && radar().rangeMeters == 18520.0 }
            repeat(3) { press("Cycle map profile") }
            waitTag("airChart")
            waitTag("radarMapLayer")
            val scope = ui.onNodeWithTag("radarViewport")
            scope.performTouchInput { click(center) }
            ui.waitUntil(5000) { radar().openSite != null }
            waitTag("runwayDiagram")
            assertEquals(26401L,radar().openSite)
            press("Close places")
            val size = scope.fetchSemanticsNode().size
            val point = RadarGeometry(vko,size.width.toDouble(),size.height.toDouble(),18520.0)
                .toScreen(GeoPoint(55.57500076293945,37.18669891357422))!!
            scope.performTouchInput { click(Offset(point.xPixels.toFloat(),point.yPixels.toFloat())) }
            ui.waitUntil(5000) { (radar().openSite ?: 0)<0 }
            press("Close places")
            search("UUEE")
            press("Center on site")
            ui.waitUntil(5000) { radar().navigation.center != vko }
            assertEquals(vko,radar().navigation.reference)
            search("UUDD")
            press("Set site reference")
            val pointDme = AirCatalog(context).search("UUDD").first().point
            ui.waitUntil(5000) { radar().navigation.reference == pointDme }
            assertEquals(pointDme, radar().navigation.center)
        }
    }
}
