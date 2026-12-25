package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** A week of the Drought Monitor in the county: the date of its map and the worst class that covers at least half of it, 0 for none, 1 for D0, 5 for D4. */
class Week(val date: LocalDate, val level: Int)

/**
 * The U.S. Drought Monitor's weeks for the station's county since 2000, and radar rain for days the station's gauge missed. Both are fetched only when asked for, and kept in files beside the
 * database, not in it, as they can be fetched again. weather.gov is told a position rounded to 0.1 degree, once, to name the county; the Drought Monitor is told the county.
 * The rain is MRMS's multi-sensor total, a map of the whole country that the station's square is cut out of here.
 */
object Drought {
    private const val COUNTY = "drought_county_key"
    private const val SINCE = "2020-10-15"                    // the archive's first whole day
    const val BACK = 120                                       // days: longer ago hardly matters to the soil now
    private const val RAIN = "MultiSensor_QPE_24H_Pass2_00.00"
    private val one = Mutex(); private var dir: File? = null
    var weeks by mutableStateOf(emptyList<Week>())
        private set
    var county by mutableStateOf("")
        private set
    var radar by mutableStateOf(emptyMap<Long, Float>())
        private set
    var busy by mutableStateOf("")
        private set
    var said by mutableStateOf("")
        private set
    private fun monitor() = File(dir, "drought.csv")
    private fun gauge() = File(dir, "radar.csv")

    suspend fun load(db: Db) = withContext(Dispatchers.IO) { one.withLock {
        dir = File(db.folder, "nearby")
        if (weeks.isEmpty() && monitor().isFile) try { read(monitor().readLines()) } catch (e: Exception) { monitor().delete() }
        if (radar.isEmpty() && gauge().isFile) radar = gauge().readLines().mapNotNull { l -> l.split(',').let { p -> (p[0].toLongOrNull() ?: return@mapNotNull null) to (p.getOrNull(1)?.toFloatOrNull() ?: return@mapNotNull null) } }.toMap()
    } }

    /** The Monitor's file: a line a week with the share of the county in D0 or worse, D1 or worse and so on. */
    fun parse(lines: List<String>): Pair<String, List<Week>> {
        val head = lines.first().split(','); val at = listOf("MapDate", "County", "State", "D0", "D1", "D2", "D3", "D4").map { head.indexOf(it) }; if (-1 in at) throw IOException("the Drought Monitor sent something unexpected")
        val rows = lines.drop(1).map { it.split(',') }.filter { it.size == head.size }; if (rows.isEmpty()) throw IOException("the Drought Monitor has nothing for this county")
        return "${rows[0][at[1]]}, ${rows[0][at[2]]}" to rows.map { r -> Week(LocalDate.parse(r[at[0]], DateTimeFormatter.BASIC_ISO_DATE), at.drop(3).count { r[it].toFloat() >= 50f }) }.sortedBy { it.date }
    }
    private fun read(lines: List<String>) { val (name, all) = parse(lines); county = name; weeks = all }

    private suspend fun job(name: String, block: suspend () -> Unit) { if (busy.isNotEmpty()) return
        busy = name; said = ""
        try { withContext(Dispatchers.IO) { one.withLock { block() } } } catch (e: IOException) { said = "Not fetched: ${e.message}" } catch (e: RuntimeException) { if (e is kotlinx.coroutines.CancellationException) throw e; said = "Not fetched: the answer could not be read" } finally { busy = "" } }

