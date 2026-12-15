package com.yenot.atm01.ui.main

import com.yenot.atm01.ui.settings.editCoordinate

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yenot.atm01.core.designsystem.theme.AtmColors
import com.yenot.atm01.core.domain.control.ControlCommand.Radar.Place
import com.yenot.atm01.core.domain.geo.SphericalGeodesy
import com.yenot.atm01.core.domain.maps.MapProfile
import com.yenot.atm01.core.domain.radar.RadarGeometry
import com.yenot.atm01.core.model.GeoPoint
import com.yenot.atm01.data.*
import java.util.Locale
import kotlinx.coroutines.*

internal data class ChartMark(val site: Site, val at: Offset, val paths: List<Pair<Offset, Offset>>)
private fun RadarGeometry.offset(point: GeoPoint) = toScreen(point)?.let { Offset(it.xPixels.toFloat(),it.yPixels.toFloat()) }
private fun RadarGeometry.paths(strips: List<Strip>) = strips.mapNotNull {
    val a = it.start?.let(::offset) ?: return@mapNotNull null
    val b = it.end?.let(::offset) ?: return@mapNotNull null
    a to b
}

@Composable
internal fun rememberChart(g: RadarGeometry?, profile: MapProfile, airports: Boolean): List<ChartMark> {
    if (g == null || profile != MapProfile.NAV && (profile != MapProfile.GEO || !airports)) return emptyList()
    val ctx = LocalContext.current
    var marks by remember(g,profile,airports) { mutableStateOf(emptyList<ChartMark>()) }
    LaunchedEffect(g,profile,airports) {
        try {
            marks = withContext(Dispatchers.IO) {
                AirCatalog(ctx).chart(g).mapNotNull { item ->
                    if (if (item.site.beacon) profile != MapProfile.NAV else !airports) return@mapNotNull null
                    g.offset(item.site.point)?.let { ChartMark(item.site,it,g.paths(item.strips.filter { it.closed != true })) }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { marks = emptyList() }
    }
    return marks
}

@Composable
internal fun AirChart(marks: List<ChartMark>, modifier: Modifier) {
    if (marks.isEmpty()) return
    val pen = remember { android.graphics.Paint(1) }
    Canvas(modifier.testTag("airChart")) {
        val labels = mutableListOf<Offset>()
        pen.textSize = 12.dp.toPx()
        // The closest airport gets the last draw pass over nearby NAV beacons.
        val focus = marks.firstOrNull { !it.site.beacon && (it.at - center).getDistance() <= 7.5.dp.toPx() }
        focus?.let { labels.add(it.at) }
        for (index in 0..marks.size) {
            val mark = if (index == marks.size) focus ?: break else marks[index]
            if (index < marks.size && mark === focus) continue
            val (site,p,paths) = mark
            val r = if (site.beacon) 5.dp.toPx() else 7.5.dp.toPx()
            val color = if (site.beacon) Color(0xFF92ACDE) else Color(0xFF80AFC9)
            val axis = paths.maxByOrNull { (it.second-it.first).getDistance() }?.let { it.second-it.first }
            if (axis != null && axis.getDistance() > 2*r) {
                for ((a,b) in paths) drawLine(color,a,b,3.dp.toPx())
            } else {
                if (!site.beacon) drawCircle(Color(0xFF10202B),r,p)
                drawCircle(color,r,p,style = Stroke(1.3.dp.toPx()))
                if (!site.beacon) {
                    if (axis != null && axis.getDistance() > 0f) {
                        val v = axis * (r * .76f / axis.getDistance())
                        drawLine(color,p-v,p+v,2.dp.toPx())
                    } else drawCircle(color,1.5.dp.toPx(),p)
                } else if (site.kind.startsWith("NDB")) drawCircle(color,2f,p)
                else drawRect(color,p-Offset(r,r),androidx.compose.ui.geometry.Size(r*2,r*2),style=Stroke(1f))
            }
            if (mark !== focus && (labels.size >= 18 || labels.any { kotlin.math.abs(it.x-p.x)<82.dp.toPx() &&
                    kotlin.math.abs(it.y-p.y)<17.dp.toPx() })) continue
            labels.add(p)
            pen.color = if (site.beacon) 0xff92acde.toInt() else 0xff80afc9.toInt()
            val label = if (site.beacon) "${site.ident} ${site.kind}" else site.code
            val centered = mark === focus
            val x = p.x + (if (centered) 13.dp else 8.dp).toPx()
            val y = p.y - 6.dp.toPx()
            if (centered) {
                val pad = 2.dp.toPx()
                drawRect(Color(0xFF10202B), Offset(x - pad, y + pen.ascent() - pad),
                    androidx.compose.ui.geometry.Size(pen.measureText(label) + 2 * pad, pen.descent() - pen.ascent() + 2 * pad))
            }
            drawContext.canvas.nativeCanvas.drawText(label,x,y,pen)
        }
    }
}

@Composable
internal fun PlacesDialog(state: RadarUiState, send: (Place) -> Unit) {
    val ctx = LocalContext.current
    val catalog = remember { AirCatalog(ctx) }
    val id = state.openSite ?: return
    var tab by remember { mutableStateOf("AIRPORTS") }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<Site>()) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var status by remember(id,query) { mutableStateOf("LOADING…") }
    val center = remember(id) { state.navigation.center }
    LaunchedEffect(id, query, tab) {
        if (id==0L && tab!="AIRPORTS") return@LaunchedEffect
        try {
            if (id == 0L) {
                results = emptyList()
                if (query.isNotBlank()) delay(160)
                results = withContext(Dispatchers.IO) {
                    if (query.isBlank()) catalog.nearest(center) else catalog.search(query)
                }
                status = if (results.isEmpty()) "NO RESULTS" else ""
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { status = "CATALOG UNAVAILABLE" }
    }
    val close = { send(Place.Open(null)) }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(.77f).fillMaxHeight(.85f).background(AtmColors.Panel)
            .border(1.dp,AtmColors.Border).padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (id==0L) "PLACES" else if (id<0) "NAVAID" else "AIRPORT",
                    Modifier.weight(1f), color=AtmColors.Primary, fontSize=20.sp)
                Text("OurAirports  ·  OFFLINE",color=AtmColors.TextSecondary)

                RadarZoomButton("CLOSE","Close places",true,close)
            }
            if (id==0L && state.places != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    for (title in listOf("AIRPORTS","HOME / COORDS","FAVORITES")) {
                        RadarZoomButton(if (title == tab) "• $title" else title, title, true) { keyboard?.hide(); tab = title }
                    }
                    if (state.needsReference) Text("   SET REF  ·  VKO DEFAULT",color=AtmColors.Caution)
                }
                if (tab != "AIRPORTS") {
                    if (tab == "HOME / COORDS") Column(Modifier.verticalScroll(rememberScrollState())) {
                        PersonalPlaces(state,tab,send)
                    } else PersonalPlaces(state,tab,send)
                    return@Column
                }
            }
            if (id==0L) {
                OutlinedTextField(query,{ query=it },Modifier.fillMaxWidth().testTag("airportSearch"),
                    singleLine=true,label={ Text("ICAO / IATA / NAME / CITY / COUNTRY") },
                    colors=OutlinedTextFieldDefaults.colors(focusedTextColor=AtmColors.Primary,
                        unfocusedTextColor=AtmColors.Primary,focusedLabelColor=AtmColors.Primary,
                        unfocusedLabelColor=AtmColors.TextSecondary))
                if (query.isBlank()) Text("NEAREST TO CENTER",color=AtmColors.TextSecondary)
            }
            if (status.isNotEmpty()) Text(status,color=AtmColors.TextSecondary)
            if (id==0L) LazyColumn(Modifier.weight(1f)) {
                items(results,key={it.id}) { site ->
                    Row(Modifier.fillMaxWidth().testTag("site-${site.ident}").clickable { keyboard?.hide(); send(Place.Open(site.id)) }
                        .padding(vertical=11.dp)) {
                        Text(listOfNotNull(site.icao ?: site.ident,site.iata).joinToString(" / "),
                            Modifier.width(150.dp),color=AtmColors.Primary)
                        Text(site.name,Modifier.weight(1f),color=AtmColors.TextPrimary)
                        Text(listOfNotNull(site.city,site.country).joinToString(", "),Modifier.width(240.dp),
                            color=AtmColors.TextSecondary)
                    }
                    HorizontalDivider(color=AtmColors.Border)
                }
            }
        }
    }
}

