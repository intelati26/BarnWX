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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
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
 * The rain is URMA's, six hours at a time: radar corrected by gauges and checked at the river forecast centers. NOAA is not told which square is wanted.
 */
object Drought {
    const val COUNTY = "drought_county_key"
    private const val SINCE = "2018-12-01"                    // the archive has every day from then on at the latest
    val first: LocalDate = LocalDate.parse(SINCE)
    const val BACK = Rarity.DAYS
    /** MB for a day of radar rain, about: less in the south, up to 2.4 at the Canadian border. */
    const val MB = 1.5f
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

    /** The station is another: the county and the radar rain are looked up again. */
    fun moved(db: Db) { dir = File(db.folder, "nearby"); monitor().delete(); gauge().delete(); weeks = emptyList(); radar = emptyMap(); county = ""; said = "" }

    /** The Monitor's file: a line a week with the share of the county in D0 or worse, D1 or worse and so on. */
    fun parse(lines: List<String>): Pair<String, List<Week>> {
        val head = lines.firstOrNull().orEmpty().split(','); val at = listOf("MapDate", "County", "State", "D0", "D1", "D2", "D3", "D4").map { head.indexOf(it) }; if (-1 in at) throw IOException("the Drought Monitor sent something unexpected")
        val rows = lines.drop(1).map { it.split(',') }.filter { it.size == head.size }; if (rows.isEmpty()) throw IOException("the Drought Monitor has nothing for this county")
        return "${rows[0][at[1]]}, ${rows[0][at[2]]}" to rows.map { r -> Week(LocalDate.parse(r[at[0]], DateTimeFormatter.BASIC_ISO_DATE), at.drop(3).count { r[it].toFloat() >= 50f }) }.sortedBy { it.date }
    }
    /** The weeks of both, a newer number for a week in place of the older one; null when the two are not laid out alike. */
    fun merge(had: List<String>, new: List<String>): List<String>? { parse(new); if (had.firstOrNull() != new[0]) return null
        fun rows(l: List<String>) = l.drop(1).filter { it.length > 9 && it[8] == ',' }.associateBy { it.take(8) }
        return listOf(new[0]) + (rows(had) + rows(new)).toSortedMap(reverseOrder()).values }
    private fun read(lines: List<String>) { val (name, all) = parse(lines); county = name; weeks = all }

    private suspend fun job(name: String, block: suspend () -> Unit) { if (busy.isNotEmpty()) return
        busy = name; said = ""
        try { tried({ said = "Not fetched: $it" }) { withContext(Dispatchers.IO) { one.withLock { block() } } } } finally { busy = "" } }

