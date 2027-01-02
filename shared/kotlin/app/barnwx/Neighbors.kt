package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import org.tukaani.xz.XZInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.zip.GZIPInputStream
import kotlin.math.*

/** A personal station of Weather Underground near the user's: [east] and [north] of it, miles. [sound] is false when it failed the service's own check. */
class Neighbor(val id: String, val name: String, val east: Float, val north: Float, val sound: Boolean) {
    val miles = hypot(east, north)
    val way = (Math.toDegrees(atan2(east, north).toDouble()).toFloat() + 360) % 360
    /** So close that it must be the user's own station, which has to upload there to get a key. */
    val own get() = miles < 0.1f
}
/** What a station last sent, no more than an hour ago; NaN for what it did not. */
class Report(val t: Long, val temp: Float, val dew: Float, val wind: Float, val gust: Float, val rain: Float)
/** A neighbor picked for the graphs. */
class Pick(val id: String, val name: String)

/**
 * Weather Underground's personal stations around the user's, with the user's own key. The search is sent the position rounded to 0.1 degree; how far each station is gets
 * worked out here. Positions and readings are kept in memory only. Which stations are picked tells where the user lives, so that is stored as a secret and stays out of backups.
 * One round is at most a search, a request for each of ten stations and one for each pick, every ten minutes and only while the page or graph can be seen.
 */
object Neighbors {
    private const val KEY = "wunderground_key"
    private const val PICKS = "neighbors_key"
    private const val HOST = "https://api.weather.com"
    const val MOST = 3
    private const val EVERY = 600L
    private const val KEEP = 2 * 86400L
    private var host = HOST

    var ready by mutableStateOf(false)
        private set
    var stations by mutableStateOf(emptyList<Neighbor>())
        private set
    var reports by mutableStateOf(emptyMap<String, Report>())
        private set
    var picks by mutableStateOf(emptyList<Pick>())
        private set
    /** The temperatures of the picked ones, by id: times and values. */
    var lines by mutableStateOf(emptyMap<String, Pair<LongArray, FloatArray>>())
        private set
    /** What else they send, by id: each a sensor of the user's own with times and values. */
    internal var more by mutableStateOf(emptyMap<String, Map<Field, Pair<LongArray, FloatArray>>>())
        private set
    var busy by mutableStateOf(false)
        private set
    var said by mutableStateOf("")
        private set
    /** Where the user's station is, for the county lines. Never stored. */
    var spot: Pair<Double, Double>? = null
        private set
    private var asked = 0L; private var searched = 0L
    private val drawnAt = HashMap<String, Long>()
    private val one = Mutex()