@Composable
internal fun SitePanel(state: RadarUiState, modifier: Modifier, send: (Place) -> Unit) {
    val context = LocalContext.current
    val id = state.openSite ?: return
    val close = { send(Place.Open(null)) }
    androidx.activity.compose.BackHandler(onBack = close)
    var cardData by remember(id) { mutableStateOf<SiteCard?>(null) }
    var message by remember(id) { mutableStateOf("LOADING…") }
    LaunchedEffect(id) {
        try {
            cardData = withContext(Dispatchers.IO) { AirCatalog(context).card(id) }
            message = "NOT FOUND"
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = "CATALOG UNAVAILABLE" }
    }
    Column(modifier.background(AtmColors.Panel).border(1.dp, AtmColors.Border).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (id < 0) "NAVAID" else "AIRPORT", Modifier.weight(1f), color=AtmColors.Primary)
            RadarZoomButton("PLACES","Back to places",true) { send(Place.Open()) }
            RadarZoomButton(if (state.selectedTrackKey == null) "CLOSE" else "CLOSE · ACFT","Close places",true,close)
        }
        val card = cardData
        if (card == null) Text(message, color=AtmColors.TextSecondary)
        else {
            val site = card.site
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(key(id) { rememberScrollState() }),
                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(listOfNotNull(site.icao ?: site.ident,site.iata,site.name).joinToString("  ·  "),
                    color=AtmColors.Primary,fontSize=20.sp)
                Text(listOfNotNull(site.city,site.region,site.country,site.kind).joinToString("  /  "),
                    color=AtmColors.TextPrimary)
                Text(String.format(Locale.US,"%.6f   %.6f",site.point.latitudeDegrees,site.point.longitudeDegrees)+
                    (site.elevationM?.let { "   ELEV ${kotlin.math.round(it / 0.3048).toInt()} FT" } ?: ""),
                    color=AtmColors.TextSecondary)
                if (site.beacon) Text(listOfNotNull(site.frequencyKHz?.let { "$it kHz" },
                    site.dmeKHz?.let { "DME $it kHz" },site.channel).joinToString(" · "),color=AtmColors.Primary)
                if (card.strips.any { it.start != null && it.end != null })
                    RunwayDiagram(card,Modifier.fillMaxWidth().height(162.dp))
                for (r in card.strips) {
                    fun metres(v: Double?) = v?.let { kotlin.math.round(it).toInt().toString() } ?: "—"
                    Text("RWY ${r.ends}    ${metres(r.lengthM)} × ${metres(r.widthM)} m    ${r.surface.orEmpty()}" +
                        (if (r.closed == true) " CLOSED" else ""), color=AtmColors.Primary)
                    if (r.displacedM.first != null || r.displacedM.second != null)
                        Text("DISPLACED  ${metres(r.displacedM.first)} / ${metres(r.displacedM.second)} m",
                            color=AtmColors.TextSecondary)
                }
                card.radio.forEach { Text(it,color=AtmColors.TextPrimary) }
                Text("OurAirports  ·  OFFLINE", color=AtmColors.TextSecondary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                RadarZoomButton("CENTER","Center on site",true) { send(Place.Center(site.point)) }
                RadarZoomButton("SET REF","Set site reference",true) { send(Place.Reference(site.point)) }
                if (state.places != null) {
                    val saved = state.places.list.any { it.site == site.id }
                    RadarZoomButton(if (saved) "SAVED" else "FAVORITE","Favorite site",!saved) {
                        send(Place.Add("${site.code} · ${site.name}",site.point,site.id))
                    }
                }
            }
        }
    }
}