    suspend fun fetch(db: Db) = job("Fetching the Drought Monitor") {
        val fips = Settings.get(db.sql, COUNTY) ?: run {
            val (lat, lon) = Live.position(db.sql) ?: throw IOException("Ambient gave no position for the station")
            val p = Today.fetch("https://api.weather.gov/points/${Alerts.round(lat, lon)}").use { Json.parseToJsonElement(it.reader().readText()).jsonObject }["properties"]!!.jsonObject
            fips(p["county"]!!.jsonPrimitive.content.substringAfterLast('/'))?.also { Settings.set(db.sql, COUNTY, it) } ?: throw IOException("the weather service gave no county")
        }
        val now = LocalDate.now(); val us = DateTimeFormatter.ofPattern("M/d/yyyy")
        fun since(d: LocalDate) = ask("https://usdmdataservices.unl.edu/api/CountyStatistics/GetDroughtSeverityStatisticsByAreaPercent?aoi=$fips&startdate=${d.format(us)}&enddate=${now.format(us)}&statisticsType=1", "text/csv")?.use { it.bufferedReader().readLines() } ?: throw IOException("the Drought Monitor has nothing for this county")
        // later only the newest weeks are asked for; everything again when their layout is not that of the ones kept
        val had = if (weeks.isEmpty() || !monitor().isFile) emptyList() else monitor().readLines()
        val all = (if (had.isEmpty()) null else merge(had, since(weeks.last().date.minusDays(21)))) ?: since(LocalDate.of(2000, 1, 1))
        read(all); monitor().swap(all.joinToString("\n").toByteArray())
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

    /** The four ends of six hours, UTC, that lie closest to [d]: right at midnight in Central winter, at most two hours off elsewhere. */
    fun quarters(d: LocalDate, z: java.time.ZoneId = zone): List<Long> { val a = Math.floorDiv(d.atStartOfDay(z).toEpochSecond() + 3 * 3600, 6 * 3600L) * 6 * 3600; return (1..4).map { a + it * 6 * 3600L } }

    /** Radar rain for [days], four files a day, of each only the part up to the station's rows. What is there is kept when one fails. */
    suspend fun fill(db: Db, days: List<LocalDate>) = job("Fetching radar rain") {
        val (lat, lon) = Live.position(db.sql) ?: throw IOException("Ambient gave no position for the station"); var none = 0
        val (row, col) = Area.cell(lat, lon, Noaa.X0, Noaa.X1, Noaa.NX, Noaa.Y1, Noaa.Y0, Noaa.NY) ?: throw IOException("NOAA's rain maps cover the lower 48 states only"); dir!!.mkdirs()
        days.forEachIndexed { k, d -> busy = "Fetching radar rain, ${k + 1} of ${days.size}"
            val got = coroutineScope { quarters(d).map { t -> async(Dispatchers.IO) { ensureActive(); try { Noaa.rain(Noaa.HOST, t, row, col) } catch (e: IOException) { delay(1500); Noaa.rain(Noaa.HOST, t, row, col) } } }.awaitAll() }
            if (null in got) none++ else { radar = radar + (d.toEpochDay() to got.sumOf { it!!.toDouble() }.toFloat()); gauge().swap(radar.entries.joinToString("") { "${it.key},${it.value}\n" }.toByteArray()) } }
        if (none > 0) said = "$none of ${days.size} days are not in NOAA's archive"
    }

    private val states = "AL01 AK02 AZ04 AR05 CA06 CO08 CT09 DE10 DC11 FL12 GA13 HI15 ID16 IL17 IN18 IA19 KS20 KY21 LA22 ME23 MD24 MA25 MI26 MN27 MS28 MO29 MT30 NE31 NV32 NH33 NJ34 NM35 NY36 NC37 ND38 OH39 OK40 OR41 PA42 RI44 SC45 SD46 TN47 TX48 UT49 VT50 VA51 WA53 WV54 WI55 WY56".split(' ').associate { it.take(2) to it.drop(2) }
    /** weather.gov's name of a county, "KSC183", as the number the Monitor uses, "20183". */
    fun fips(zone: String): String? = if (!Regex("[A-Z]{2}C\\d{3}").matches(zone)) null else states[zone.take(2)]?.let { it + zone.drop(3) }
}

// the Drought Monitor's own colors
internal val dmShades = listOf(Color(0xFFFFFF00), Color(0xFFFCD37F), Color(0xFFFFAA00), Color(0xFFE60000), Color(0xFF730000))
internal val dmWords = listOf("Not dry", "Abnormally dry (D0)", "Moderate drought (D1)", "Severe drought (D2)", "Extreme drought (D3)", "Exceptional drought (D4)")
/** A share of years in words: "Drier than 82% of years". */
private fun rank(share: Float, less: String, more: String) = if (share.isNaN()) "Too few days to say" else if (share < 50) "$less than ${num(100 - share, 0)}% of years" else "$more than ${num(share, 0)}% of years"
/** The windows compared, in days; the first is the one shown large and over the year. */
private val windows = listOf(Rarity.DAYS, 91, 182, 364)
private val dayYear = DateTimeFormatter.ofPattern("d MMM yyyy"); private val justDay = DateTimeFormatter.ofPattern("d MMM")
private const val YEAR = 365

/** Drought at the station: what the Drought Monitor says of the county, and how rare the station's last weeks of rain and heat are for the date. */
@Composable
fun DroughtPage(h: Home) {
    val c = look(); val scope = rememberCoroutineScope(); val mine = remember(h) { Past.mine(h.days) }; var ready by remember { mutableStateOf(false) }
    LaunchedEffect(h) { Nearby.load(h.db); Drought.load(h.db); ready = true; Drought.freshen(h.db); Nearby.sites.firstOrNull { it.first in Nearby.records }?.let { Nearby.freshen(it.first) } }
    val near = Nearby.sites.firstNotNullOfOrNull { Nearby.records[it.first] }; val radar = Drought.radar; val weeks = Drought.weeks
    val worked = figured(mine, near, radar) { (if (near == null) emptyList() else windows.mapNotNull { n -> Rarity.run(mine, near, radar, n) }) to true }; val runs = worked?.first.orEmpty(); val run = runs.firstOrNull()
    @Composable fun act(text: String, go: suspend () -> Unit) { val free = Drought.busy.isEmpty() && Nearby.busy == null; Text(text, color = if (free) c.s1 else c.soft, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable(free) { scope.launch { go() } }.padding(vertical = 10.dp)) }
    var map by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Long?>(null) }          // the week whose map is open; -1 for the newest
    map?.let { m -> DroughtMapPage(h, if (m < 0) null else LocalDate.ofEpochDay(m)) { map = null }; return }
    Page {
        if (!ready) { Text("Reading stored records", color = c.soft, fontSize = 13.sp, modifier = Modifier.padding(8.dp)); return@Page }
        if (Drought.busy.isNotEmpty() || Drought.said.isNotEmpty()) Text(Drought.busy.ifEmpty { Drought.said }, color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
        Card {
            Head("Drought Monitor", weeks.lastOrNull()?.let { "map of ${it.date.format(dayYear)}" } ?: "")
            if (weeks.isEmpty()) {
                Brief("Every week since 2000 for your county, about 125 KB. Your location, rounded to about ${Show.FAR.words(7f)}, goes once to weather.gov.", "That finds the county, and the U.S. Drought Monitor is told only the county.")
                act("Get the history") { Drought.fetch(h.db) }
            } else {
                Status(Drought.county, weeks.last().level)
                val since = weeks.takeLastWhile { (it.level >= 2) == (weeks.last().level >= 2) }
                Small((if (weeks.last().level >= 2) "In drought" else "Out of drought") + " for ${since.size} weeks. The class that covers at least half of the county; if you live near its edge, it may be the next one over.")
            }
        }
        Card {
            Head("Map and discussion"); Small("Any week since 2000, 0.1 to 0.5 MB each. Nothing about you is sent.")
            act("Open the map") { map = -1 }
        }
        Card {
            Head("Last six weeks", run?.let { "to ${it.date(it.size - 1).format(justDay)}" } ?: "")
            if (near == null) {
                val s = Nearby.sites.firstOrNull()
                if (s == null) Small("No long-term station is known near you. Choose one in Settings, under Climate average.")
                else { Small("To say how rare your rain and heat are for the date it needs a long record. ${s.second}: about 1 MB from ACIS, the climate service behind NOAA's stations, which is told the station, not where you are."); Nearby.said?.takeIf { it.first == s.first }?.let { Small(it.second) }; act(if (Nearby.busy == s.first) "Downloading" else "Download") { Nearby.fetch(s.first) } }
            } else if (worked == null) Wait()
            else if (run == null) Small("The record of the nearest long-term station is too short to say what is usual.")
            else {
                val i = run.size - 1
                Status("${Show.RAIN(run.rain.value[i], 2)} of rain", Rarity.level(run.rain.share[i]), rainText(run.rain.off(i)).let { if (it.isEmpty()) "" else "$it. " } + rank(run.rain.share[i], "Drier", "Wetter"))
                Status("Mean ${Show.TEMP(run.temp.value[i], 1)}. " + rank(run.temp.share[i], "Cooler", "Warmer"), -1, heatText(run.temp.off(i)))
                val dry = remember(run) { Rarity.since(run, run.rain) }; val warm = remember(run) { Rarity.since(run, run.temp) }
                dry?.let { s -> Text("${sinceText(s, "dry", "wet", LIKE_RAIN)}." + if (s.date != null && s.date >= DroughtMap.first) " See that week's map" else "", color = if (s.date != null && s.date >= DroughtMap.first) c.s1 else c.ink, fontSize = 13.sp, modifier = Modifier.clickable(s.date != null && s.date >= DroughtMap.first) { map = s.date!!.toEpochDay() }.padding(top = 6.dp)) }
                warm?.let { s -> Text("${sinceText(s, "cool", "warm", LIKE_TEMP)}.", color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)) }
                if (run.rain.share[i] <= 20 && run.temp.share[i] >= 80) Text("Dry and hot together: the ground loses water faster than the rain alone tells.", color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                Ranks(run)
                Cells("Ending ${run.date(i).format(justDay)}", "Rain", "Rank", "Temp", "Rank", head = true)
                fun share(v: Float) = if (v.isNaN()) "-" else "${num(v, 0)}%"
                fun apart(v: Float) = if (v.isNaN()) "-" else Show.GAP.off(v, 1)
                runs.forEach { x -> val k = x.size - 1; Cells("${(x.rain.days) / 7} weeks", Show.RAIN(x.rain.value[k], 1), share(x.rain.share[k]), apart(x.temp.off(k)), share(x.temp.share[k])) }
                Cells("6 weeks at the long-term station", Show.RAIN(run.nearRain.value[i], 1), share(run.nearRain.share[i]), apart(run.nearTemp.off(i)), share(run.nearTemp.share[i]))
                Small("Temp: ${Show.TEMP.short} from normal, the 1991\u20132020 average of the same weeks at ${near.name}. Rank: the share of years since 1961 with less rain, or cooler, in the same weeks there; 50% is the middle. Six weeks shows a dry spell early; the longer ones are closer to what the Drought Monitor calls drought. Your station's readings, then radar rain, then that station's. If the last line is far from your own, the difference may be the place or a sensor, not the weather.")
                val none = (maxOf(0, i - Drought.BACK + 1)..i).count { run.unknown[it] }; if (none > 0) Small("No rain is known for $none of the last ${Drought.BACK} days; they are left out, so the total may be short.")
                val gone = remember(mine, radar) { Drought.missing(mine) }
                if (gone.isNotEmpty()) { Small("Your gauge has no whole day of rain for ${gone.size} of the last ${Drought.BACK} days. NOAA's radar rain, corrected by gauges, can stand in: about ${num(gone.size * Drought.MB, 0)} MB. Keep this page open."); act("Get radar rain for ${gone.size} days") { Drought.fill(h.db, gone) } }
            }
        }
        LaunchedEffect(h, near, radar) { SixWeeks.update(h) }
        if (h.days.any { !it.rain.isNaN() || it.gaugeOff }) GaugeCard(h) { text, go -> act(text, go) }
        if (weeks.isNotEmpty()) Card { History(weeks, run) { map = it.toEpochDay() } }
    }
}

@Composable
private fun Status(what: String, level: Int, name: String = dmWords[level]) {
    val c = look()
    Row(Modifier.padding(top = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        if (level >= 0) Canvas(Modifier.size(14.dp)) { if (level > 0) drawRect(dmShades[level - 1]); drawRect(c.soft, style = Stroke(1.dp.toPx())) }
        Text((if (level >= 0) "  " else "") + name, color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    }
    Text(what, color = c.ink, fontSize = 14.sp)
}

/** A year of both ranks, day by day. */
@Composable
private fun Ranks(run: Rarity.Run) {
    val c = look(); val at = remember(run) { mutableStateOf<Int?>(null) }; val n = minOf(YEAR, run.size); val a = run.size - n; val i = a + (at.value ?: (n - 1))
    Marks { Tag(c.s1, "Rain", "${num(run.rain.share[i], 0)}%"); Tag(c.s2, "Temperature", "${num(run.temp.share[i], 0)}%" + if (run.temp.off(i).isNaN()) "" else ", ${Show.GAP.off(run.temp.off(i), 1)}"); Text("six weeks to ${run.date(i).format(dayYear)}", color = c.soft, fontSize = 12.sp) }
    Frame(n, listOf(0f, 100f), (0 until n).filter { run.date(a + it).dayOfMonth == 1 }.map { it to run.date(a + it).format(DateTimeFormatter.ofPattern("MMM")) }, at, "%", true, 190) { x, y, _ ->
        drawLine(c.soft, Offset(x(0), y(50f)), Offset(x(n - 1), y(50f)), 1.dp.toPx())
        curve(run.temp.share.copyOfRange(a, a + n), c.s2, 2f, x, y); curve(run.rain.share.copyOfRange(a, a + n), c.s1, 2f, x, y)
    }
}

/** The six weeks for the front page: worked out in the background when a day has ended or a record was fetched, and kept until then. */
object SixWeeks {
    var run by mutableStateOf<Rarity.Run?>(null)
        private set
    /** Whether there is something to say. */
    val told get() = run?.let { r -> r.size > 0 && !(r.rain.share[r.size - 1].isNaN() && r.temp.share[r.size - 1].isNaN()) } == true
    private var made: List<Any?> = emptyList()
    suspend fun update(h: Home) {
        Nearby.load(h.db); Drought.load(h.db)
        val near = Nearby.sites.firstNotNullOfOrNull { Nearby.records[it.first] }; val on = listOf(LocalDate.now(zone), h.days.size, h.days.firstOrNull { it.end <= h.last }?.day, near, Drought.radar, Gauge.spans)
        if (near != null && h.days.isNotEmpty()) withContext(Dispatchers.Default) { Past.mine(h.days) }.let { mine -> withContext(Dispatchers.IO) { Gauge.look(h.db.sql, mine, near, Drought.radar) } }
        if (on == made) return
        run = if (near == null || h.days.isEmpty()) null else withContext(Dispatchers.Default) { Rarity.run(Past.mine(h.days), near, Drought.radar) }; made = on
    }
}
/** "+5.0\u00B0F warmer than normal". */
internal fun heatText(v: Float) = if (v.isNaN()) "Temperature" else if (Show.GAP.n(v, 1) == "0.0") "Normal temperature" else "${off(Show.GAP.to(v), 1)}${Show.TEMP.short} ${if (v > 0) "warmer" else "cooler"} than normal"
internal fun rainText(v: Float) = if (v.isNaN()) "" else if (kotlin.math.abs(v) < 0.05f) "Normal rain" else "${Show.RAIN(kotlin.math.abs(v), 1)} ${if (v < 0) "below" else "above"} normal"
/** Six weeks this near each other count as alike: degrees Fahrenheit and inches. */
internal const val LIKE_TEMP = 0.5f
internal const val LIKE_RAIN = 0.1f
/** "wettest since 2015"; against the year before, "as warm as last year" or "last year was warmer". [low] and [high] are "dry" and "wet", or "cool" and "warm". */
internal fun lately(s: Rarity.Since, low: String, high: String, like: Float, date: String = "", today: LocalDate = LocalDate.now(zone)): String {
    val word = if (s.less) low else high; val stem = when (word) { "dry" -> "dri"; "wet" -> "wett"; else -> word }
    val then = s.date?.let { if (it.year == today.year - 1) "last year" else "${it.year}" }
    return (if (then != null && s.back == 1) (if (s.apart < like) "as $word as $then" else "$then was ${stem}er") else "${stem}est$date " + if (then != null) "since ${s.from}" else "in the record used, from ${s.from}") +
        if (s.gaps > 0) ", ${s.gaps} ${if (s.gaps == 1) "year" else "years"} unknown" else ""
}
/** The same as a sentence: "Driest for the date since 2012". */
internal fun sinceText(s: Rarity.Since, low: String, high: String, like: Float) = lately(s, low, high, like, " for the date").replaceFirstChar { it.uppercase() }
/** The front card's two lines, each what it is and, in brackets, since when: "+3.2\u00B0F compared to 1991\u20132020" and "as warm as last year". The years stand once, on the first line that is a difference. */
internal fun weekLines(run: Rarity.Run, today: LocalDate = LocalDate.now(zone)): Pair<Pair<String, String>?, Pair<String, String>?> {
    val i = run.size - 1; val t = run.temp.off(i); val r = run.rain.off(i); val than = " compared to 1991\u20132020"; val apart = !t.isNaN() && Show.GAP.n(t, 1) != "0.0"
    fun tail(s: Rarity.Since?, low: String, high: String, like: Float) = s?.let { lately(it, low, high, like, today = today) } ?: ""
    val temp = if (run.temp.share[i].isNaN()) null else (if (apart) "${off(Show.GAP.to(t), 1)}${Show.TEMP.short}$than" else heatText(t)) to tail(Rarity.since(run, run.temp), "cool", "warm", LIKE_TEMP)
    val wet = tail(Rarity.since(run, run.rain), "dry", "wet", LIKE_RAIN)
    val rain = if (run.rain.share[i].isNaN()) null else (if (r.isNaN()) "${Show.RAIN(run.rain.value[i], 1)} of rain" else if (kotlin.math.abs(r) < 0.05f) rainText(r) else (if (r < 0) "\u2212" else "+") + Show.RAIN(kotlin.math.abs(r), 1) + (if (wet.isEmpty()) " of rain" else "") + if (temp != null && apart) "" else than) to wet
    return temp to rain
}

/** Keeps the six weeks, and the check of the rain gauge that goes with them, up to date, whether their card is shown or not. */
@Composable
fun SixWeeksKeep(h: Home) {
    // the long-term station's last days, once a day: the gauge is compared with them
    LaunchedEffect(h) { SixWeeks.update(h); Nearby.sites.firstOrNull { it.first in Nearby.records }?.let { val had = Nearby.records[it.first]; Nearby.freshen(it.first); if (Nearby.records[it.first] !== had) SixWeeks.update(h) } }
}

/** On the front page once a long-term record is stored. */
@Composable
fun SixWeeksCard(open: () -> Unit) {
    val run = SixWeeks.run ?: return; val i = run.size - 1; val c = look(); if (run.rain.share[i].isNaN() && run.temp.share[i].isNaN()) return
    val (temp, rain) = remember(run, Units.celsius, Units.metric) { weekLines(run) }; val level = Rarity.level(run.rain.share[i])
    @Composable fun Line(x: Pair<String, String>) = Text(androidx.compose.ui.text.buildAnnotatedString { append(x.first); if (x.second.isNotEmpty()) { pushStyle(androidx.compose.ui.text.SpanStyle(color = c.soft, fontSize = 13.sp, fontWeight = FontWeight.Normal)); append(" (${x.second})"); pop() } }, color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    Card(Modifier.clickable(onClick = open)) {
        Row(Modifier.fillMaxWidth()) { Text("Last six weeks", color = c.soft, fontSize = 12.sp, modifier = Modifier.weight(1f)); Text("to ${run.date(i).format(justDay)}", color = c.soft, fontSize = 11.sp) }
        temp?.let { Line(it) }
        rain?.let { Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            if (level > 0) Canvas(Modifier.padding(end = 6.dp).size(12.dp)) { drawRect(dmShades[level - 1]); drawRect(c.soft, style = Stroke(1.dp.toPx())) }
            Line(it) } }
    }
}

/** Every week since 2000 as a square: a row a year. */
@Composable
private fun History(weeks: List<Week>, run: Rarity.Run?, open: (LocalDate) -> Unit) {
    val c = look(); val m = rememberTextMeasurer(); var rain by remember { mutableStateOf(false) }; var picked by remember { mutableStateOf<LocalDate?>(null) }
    val model = remember(weeks, run) { if (run == null) emptyMap() else weeks.mapNotNull { w -> run.index(w.date)?.let { i -> run.rain.share[i].takeIf { !it.isNaN() }?.let { w.date to it } } }.toMap() }; val own = rain && run != null
    Head("Week by week since ${weeks.first().date.year}")
    if (run != null) Scroller { Choice("Drought Monitor", !own) { rain = false }; Choice("Six weeks of rain", own) { rain = true } }
    val by = remember(weeks) { weeks.associateBy { it.date.year to (it.date.dayOfYear - 1) / 7 } }; val years = weeks.last().date.year - weeks.first().date.year + 1; val top = weeks.last().date.year
    val p = picked?.let { d -> weeks.firstOrNull { it.date == d } } ?: weeks.last()
    Small("${p.date.format(dayYear)}: ${dmWords[p.level]}" + (model[p.date]?.let { ". Six weeks of rain: ${rank(it, "drier", "wetter")}" } ?: "")); val style = TextStyle(fontSize = 9.sp, color = c.soft)
    Canvas(Modifier.fillMaxWidth().padding(vertical = 6.dp).height((years * 13).dp).pointerInput(weeks) { val left = 30.dp.toPx(); detectTapGestures { o -> by[(top - (o.y / 13.dp.toPx()).toInt()) to ((o.x - left) / ((size.width - left) / 53)).toInt()]?.let { picked = it.date } } }) {
        val left = 30.dp.toPx(); val w = (size.width - left) / 53; val t = 13.dp.toPx()
        for (k in 0 until years) { val s = m.measure("${top - k}", style); drawText(s, topLeft = Offset(0f, k * t + (t - s.size.height) / 2)); drawLine(c.grid, Offset(left, (k + 1) * t), Offset(size.width, (k + 1) * t), 0.5.dp.toPx()) }
        by.forEach { (at, x) -> val l = if (own) model[x.date]?.let(Rarity::level) ?: 0 else x.level; val o = Offset(left + at.second * w, (top - at.first) * t + 1); if (l > 0) drawRect(dmShades[l - 1], o, Size(w + 0.3f, t - 2)); if (x.date == p.date) drawRect(c.ink, o, Size(w, t - 2), style = Stroke(1.5.dp.toPx())) }
    }
    PictureLine()
    val names = listOf("Driest 30%", "20%", "10%", "5%", "2%")
    Marks { dmShades.forEachIndexed { k, col -> Tag(col, if (own) names[k] else "D$k", "", true) } }; Small("January on the left, December on the right. Tap a week to read it.")
    Text("Map and discussion of ${p.date.format(dayYear)}", color = c.s1, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable { open(p.date) }.padding(vertical = 10.dp))
    val levels = weeks.map { if (own) model[it.date]?.let(Rarity::level) ?: 0 else it.level }
    Cells("", "Weeks", "Share", "Longest", head = true)
    for (l in 1..5) { val n = levels.count { it >= l }; var most = 0; var now = 0; levels.forEach { if (it >= l) { now++; most = maxOf(most, now) } else now = 0 }; Cells(if (own) (if (l == 1) names[0] else "Driest ${names[l - 1]}") else "D${l - 1}" + if (l < 5) " or worse" else "", "$n", "${num(100f * n / levels.size, 0)}%", if (most == 0) "-" else "$most weeks") }
    if (model.size > 100) Small("The two are within one class of each other in ${num(100f * weeks.count { w -> model[w.date]?.let { kotlin.math.abs(Rarity.level(it) - w.level) <= 1 } == true } / model.size, 0)}% of the weeks.")
}