    suspend fun fetch(db: Db) = job("Fetching the Drought Monitor") {
        val fips = Settings.get(db.sql, COUNTY) ?: run {
            val (lat, lon) = Live.position(db.sql) ?: throw IOException("Ambient gave no position for the station")
            val p = Today.fetch("https://api.weather.gov/points/${Alerts.round(lat, lon)}").use { Json.parseToJsonElement(it.reader().readText()).jsonObject }["properties"]!!.jsonObject
            fips(p["county"]!!.jsonPrimitive.content.substringAfterLast('/'))?.also { Settings.set(db.sql, COUNTY, it) } ?: throw IOException("the weather service gave no county")
        }
        val now = LocalDate.now(); val us = DateTimeFormatter.ofPattern("M/d/yyyy")
        val lines = ask("https://usdmdataservices.unl.edu/api/CountyStatistics/GetDroughtSeverityStatisticsByAreaPercent?aoi=$fips&startdate=1/1/2000&enddate=${now.format(us)}&statisticsType=1", "text/csv")?.use { it.bufferedReader().readLines() } ?: throw IOException("the Drought Monitor has nothing for this county")
        read(lines); dir!!.mkdirs(); monitor().writeText(lines.joinToString("\n"))
    }
    /** Blocking; null when there is no such thing there. */
    fun ask(url: String, type: String = "*/*"): java.io.InputStream? = try {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 60_000; c.setRequestProperty("User-Agent", "weather-app"); c.setRequestProperty("Accept", type)
        when (val code = c.responseCode) { 200 -> c.inputStream; 404 -> { c.disconnect(); null }; else -> { c.disconnect(); throw IOException("the Drought Monitor answered with $code") } }
    } catch (e: java.net.UnknownHostException) { throw IOException("no connection") } catch (e: java.net.SocketTimeoutException) { throw IOException("the Drought Monitor took too long") }
    /** A map is dated Tuesday and comes out on Thursday: a newer one is looked for from then on, at most twice a day, when the page is opened. */
    suspend fun freshen(db: Db) { val last = weeks.lastOrNull() ?: return; if (LocalDate.now().toEpochDay() - last.date.toEpochDay() >= 9 && System.currentTimeMillis() - monitor().lastModified() > 12 * 3600_000L) { fetch(db); if (said.isNotEmpty()) monitor().setLastModified(System.currentTimeMillis()) } }

    /** Of the last [BACK] finished days, those with rain from neither the gauge nor the radar, newest first. */
    fun missing(mine: Past): List<LocalDate> { val end = LocalDate.now(zone).minusDays(1); val first = LocalDate.parse(SINCE)
        return (0 until BACK).map { end.minusDays(it.toLong()) }.filter { d -> d >= first && d.toEpochDay() !in radar && mine.rain.getOrNull(mine.index(d))?.isNaN() != false } }

    /** Radar rain for [days]: each a file of about 4.5 MB, the 24 hours that end at the day's midnight. What is there is kept when one fails. */
    suspend fun fill(db: Db, days: List<LocalDate>) = job("Fetching radar rain") {
        val (lat, lon) = Live.position(db.sql) ?: throw IOException("Ambient gave no position for the station"); var none = 0
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd/'MRMS_${RAIN}_'yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC); dir!!.mkdirs()
        days.forEachIndexed { k, d -> kotlin.coroutines.coroutineContext.ensureActive(); busy = "Fetching radar rain, ${k + 1} of ${days.size}"
            val end = Instant.ofEpochSecond(d.plusDays(1).atStartOfDay(zone).toEpochSecond())
            val got = try { Today.fetch("https://noaa-mrms-pds.s3.amazonaws.com/CONUS/$RAIN/${stamp.format(end)}.grib2.gz").use { Today.rain(it, lat, lon) } } catch (e: IOException) { if ("error 404" in "${e.message}") null else throw e }
            if (got == null || got.here < 0) none++ else { radar = radar + (d.toEpochDay() to got.here); gauge().appendText("${d.toEpochDay()},${got.here}\n") } }
        if (none > 0) said = "$none of ${days.size} days are not in the radar archive"
    }

    private val states = "AL01 AK02 AZ04 AR05 CA06 CO08 CT09 DE10 DC11 FL12 GA13 HI15 ID16 IL17 IN18 IA19 KS20 KY21 LA22 ME23 MD24 MA25 MI26 MN27 MS28 MO29 MT30 NE31 NV32 NH33 NJ34 NM35 NY36 NC37 ND38 OH39 OK40 OR41 PA42 RI44 SC45 SD46 TN47 TX48 UT49 VT50 VA51 WA53 WV54 WI55 WY56".split(' ').associate { it.take(2) to it.drop(2) }
    /** weather.gov's name of a county, "KSC183", as the number the Monitor uses, "20183". */
    fun fips(zone: String): String? = if (!Regex("[A-Z]{2}C\\d{3}").matches(zone)) null else states[zone.take(2)]?.let { it + zone.drop(3) }
}