@Composable
private fun RunwayDiagram(card: SiteCard,modifier: Modifier) {
    val point = card.site.point
    val range = card.strips.flatMap { listOfNotNull(it.start,it.end) }
        .maxOf { SphericalGeodesy.inverse(point,it).distanceMeters }.coerceAtLeast(1.0)*1.3
    val pen = remember { android.graphics.Paint(1).apply { color=0xffa5ddc1.toInt() } }
    Canvas(modifier.background(AtmColors.RadarBackground).testTag("runwayDiagram")) {
        val geometry = RadarGeometry(point,size.width.toDouble(),size.height.toDouble(),range)
        pen.textSize = 13.dp.toPx()
        card.strips.forEach { r ->
            val a = r.start?.let { geometry.offset(it) } ?: return@forEach
            val b = r.end?.let { geometry.offset(it) } ?: return@forEach
            drawLine(if (r.closed==true) Color.Gray else AtmColors.Primary,a,b,5.dp.toPx())
            drawContext.canvas.nativeCanvas.drawText(r.ends.substringBefore(" / "),a.x+5,a.y,pen)
            drawContext.canvas.nativeCanvas.drawText(r.ends.substringAfter(" / "),b.x+5,b.y,pen)
        }
    }
}

@Composable
internal fun HomeMark(home: Home?, geometry: RadarGeometry, chart: List<ChartMark>, modifier: Modifier) {
    if (home == null || !geometry.isVisible(home.point)) return
    val p = geometry.offset(home.point) ?: return
    Canvas(modifier.testTag("homeMark")) {
        val color = when (home.kind) {
            HomeKind.CURRENT -> Color(0xFF48ACFF)
            HomeKind.LAST -> Color(0xFF58799A)
            HomeKind.MANUAL -> Color(0xFF5CDBE6)
        }
        // Preserve the runway axis and keep HOME visible as an outer ring.
        if (chart.any { !it.site.beacon && (it.at - p).getDistance() < 16.dp.toPx() }) {
            drawCircle(color, 11.dp.toPx(), p, style = Stroke(1.5.dp.toPx()))
            return@Canvas
        }
        drawCircle(Color(0xFF0B1C2B), 8.dp.toPx(), p)
        drawCircle(color,7.dp.toPx(),p,style=Stroke(2.dp.toPx()))
        if (home.kind == HomeKind.MANUAL) drawLine(color,p-Offset(4f,0f),p+Offset(4f,0f),2f)
        else drawCircle(color,3.dp.toPx(),p)
    }
}