    fun load(db: Sql) {
        host = db.query("SELECT v FROM meta WHERE k = 'neighbors_server'") { if (it.next()) it.getString(0) else HOST }          // set only by tests
        ready = Settings.get(db, KEY) != null
        picks = Settings.get(db, PICKS)?.lines()?.mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { Pick(it[0], it[1]) } }.orEmpty()
    }
    fun setKey(db: Sql, key: String) { Settings.set(db, KEY, key.trim()); forget(); load(db) }
    fun removeKey(db: Sql) { Settings.remove(db, KEY); Settings.remove(db, PICKS); forget(); load(db) }
    fun moved() = forget()
    private fun forget() { stations = emptyList(); reports = emptyMap(); lines = emptyMap(); more = emptyMap(); said = ""; spot = null; asked = 0; searched = 0; drawnAt.clear(); Around.forget() }

    fun picked(id: String) = picks.any { it.id == id }
    fun pick(db: Sql, n: Neighbor) {
        picks = if (picked(n.id)) picks.filter { it.id != n.id } else if (picks.size < MOST) picks + Pick(n.id, n.name) else return
        if (picks.isEmpty()) Settings.remove(db, PICKS) else Settings.set(db, PICKS, picks.joinToString("\n") { "${it.id}\t${it.name}" })
    }

    /** Runs while the page can be seen. */
    @Composable
    fun Keep(db: Sql) {
        val owner = LocalLifecycleOwner.current
        LaunchedEffect(db, owner, ready) { if (ready) owner.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { update(db); delay(EVERY * 1000) } } }
        LaunchedEffect(db, picks) { graphs(db) }
    }

    internal class Refused : IOException("Weather Underground did not accept the key")

    /** The stations and their latest readings. [least]: not again within this many seconds. */
    suspend fun update(db: Sql, least: Long = EVERY - 5) {
        val now = System.currentTimeMillis() / 1000
        if (!ready || now - asked < least || !one.tryLock()) return
        asked = now; busy = true
        try { tried({ said = "Not updated: $it" }) {
            val (lat, lon) = spot ?: Live.position(db)?.also { spot = it } ?: throw IOException("Ambient gave no position for the station")
            if (stations.isEmpty() || now - searched > 86400) { stations = withContext(Dispatchers.IO) { ask(db, "v3/location/near", "geocode" to Alerts.round(lat, lon), "product" to "pws") }?.let { near(it, lat, lon) }.orEmpty(); searched = now }
            val got = java.util.concurrent.ConcurrentHashMap<String, Report>(); var wrong: IOException? = null; val three = Semaphore(3)
            coroutineScope { stations.forEach { s -> launch(Dispatchers.IO) { three.withPermit {
                if (wrong !is Refused) try { ask(db, "v2/pws/observations/current", "stationId" to s.id, "units" to "e", "numericPrecision" to "decimal")?.let(::report)?.let { got[s.id] = it } } catch (e: IOException) { wrong = e } } } } }
            // one that could not be asked keeps its last reading for as long as the service itself would
            reports = reports.filter { (id, r) -> wrong != null && !got.containsKey(id) && now - r.t < 3600 && stations.any { it.id == id } } + got
            wrong?.let { throw it }; said = if (stations.isEmpty()) "Weather Underground knows no stations near yours" else ""
        } } catch (e: CancellationException) { asked = 0; throw e } finally { busy = false; one.unlock() }
    }

    private val drawing = Mutex()
    /** The last day of each picked station, for the graph. */
    suspend fun graphs(db: Sql) {
        if (!ready || picks.isEmpty() || !drawing.tryLock()) return
        try { val now = System.currentTimeMillis() / 1000
            for (p in picks) { if (now - (drawnAt[p.id] ?: 0) < EVERY - 5) continue; drawnAt[p.id] = now
                try { val got = withContext(Dispatchers.IO) { ask(db, "v2/pws/observations/all/1day", "stationId" to p.id, "units" to "e", "numericPrecision" to "decimal") } ?: continue; val rest = others(got)
                    lines = lines + (p.id to join(lines[p.id], day(got), now - KEEP)); more = more + (p.id to rest.mapValues { (f, l) -> join(more[p.id]?.get(f), l, now - KEEP) })
                } catch (e: CancellationException) { drawnAt.remove(p.id); throw e } catch (e: IOException) { said = "Graph not updated: ${e.why}"; if (e is Refused) return } catch (e: RuntimeException) { said = "Graph not updated: the answer could not be read" } }
        } finally { drawing.unlock() }
    }

    /** A station's temperature and dew point for each hour (by its start) of [from] to [to], both included: at most [HISTORY] days. Averages over the hour, without what the service marks as wrong. */
    internal fun history(db: Sql, id: String, from: java.time.LocalDate, to: java.time.LocalDate): Map<Long, FloatArray> {
        val day = java.time.format.DateTimeFormatter.BASIC_ISO_DATE
        return ask(db, "v2/pws/history/hourly", "stationId" to id, "units" to "e", "numericPrecision" to "decimal", "startDate" to from.format(day), "endDate" to to.format(day))?.let(::hours).orEmpty() }
    const val HISTORY = 31L
    /** The stamp of an hour is its last report's, such as 5:59. */
    internal fun hours(o: JsonObject): Map<Long, FloatArray> = (o["observations"] as? JsonArray).orEmpty().mapNotNull { x -> val a = x as? JsonObject ?: return@mapNotNull null; if (a.number("qcStatus") == 0.0) return@mapNotNull null
        val v = a["imperial"] as? JsonObject ?: return@mapNotNull null; val t = a.number("epoch")?.toLong() ?: return@mapNotNull null; val temp = v.value("tempAvg"); if (temp.isNaN()) null else Math.floorDiv(t, 3600L) * 3600 to floatArrayOf(temp, v.value("dewptAvg")) }.toMap()

    /** Null when there is nothing for it. Messages are written here: Java's own can hold the address, and that holds the key. */
    private fun ask(db: Sql, path: String, vararg more: Pair<String, String>): JsonObject? {
        val query = (more.toList() + ("format" to "json") + ("apiKey" to Settings.get(db, KEY).orEmpty())).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val (code, text) = try {
            val c = URI("$host/$path?$query").toURL().openConnection() as HttpURLConnection
            try { c.connectTimeout = 15_000; c.readTimeout = 30_000; c.instanceFollowRedirects = false; c.setRequestProperty("User-Agent", "weather-app"); c.setRequestProperty("Accept-Encoding", "gzip")
                c.responseCode.let { n -> n to if (n != 200) "" else (if (c.contentEncoding == "gzip") GZIPInputStream(c.inputStream) else c.inputStream).bufferedReader().use { it.readText() } }
            } finally { c.disconnect() }
        } catch (e: UnknownHostException) { throw IOException("no connection") } catch (e: SocketTimeoutException) { throw IOException("Weather Underground took too long") } catch (e: IOException) { throw IOException("no connection to Weather Underground") }
        return when (code) { 200 -> try { Json.parseToJsonElement(text) as? JsonObject } catch (e: RuntimeException) { null } ?: throw IOException("Weather Underground sent something unexpected")
            204, 404 -> null; 401, 403 -> throw Refused(); 429 -> throw IOException("Weather Underground allows no more requests for now"); else -> throw IOException("Weather Underground answered with error $code") }
    }

    private fun JsonObject.number(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.value(k: String) = number(k)?.toFloat() ?: Float.NaN

    /** The search's answer, lists side by side, as stations around [lat], [lon], nearest first. */
    internal fun near(o: JsonObject, lat: Double, lon: Double): List<Neighbor> {
        val all = o["location"] as? JsonObject ?: return emptyList(); fun at(k: String, i: Int) = (all[k] as? JsonArray)?.getOrNull(i) as? JsonPrimitive
        return (all["stationId"] as? JsonArray).orEmpty().indices.mapNotNull { i ->
            val id = at("stationId", i)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null; val a = at("latitude", i)?.doubleOrNull ?: return@mapNotNull null; val b = at("longitude", i)?.doubleOrNull ?: return@mapNotNull null
            Neighbor(id, at("stationName", i)?.contentOrNull?.replace(Regex("\\s+"), " ")?.trim()?.take(24)?.ifEmpty { null } ?: id, ((b - lon) * 69.17 * cos(Math.toRadians((a + lat) / 2))).toFloat(), ((a - lat) * 69.05).toFloat(), at("qcStatus", i)?.intOrNull != 0)
        }.distinctBy { it.id }.sortedBy { it.miles }
    }
    internal fun report(o: JsonObject): Report? { val a = (o["observations"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null; val v = a["imperial"] as? JsonObject ?: return null
        return Report(a.number("epoch")?.toLong() ?: return null, v.value("temp"), v.value("dewpt"), v.value("windSpeed"), v.value("windGust"), v.value("precipTotal")) }
    /** Temperatures through a day, without those the service marks as wrong. */
    internal fun day(o: JsonObject): Pair<LongArray, FloatArray> {
        val all = (o["observations"] as? JsonArray).orEmpty().mapNotNull { x -> val a = x as? JsonObject ?: return@mapNotNull null; if (a.number("qcStatus") == 0.0) return@mapNotNull null
            val v = (a["imperial"] as? JsonObject)?.number("tempAvg") ?: return@mapNotNull null; (a.number("epoch")?.toLong() ?: return@mapNotNull null) to v.toFloat() }.sortedBy { it.first }
        return all.map { it.first }.toLongArray() to all.map { it.second }.toFloatArray()
    }
    /** The rest of a day in the units they are stored in, without what is marked as wrong. */
    internal fun others(o: JsonObject): Map<Field, Pair<LongArray, FloatArray>> {
        val all = (o["observations"] as? JsonArray).orEmpty().mapNotNull { x -> (x as? JsonObject)?.takeIf { it.number("qcStatus") != 0.0 && it.number("epoch") != null } }.sortedBy { it.number("epoch") }
        fun of(get: (JsonObject, JsonObject) -> Double?) = all.mapNotNull { a -> (a["imperial"] as? JsonObject)?.let { get(a, it) }?.let { a.number("epoch")!!.toLong() to it.toFloat() } }.let { l -> l.map { it.first }.toLongArray() to l.map { it.second }.toFloatArray() }
        return mapOf(Field.DEW to of { _, v -> v.number("dewptAvg") }, Field.RH to of { a, _ -> a.number("humidityAvg") }, Field.WIND to of { _, v -> v.number("windspeedAvg") }, Field.GUST to of { _, v -> v.number("windgustHigh") },
            Field.PRES to of { _, v -> val hi = v.number("pressureMax"); val lo = v.number("pressureMin"); if (hi == null || lo == null || lo <= 0) null else (hi + lo) / 2 * 33.8639 })
    }
    /** [new] after what was there, from [since] on. */
    internal fun join(old: Pair<LongArray, FloatArray>?, new: Pair<LongArray, FloatArray>, since: Long): Pair<LongArray, FloatArray> {
        val all = java.util.TreeMap<Long, Float>(); for (p in listOfNotNull(old, new)) p.first.forEachIndexed { i, t -> if (t >= since) all[t] = p.second[i] }
        return all.keys.toLongArray() to all.values.toFloatArray()
    }

    /** A picked station's temperature at each of [t], straight between its own readings; NaN where those are over half an hour apart. */
    fun line(id: String, t: LongArray): FloatArray = between(lines[id], t, 1800, 600)
    fun covers(r: Readings) = r.size > 0 && picks.any { p -> lines[p.id]?.first?.any { it in r.from..r.to } == true }

    /** Which of [temps] stand far from the rest: 5 degrees or more from the middle one, and well outside the usual spread. Too few to say with under four. */
    internal fun odd(temps: Map<String, Float>): Set<String> { val all = temps.filterValues { !it.isNaN() }; if (all.size < 4) return emptySet()
        fun middle(l: List<Float>) = l.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
        val mid = middle(all.values.toList()); val far = max(5f, 4.4f * middle(all.values.map { abs(it - mid) })); return all.filterValues { abs(it - mid) >= far }.keys }
}

/** Readings of another place at each of [t], straight between its own; NaN where those are over [gap] seconds apart, or its last is over [hold] ago. */
internal fun between(line: Pair<LongArray, FloatArray>?, t: LongArray, gap: Long, hold: Long): FloatArray { val (h, v) = line ?: return FloatArray(t.size) { Float.NaN }
    return FloatArray(t.size) { i -> val j = h.binarySearch(t[i]); if (j >= 0) return@FloatArray v[j]; val b = -j - 1
        if (b == h.size) { if (b > 0 && t[i] - h[b - 1] <= hold) v[b - 1] else Float.NaN } else if (b == 0 || h[b] - h[b - 1] > gap) Float.NaN else v[b - 1] + (v[b] - v[b - 1]) * (t[i] - h[b - 1]) / (h[b] - h[b - 1]) } }

/** The colors of the picked ones on the map and the graph, in the order they were picked; blue is the user's own. */
internal fun pickColor(k: Int): (Look) -> Color = { when (k) { 0 -> it.s2; 1 -> it.s3; else -> it.soft } }

/** The key, and what is sent. */
@Composable
fun NeighborsChoice(db: Sql) {
    val c = look(); var key by remember { mutableStateOf("") }
    if (Neighbors.ready) {
        Text("On: see Nearby under Days. The key stays on this $deviceName.", color = c.ink, fontSize = 14.sp)
        Button(onClick = { Neighbors.removeKey(db) }) { Text("Remove key") }
    } else {
        Text("Weather Underground's personal stations around yours, on a map and beside your own temperature. It needs your own key: free at wunderground.com/member/api-keys for people whose station uploads there.", color = c.soft, fontSize = 13.sp)
        OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text("Weather Underground key") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        Button(onClick = { Neighbors.setKey(db, key); key = "" }, enabled = key.isNotBlank()) { Text("Save key") }
    }
    Text("Weather Underground is sent the key, your location rounded to 0.1 degree (about ${Show.FAR.words(7f)}), and then the names of the stations found there, every 10 minutes and only while you look. Comparing over weeks asks for one month of a station at a time. Which ones you pick is not put in backups.", color = c.soft, fontSize = 13.sp)
}

/** The stations around the user's: a map, and all of them in a list. */
@Composable
fun NeighborsPage(h: Home) {
    val c = look(); val db = h.db.sql; val scope = rememberCoroutineScope(); Neighbors.Keep(db)
    val all = Neighbors.stations; val got = Neighbors.reports; var tapped by remember { mutableStateOf<String?>(null) }
    val here = h.now.last(Field.TEMP).takeIf { h.now.size > 0 && System.currentTimeMillis() / 1000 - h.now.t.last() < 1800 } ?: Float.NaN
    val odd = remember(all, got) { Neighbors.odd(all.filter { !it.own }.mapNotNull { n -> got[n.id]?.let { n.id to it.temp } }.toMap()) }
    Page {
        if (Neighbors.said.isNotEmpty()) Text(Neighbors.said, color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
        else if (all.isEmpty()) Text("Looking for stations", color = c.soft, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
        if (all.isNotEmpty()) Card {
            Head("Temperature nearby, ${Show.TEMP.short}", if (Neighbors.busy) "Updating" else "")
            NeighborMap(all, got, odd, here, tapped) { tapped = it }
            val temps = all.filter { !it.own && it.id !in odd && it.sound }.mapNotNull { n -> got[n.id]?.temp?.takeIf { !it.isNaN() } }
            if (temps.size >= 3 && !here.isNaN()) { val mean = temps.average().toFloat(); val d = here - mean
                Text("Yours reads ${Show.TEMP(here, 1)}, " + (if (abs(d) < 0.05f) "the same as" else "${Show.GAP(abs(d), 1)} ${if (d < 0) "colder" else "warmer"} than") + " the average of ${temps.size} around it.", color = c.ink, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
            Text("Refresh", color = if (Neighbors.busy) c.soft else c.s1, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable(!Neighbors.busy) { scope.launch { Neighbors.update(db, 60) } }.padding(vertical = 10.dp))
        }
        if (all.isNotEmpty()) Card {
            Head("Stations", "${Neighbors.picks.size} of ${Neighbors.MOST} on the graph")
            all.forEach { n -> val r = got[n.id]; val k = Neighbors.picks.indexOfFirst { it.id == n.id }; val room = Neighbors.picks.size < Neighbors.MOST
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).background(if (tapped == n.id) c.grid else Color.Transparent, RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) { if (k >= 0) { Canvas(Modifier.size(8.dp)) { drawCircle(pickColor(k)(c)) }; Spacer(Modifier.width(6.dp)) }; Text(n.name, color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                        Text(if (n.own) "at your place: probably your own" else "${Show.FAR(n.miles, 1)} ${compass(n.way)}" + (r?.let { ", ${clockTime(it.t)}" } ?: "") + (r?.takeIf { !it.dew.isNaN() }?.let { ", dew point ${Show.TEMP(it.dew)}" } ?: "") + (r?.takeIf { it.gust >= 1 }?.let { ", gust ${Show.WIND.n(it.gust)}" } ?: "") + (r?.takeIf { it.rain > 0 }?.let { ", rain ${Show.RAIN(it.rain, 2)}" } ?: ""), color = c.soft, fontSize = 12.sp)
                        val doubt = listOfNotNull(if (n.id in odd) "Far from the others: its sensor may be badly placed" else null, if (!n.sound) "Failed Weather Underground's own check" else null)
                        if (doubt.isNotEmpty()) Text(doubt.joinToString(". "), color = c.s2, fontSize = 12.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(if (r == null) "no reading" else Show.TEMP(r.temp, 1), color = if (r == null) c.soft else c.ink, fontSize = if (r == null) 12.sp else 16.sp, fontWeight = FontWeight.Medium)
                        if (r != null && !n.own && !here.isNaN() && !r.temp.isNaN()) Text((r.temp - here).let { (if (it >= 0.05f) "+" else "") + Show.GAP.n(it, 1) }, color = c.soft, fontSize = 12.sp)
                    }
                    if (!n.own) Text(if (k >= 0) "Remove" else "Graph", color = if (k >= 0 || room) c.s1 else c.grid, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.width(72.dp).clickable(k >= 0 || room) { Neighbors.pick(db, n) }.padding(start = 12.dp, top = 8.dp, bottom = 8.dp))
                }
            }
            Small("+ is warmer than yours. Graph puts a station beside yours in a graph of its own under Graphs, and when you tap the temperature. Weather Underground finds the ten closest to your rounded location, so one or two nearer ones can be missing. People place their stations in all kinds of spots: sun, walls and roofs read warm.")
        }
    }
}

/** County lines within 60 miles, in miles east and south of a place, turned so that north is up. */
private fun countyLines(lat: Double, lon: Double): List<FloatArray> {
    val o = Outlines.read(XZInputStream(Climate::class.java.getResourceAsStream("/outlines.xz")!!)); val x = Albers.x(lat, lon); val y = Albers.y(lat, lon)
    val up = Offset(Albers.x(lat + 0.2, lon) - x, Albers.y(lat + 0.2, lon) - y).let { it / it.getDistance() }; val km = 1.609344f; val far = 60 * km
    return (o.counties + o.states).filter { it.right > x - far && it.left < x + far && it.bottom > y - far && it.top < y + far }
        .map { r -> FloatArray(r.p.size) { i -> val dx = r.p[i / 2 * 2] - x; val dy = r.p[i / 2 * 2 + 1] - y; (if (i % 2 == 0) dy * up.x - dx * up.y else -(dx * up.x + dy * up.y)) / km } }
}

@Composable
private fun NeighborMap(all: List<Neighbor>, got: Map<String, Report>, odd: Set<String>, here: Float, tapped: String?, tap: (String?) -> Unit) {
    val c = look(); val measurer = rememberTextMeasurer(); val far = max(1f, all.maxOf { it.miles }) * 1.12f
    /* as shown */ val ring = listOf(0.5f, 1f, 2f, 5f, 10f, 20f, 50f).firstOrNull { Show.FAR.to(far) / it <= 3.5f } ?: 100f
    val lines by produceState(emptyList<FloatArray>(), Neighbors.spot) { Neighbors.spot?.let { (a, b) -> value = withContext(Dispatchers.IO) { countyLines(a, b) } } }
    Canvas(Modifier.fillMaxWidth().height(340.dp).semantics { contentDescription = "Map of ${all.size} stations around yours" }
        .pointerInput(all) { detectTapGestures { p -> val k = min(size.width, size.height) / 2f / far; fun off(n: Neighbor) = hypot(size.width / 2f + n.east * k - p.x, size.height / 2f - n.north * k - p.y)
            tap(all.minByOrNull(::off)?.takeIf { off(it) < 32.dp.toPx() }?.id) } }) {
        val k = size.minDimension / 2 / far; val mid = center; fun at(n: Neighbor) = Offset(mid.x + n.east * k, mid.y - n.north * k)
        val small = TextStyle(fontSize = 10.sp, color = c.soft); val taken = ArrayList<Rect>()
        clipRect {
            lines.forEach { p -> val path = Path(); for (i in p.indices step 2) if (i == 0) path.moveTo(mid.x + p[0] * k, mid.y + p[1] * k) else path.lineTo(mid.x + p[i] * k, mid.y + p[i + 1] * k); drawPath(path, c.soft.copy(alpha = 0.5f), style = Stroke(1.dp.toPx())) }
            var s = ring; while (Show.FAR.back(s) <= far) { val r = Show.FAR.back(s); drawCircle(c.grid, r * k, mid, style = Stroke(1.dp.toPx())); val t = measurer.measure(num(s, if (s < 1) 1 else 0) + Show.FAR.unit, small); drawText(t, topLeft = Offset(mid.x - t.size.width / 2, mid.y - r * k + 2.dp.toPx())); s += ring }
        }
        drawCircle(c.s1, 6.dp.toPx(), mid)
        // the user's own first, then the nearest: a number that has no room is left out, the list has them all
        fun label(o: Offset, text: String, col: Color, bold: Boolean, must: Boolean) { val t = measurer.measure(text, TextStyle(fontSize = 13.sp, color = col, fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium))
            val left = (o.x + 8.dp.toPx()).let { if (it + t.size.width > size.width) o.x - 8.dp.toPx() - t.size.width else it }; val box = Rect(Offset(left, (o.y - t.size.height / 2).coerceIn(0f, size.height - t.size.height)), Size(t.size.width.toFloat(), t.size.height.toFloat()))
            if (!must && taken.any { it.overlaps(box) }) return; taken += box; drawRect(c.card.copy(alpha = 0.75f), box.topLeft, box.size); drawText(t, topLeft = box.topLeft) }
        if (!here.isNaN()) label(mid, Show.TEMP(here), c.s1, true, true)
        all.filter { !it.own }.forEach { n -> val i = Neighbors.picks.indexOfFirst { it.id == n.id }; val o = at(n); val r = got[n.id]
            if (n.id == tapped) drawCircle(c.ink, 9.dp.toPx(), o, style = Stroke(1.5.dp.toPx()))
            val col = if (i >= 0) pickColor(i)(c) else c.ink; if (r == null) drawCircle(c.soft, 4.dp.toPx(), o, style = Stroke(1.5.dp.toPx())) else drawCircle(col, (if (i >= 0) 5.5.dp else 4.dp).toPx(), o)
            if (r != null && !r.temp.isNaN()) label(o, Show.TEMP(r.temp) + if (n.id in odd || !n.sound) " ?" else "", if (n.id in odd || !n.sound) c.soft else c.ink, i >= 0, n.id == tapped) }
    }
    Marks { Tag(c.s1, "yours", dot = true); if (got.size < all.size) Text("open circle: no reading in the last hour", color = c.soft, fontSize = 12.sp); if (all.any { got[it.id] != null && (it.id in odd || !it.sound) }) Text("?: in doubt, see the list", color = c.soft, fontSize = 12.sp) }
}