// the Drought Monitor's own colors
internal val dmShades = listOf(Color(0xFFFFFF00), Color(0xFFFCD37F), Color(0xFFFFAA00), Color(0xFFE60000), Color(0xFF730000))
internal val dmWords = listOf("Not dry", "Abnormally dry (D0)", "Moderate drought (D1)", "Severe drought (D2)", "Extreme drought (D3)", "Exceptional drought (D4)")
// the soil model has the same steps, but is not the Drought Monitor and must not sound like it
private val dry = listOf("Not unusually dry", "Drier than usual", "Dry: 1 year in 5", "Very dry: 1 year in 10", "Very dry: 1 year in 20", "Driest: 1 year in 50")
private val dayYear = DateTimeFormatter.ofPattern("d MMM yyyy"); private val justDay = DateTimeFormatter.ofPattern("d MMM")
private const val YEAR = 365

/** Drought at the station: what the Drought Monitor says of the county, and what the station's own rain and heat say of the soil. */
@Composable
fun DroughtPage(h: Home) {
    val c = look(); val scope = rememberCoroutineScope(); val mine = remember(h) { Past.mine(h.days) }; var ready by remember { mutableStateOf(false) }
    LaunchedEffect(h) { Nearby.load(h.db); Drought.load(h.db); ready = true; Drought.freshen(h.db); Nearby.sites.firstOrNull { it.first in Nearby.records }?.let { Nearby.freshen(it.first) } }
    val near = Nearby.sites.firstNotNullOfOrNull { Nearby.records[it.first] }; val radar = Drought.radar; val weeks = Drought.weeks
    val worked = figured(mine, near, radar) { near?.let { n -> Climate.sites().firstOrNull { it.id == n.id }?.let { at -> Soil.Ground.entries.mapNotNull { g -> Soil.run(mine, n, at.lat, radar, g.holds)?.let { g to it } }.toMap() } }.orEmpty() to true }
    var ground by remember(h) { mutableStateOf(Soil.ground(h.db.sql)) }; val runs = worked?.first.orEmpty(); val run = ground?.let { runs[it] }; val any = run ?: runs.values.firstOrNull()
    @Composable fun act(text: String, go: suspend () -> Unit) { val free = Drought.busy.isEmpty() && Nearby.busy == null; Text(text, color = if (free) c.s1 else c.soft, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable(free) { scope.launch { go() } }.padding(vertical = 10.dp)) }
    var map by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Long?>(null) }          // the week whose map is open; -1 for the newest
    map?.let { m -> DroughtMapPage(h, if (m < 0) null else LocalDate.ofEpochDay(m)) { map = null }; return }
    Page {
        if (!ready) { Text("Reading stored records", color = c.soft, fontSize = 13.sp, modifier = Modifier.padding(8.dp)); return@Page }
        if (Drought.busy.isNotEmpty() || Drought.said.isNotEmpty()) Text(Drought.busy.ifEmpty { Drought.said }, color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
        Card {
            Head("Drought Monitor", weeks.lastOrNull()?.let { "map of ${it.date.format(dayYear)}" } ?: "")
            if (weeks.isEmpty()) {
                Small("Every week since 2000 for your county, from the U.S. Drought Monitor: one download of about 125 KB. The county is found once at weather.gov from your location rounded to about 7 miles; the Drought Monitor is told only the county.")
                act("Get the history") { Drought.fetch(h.db) }
            } else {
                Status(Drought.county, weeks.last().level)
                val since = weeks.takeLastWhile { (it.level >= 2) == (weeks.last().level >= 2) }
                Small((if (weeks.last().level >= 2) "In drought" else "Out of drought") + " for ${since.size} weeks. The class that covers at least half of the county; if you live near its edge, it may be the next one over.")
            }
        }
        Card {
            Head("Map and discussion"); Small("The Monitor's map of any week since 2000, to zoom, and what its authors wrote about it. 0.4 to 1.6 MB a week; nothing about you is sent.")
            act("Open the map") { map = -1 }
        }
        Card {
            Head("Your soil, by a simple model", any?.let { it.date(it.water.size - 1).format(justDay) } ?: "")
            if (near == null) {
                val s = Nearby.sites.firstOrNull()
                if (s == null) Small("No long-term station is known near you. Choose one in Settings, under Climate average.")
                else { Small("To know what is dry for the date it needs a long record. ${s.second}: about 1 MB from ACIS, the climate service behind NOAA's stations, which is told the station, not where you are."); Nearby.said?.takeIf { it.first == s.first }?.let { Small(it.second) }; act(if (Nearby.busy == s.first) "Downloading" else "Download") { Nearby.fetch(s.first) } }
            } else if (worked == null) Wait()
            else if (any == null) Small("The record of the nearest long-term station is too short to say what is usual.")
            else {
                val i = any.water.size - 1
                Small("What is your ground?" + if (run == null) " The answer depends on it, so here is each kind until you pick one." else "")
                Scroller { Soil.Ground.entries.forEach { g -> Choice(g.label, g == ground) { ground = g; Soil.ground(h.db.sql, g) } } }
                if (run != null) { Status("${num(run.water[i], 1)} of ${num(run.full, 0)} in of water, if your ground holds that much", Soil.level(run.share[i]), dry); Small("Over the last 30 days, as dry or drier in ${num(run.share[i], 0)}% of ${run.years} years around this date.") }
                Cells("Ground", "Holds", "As dry or drier", head = true)
                runs.forEach { (g, x) -> Cells(g.label, "${num(x.full, 0)} in", "${num(x.share[i], 0)}% of years") }
                val levels = runs.values.map { Soil.level(it.share[i]) }
                if (levels.max() - levels.min() >= 2) Text("These disagree right now, so the kind of ground decides the answer. Go by the soil itself.", color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                if (run != null) Water(run)
                Small("An estimate, not a measurement: a shovel or a soil sensor knows better. Rain fills the ground, heat and sun dry it. Your station's highs, lows and rain; where they are missing, radar rain and then ${near.name}" + (if (run != null) ". Gray: four years in five there" else "") + ". It knows nothing of your crop or slope. To look up your ground: \"available water supply\" in the USDA's Web Soil Survey.")
                val guess = (maxOf(0, i - Drought.BACK + 1)..i).count { any.guessed[it] }; if (guess > 0) Small("No rain is known for $guess of the last ${Drought.BACK} days; they count as dry.")
                val gone = remember(mine, radar) { Drought.missing(mine) }
                if (gone.isNotEmpty()) { Small("Your gauge has no whole day of rain for ${gone.size} of the last ${Drought.BACK} days. NOAA's radar rain, corrected by gauges, can stand in: about ${num(gone.size * 4.5f, 0)} MB, better on Wi-Fi. Keep this page open."); act("Get radar rain for ${gone.size} days") { Drought.fill(h.db, gone) } }
            }
        }
        if (any != null) Card { Rains(any, near!!) }
        if (weeks.isNotEmpty()) Card { History(weeks, run) { map = it.toEpochDay() } }
    }
}

@Composable
private fun Status(what: String, level: Int, names: List<String> = dmWords) {
    val c = look()
    Row(Modifier.padding(top = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Canvas(Modifier.size(14.dp)) { if (level > 0) drawRect(dmShades[level - 1]); drawRect(c.soft, style = Stroke(1.dp.toPx())) }
        Text("  ${names[level]}", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    }
    Text(what, color = c.ink, fontSize = 14.sp)
}

/** A year of the bucket's 30-day mean over what is usual. */
@Composable
private fun Water(run: Soil.Run) {
    val c = look(); val at = remember(run) { mutableStateOf<Int?>(null) }; val n = minOf(YEAR, run.water.size); val a = run.water.size - n; val i = a + (at.value ?: (n - 1))
    Marks { Tag(c.s1, run.date(i).format(dayYear), "${num(run.mean[i], 1)} in"); Tag(c.mute, "usual", "${num(run.low[i], 1)} to ${num(run.high[i], 1)}"); Text(dry[Soil.level(run.share[i])], color = c.soft, fontSize = 12.sp) }
    Frame(n, listOf(0f, run.full), (0 until n).filter { run.date(a + it).dayOfMonth == 1 }.map { it to run.date(a + it).format(DateTimeFormatter.ofPattern("MMM")) }, at, "", true, 190) { x, y, w ->
        for (k in 0 until n) drawRect(c.mute.copy(alpha = 0.35f), Offset(x(k) - w / 2, y(run.high[a + k])), Size(w + 0.5f, y(run.low[a + k]) - y(run.high[a + k])))
        curve(run.mid.copyOfRange(a, a + n), c.soft, 1f, x, y); curve(run.mean.copyOfRange(a, a + n), c.s1, 2f, x, y)
    }
}

/** Rain over the last month, season and year against the same dates of 1991-2020. */
@Composable
private fun Rains(run: Soil.Run, near: Past) {
    val end = run.date(run.water.size - 1); Head("Rain", "to ${end.format(justDay)}"); Cells("", "Now", "1991\u20132020", "Share", head = true)
    val rows = figured(run, near) { listOf(30, 90, 180, 365).map { n -> val from = end.minusDays(n - 1L); val i = run.water.size; Triple(n, (maxOf(0, i - n) until i).sumOf { run.rain[it].toDouble() }.toFloat(), usualTotal(near, near.rain, from, end)) } }
    rows?.forEach { (n, now, usual) -> Cells("$n days", "${num(now, 1)} in", if (usual.isNaN()) "-" else "${num(usual, 1)} in", if (usual.isNaN() || usual < 0.05f) "-" else "${num(100 * now / usual, 0)}%") }
    Small("Now: your gauge, then radar, then ${near.name}, whose 1991\u20132020 average is beside it.")
}

/** Every week since 2000 as a square: a row a year. */
@Composable
private fun History(weeks: List<Week>, run: Soil.Run?, open: (LocalDate) -> Unit) {
    val c = look(); val m = rememberTextMeasurer(); var soil by remember { mutableStateOf(false) }; var picked by remember { mutableStateOf<LocalDate?>(null) }
    val model = remember(weeks, run) { if (run == null) emptyMap() else weeks.mapNotNull { w -> run.index(w.date)?.let { w.date to Soil.level(run.share[it]) } }.toMap() }; val own = soil && run != null
    Head("Week by week since ${weeks.first().date.year}")
    if (run != null) Scroller { Choice("Drought Monitor", !own) { soil = false }; Choice("Soil model", own) { soil = true } }
    val by = remember(weeks) { weeks.associateBy { it.date.year to (it.date.dayOfYear - 1) / 7 } }; val years = weeks.last().date.year - weeks.first().date.year + 1; val top = weeks.last().date.year
    val p = picked?.let { d -> weeks.firstOrNull { it.date == d } } ?: weeks.last()
    Small("${p.date.format(dayYear)}: ${dmWords[p.level]}" + (model[p.date]?.let { ". Soil model: ${dry[it].replaceFirstChar(Char::lowercase)}" } ?: "")); val style = TextStyle(fontSize = 9.sp, color = c.soft)
    Canvas(Modifier.fillMaxWidth().padding(vertical = 6.dp).height((years * 13).dp).pointerInput(weeks) { val left = 30.dp.toPx(); detectTapGestures { o -> by[(top - (o.y / 13.dp.toPx()).toInt()) to ((o.x - left) / ((size.width - left) / 53)).toInt()]?.let { picked = it.date } } }) {
        val left = 30.dp.toPx(); val w = (size.width - left) / 53; val t = 13.dp.toPx()
        for (k in 0 until years) { val s = m.measure("${top - k}", style); drawText(s, topLeft = Offset(0f, k * t + (t - s.size.height) / 2)); drawLine(c.grid, Offset(left, (k + 1) * t), Offset(size.width, (k + 1) * t), 0.5.dp.toPx()) }
        by.forEach { (at, x) -> val l = if (own) model[x.date] ?: 0 else x.level; val o = Offset(left + at.second * w, (top - at.first) * t + 1); if (l > 0) drawRect(dmShades[l - 1], o, Size(w + 0.3f, t - 2)); if (x.date == p.date) drawRect(c.ink, o, Size(w, t - 2), style = Stroke(1.5.dp.toPx())) }
    }
    Marks { dmShades.forEachIndexed { k, col -> Tag(col, "D$k", "", true) } }; Small("January on the left, December on the right. Tap a week to read it.")
    Text("Map and discussion of ${p.date.format(dayYear)}", color = c.s1, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable { open(p.date) }.padding(vertical = 10.dp))
    val levels = weeks.map { if (own) model[it.date] ?: 0 else it.level }
    Cells("", "Weeks", "Share", "Longest", head = true)
    for (l in 1..5) { val n = levels.count { it >= l }; var most = 0; var now = 0; levels.forEach { if (it >= l) { now++; most = maxOf(most, now) } else now = 0 }; Cells("D${l - 1}" + if (l < 5) " or worse" else "", "$n", "${num(100f * n / levels.size, 0)}%", if (most == 0) "-" else "$most weeks") }
    if (model.size > 100) Small("The two are within one class of each other in ${num(100f * weeks.count { w -> model[w.date]?.let { kotlin.math.abs(it - w.level) <= 1 } == true } / model.size, 0)}% of the weeks.")
}