private fun GeoPoint.display() = String.format(Locale.US,"%.5f, %.5f",latitudeDegrees,longitudeDegrees)

@Composable
private fun PlaceField(title: String, text: String, modifier: Modifier, update: (String) -> Unit) {
    OutlinedTextField(text,update,modifier.testTag(title),singleLine=true,label={ Text(title) },
        colors=OutlinedTextFieldDefaults.colors(focusedTextColor=AtmColors.Primary,
            unfocusedTextColor=AtmColors.Primary,focusedLabelColor=AtmColors.Primary,
            unfocusedLabelColor=AtmColors.TextSecondary))
}

@Composable
private fun PersonalPlaces(state: RadarUiState, tab: String, send: (Place) -> Unit) {
    val book = state.places ?: return
    val center = state.navigation.center
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        send(Place.Locate)
    }
    var name by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<String?>(null) }
    var latitude by remember { mutableStateOf(center.latitudeDegrees.editCoordinate()) }
    var longitude by remember { mutableStateOf(center.longitudeDegrees.editCoordinate()) }
    val point = runCatching { GeoPoint(latitude.replace(',','.').toDouble(),longitude.replace(',','.').toDouble()) }.getOrNull()
    val home = book.home
    val manual = tab == "HOME / COORDS"
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("HOME  ·  ${home?.kind ?: "UNKNOWN"}   ${home?.point?.display().orEmpty()}",
            Modifier.weight(1f),color=AtmColors.Primary)
        Text(state.homeStatus,color=AtmColors.TextSecondary)
        if (manual) RadarZoomButton(if (book.auto) "REFRESH" else "AUTO","Update HOME",true) {
            if (ctx.checkSelfPermission(ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED) send(Place.Locate)
            else launcher.launch(arrayOf(ACCESS_FINE_LOCATION,ACCESS_COARSE_LOCATION))
        }
        if (home!=null) RadarZoomButton("USE HOME","Use home reference",true) { send(Place.Reference(home.point)) }
    }
    if (manual) {
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            PlaceField("LATITUDE",latitude,Modifier.weight(1f)) { latitude=it }
            PlaceField("LONGITUDE",longitude,Modifier.weight(1f)) { longitude=it }
        }
        if (point==null) Text("INVALID COORDINATES",color=AtmColors.Caution)
        Row {
            RadarZoomButton("MANUAL HOME","Set manual home",point!=null) { point?.let { send(Place.ManualHome(it)) } }
            RadarZoomButton("SET REF","Set coordinate reference",point!=null) { point?.let { send(Place.Reference(it)) } }
        }
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        PlaceField("NAME",name,Modifier.weight(1f)) { name=it }
        val destination = if (manual) point else center
        RadarZoomButton(when { editing!=null -> "RENAME"; manual -> "ADD POINT"; else -> "ADD CENTER" },
            "Save favorite",name.isNotBlank() && destination!=null) {
            val key = editing
            if (key!=null) send(Place.Rename(key,name)) else destination?.let { send(Place.Add(name,it)) }
            editing=null
            name=""
        }
        if (editing!=null) RadarZoomButton("CANCEL","Cancel rename",true) { editing=null; name="" }
    }
    Text(if (manual) "HOME does not change REFERENCE. Use SET REF or USE HOME to move observation."
        else "CENTER   ${center.display()}     ·     Select a favorite to set REFERENCE",color=AtmColors.TextSecondary)
    if (!manual) LazyColumn(Modifier.fillMaxWidth()) {
        items(book.list,key={it.key}) { entry ->
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(entry.name,Modifier.weight(1f).clickable { send(Place.Reference(entry.point)) }.padding(8.dp),
                    color=AtmColors.Primary,maxLines=2)
                Text(entry.point.display(),color=AtmColors.TextSecondary)
                RadarZoomButton("↑","Move up ${entry.name}",entry!=book.list.first()) { send(Place.Move(entry.key,-1)) }
                RadarZoomButton("↓","Move down ${entry.name}",entry!=book.list.last()) { send(Place.Move(entry.key,1)) }
                RadarZoomButton("EDIT","Edit ${entry.name}",true) { editing=entry.key; name=entry.name }
                RadarZoomButton("DEL","Delete ${entry.name}",true) {
                    send(Place.Delete(entry.key))
                    if (editing==entry.key) { editing=null; name="" }
                }
            }
        }
    }
}
