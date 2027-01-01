package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Home for people without a station of their own: the hourly reports of an airport, the newest from the Aviation Weather Center and all others from the Iowa Environmental Mesonet (IEM). No key is needed, and where the user is
 * is never asked: they give a state or an airport code. The reports are stored like a station's readings, so every page works on them, with the sensors an airport has.
 * One database holds one station: an airport can only be chosen while nothing else is stored, and leaving it removes its readings, which can be fetched again.
 */
object Airport {
    private const val HOME = "home_station"
    private const val HOST = "https://mesonet.agron.iastate.edu"
    const val STEP = 3600L
    /** A report is out within about 10 minutes of its time, so one of up to this many seconds ago can still be the newest. */
    const val LATE = 6000L
    private const val PART = 120 * 86400L                      // asked for at once: about 200 KB
    private const val FIRST = 30 * 86400L                      // the newest, stored and shown before anything older

    /** [rain]: whether its reports can hold hourly rain, which IEM only has for the United States; elsewhere it writes 0, which would pass for dry. */
    class Site(val id: String, val name: String, val lat: Double, val lon: Double, val rain: Boolean, val begin: LocalDate) {
        fun text() = listOf(id, name, "$lat", "$lon", if (rain) "rain" else "", "$begin").joinToString("\t")
    }
    internal fun site(text: String): Site? = text.split('\t').let { p -> runCatching { Site(p[0], p[1], p[2].toDouble(), p[3].toDouble(), p[4] == "rain", LocalDate.parse(p[5])) }.getOrNull() }

    /** The airport that is home, or null: then the readings are the user's own station's. */
    fun home(db: Sql): Site? = Settings.get(db, HOME)?.let(::site)
    /** The station the settings of a backup name. */
    fun named(settings: List<Pair<String, String>>): String? = settings.firstOrNull { it.first == HOME }?.second?.let(::site)?.id

    /** Blocking. The nearest climate station is found here on the device, as for a station of one's own. */
    fun choose(db: Sql, s: Site) { check(home(db) == null && db.query("SELECT 1 FROM obs LIMIT 1") { !it.next() }) { "there are readings here already" }; Settings.set(db, HOME, s.text()); Climate.locate(db, s.lat, s.lon) }

    /** Blocking; see [Live.alone]. Takes away the airport, its readings, and whatever was found out for its place. */
    fun leave(db: Db) {
        val sql = db.sql; if (home(sql) == null) return          // never the user's own readings
        sql.transaction {
            listOf("obs", "daily", "urma").forEach { sql.exec("DELETE FROM $it") }
            sql.exec("DELETE FROM meta WHERE k IN ('asked_to', 'gaps')")
            listOf(HOME, Live.START, Climate.CHOSEN, Climate.NEAR, Area.CELL, Area.MODEL, Alerts.ZONE, Alerts.NAME, Drought.COUNTY, Forecast.GRID, Forecast.KEPT, Gauge.OFF, Gauge.FINE, "backup_at").forEach { Settings.remove(sql, it) }
        }
        Drought.moved(db); Today.moved(); Neighbors.moved()
    }

    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /** IEM's lines as readings in Field order. Rain comes as each hour's own; it is added up from midnight, as a station's day counter does, so [lines] has to begin with a day. A report at midnight has the last hour of the day before. */
    fun parse(lines: List<String>, rain: Boolean, zone: ZoneId): List<Pair<Long, Array<Long?>>> {
        val head = lines.firstOrNull().orEmpty().split(','); if (head.first() != "station" || "tmpf" !in head) throw IOException("IEM sent something unexpected")
        var day: LocalDate? = null; var sum = 0.0
        return lines.drop(1).mapNotNull { l ->
            val p = l.split(','); if (p.size != head.size) return@mapNotNull null
            val t = runCatching { LocalDateTime.parse(p[head.indexOf("valid")], STAMP).toEpochSecond(ZoneOffset.UTC) }.getOrNull() ?: return@mapNotNull null
            t to { name: String -> p.getOrNull(head.indexOf(name))?.toDoubleOrNull() }
        }.distinctBy { it.first }.sortedBy { it.first }.map { (t, v) ->
            val d = Daily.dayOf(t - 1, zone); if (d != day) { day = d; sum = 0.0 }
            v("p01i")?.takeIf { it >= 0.005 }?.let { sum += it }          // less is a trace
            val row = arrayOfNulls<Long>(Field.entries.size); fun put(f: Field, x: Double?) { if (x != null) row[f.ordinal] = Math.rint(x * f.scale).toLong() }
            put(Field.TEMP, v("tmpf")); put(Field.DEW, v("dwpf")); put(Field.RH, v("relh")); put(Field.DIR, v("drct")); put(Field.WIND, v("sknt")?.let { it * 1.150779 }); put(Field.GUST, v("gust")?.let { it * 1.150779 })
            put(Field.PRES, v("alti")?.let { it * 33.8639 } ?: v("mslp")); if (rain) put(Field.RDAY, sum)          // the altimeter setting: every airport sends it
            t to row
        }
    }

    /** Fetches and stores the reports from the start of the day of [from] up to [to]; returns how many were new. Hours already stored are written again: a late report changes the rain total of those after it. */
    private suspend fun take(db: Sql, s: Site, from: Long, to: Long): Int {
        val start = Daily.dayOf(from, zone).atStartOfDay(zone).toEpochSecond(); val lines = lines(db, s, start, to)
        return withContext(Dispatchers.IO) { Store.add(db, parse(lines, s.rain, zone).filter { it.first != start }, over = true) }          // one at the very start would need the rain of the day before
    }
    /** The reports between two times, without storing them and without their rain. */
    internal suspend fun reports(db: Sql, s: Site, from: Long, to: Long) = lines(db, s, from, to).let { withContext(Dispatchers.Default) { parse(it, false, zone) } }
    /**
     * The wind and pressure of every five minutes between two times, which large airports in the United States have; none for the others.
     * They come from IEM: the Weather Service had only a third of them when both were tried. The temperatures with them, if any, are whole degrees Celsius, so they are left out.
     */
    internal suspend fun fast(db: Sql, s: Site, from: Long, to: Long): List<Pair<Long, Array<Long?>>> {
        if (!s.rain) return emptyList()
        val lines = lines(db, s, from, to, 1); return withContext(Dispatchers.Default) { parse(lines, false, zone).onEach { (_, row) -> for (f in listOf(Field.TEMP, Field.DEW, Field.RH)) row[f.ordinal] = null } }
    }
    /** [type]: 3 for the hourly reports, 1 for those of every five minutes; an extra, so these are tried again only after no answer at all, not after a refusal. */
    private suspend fun lines(db: Sql, s: Site, start: Long, to: Long, type: Int = 3): List<String> {
        val q = "/cgi-bin/request/asos.py?station=${URLEncoder.encode(s.id, "UTF-8")}&data=tmpf,dwpf,relh,drct,sknt,gust,mslp,alti,p01i&tz=UTC&format=onlycomma&latlon=no&missing=empty&trace=0.0001&direct=no&report_type=$type" +
            "&sts=${Instant.ofEpochSecond(start)}&ets=${Instant.ofEpochSecond(to / 60 * 60 + 60)}"
        return (ask(db, q, if (type == 1) 2 else 3) ?: throw IOException("IEM does not know this airport")).lines()
    }

    private const val CENTER = "https://aviationweather.gov"
    /** The Aviation Weather Center sends at most this many reports at once, the newest; this far back they fit, with three an hour. */
    private const val FULL = 400
    const val RECENT = 4 * 86400L

    /** The Aviation Weather Center's reports as lines like IEM's, so that [parse] reads both. [minute]: only the hourly report, which comes at about this minute and is the one IEM sends; the others repeat its rain. Null: all of them. */
    internal fun center(text: String, code: String, minute: Int?): List<String> = try {
        val all = Json.parseToJsonElement(text).jsonArray.map { it.jsonObject }.filter { it.text("icaoId") == code }; if (all.size >= FULL) throw IOException("more reports than are sent at once")
        fun off(t: Long) = Math.floorMod(t / 60 - minute!! + 30, 60L).toInt() - 30          // minutes after the usual one
        val kept = all.mapNotNull { o -> o.text("obsTime")?.toLongOrNull()?.let { it to o } }.let { l -> if (minute == null) l else
            l.filter { (t, o) -> o.text("metarType") != "SPECI" && kotlin.math.abs(off(t)) <= 5 }.groupBy { (t, _) -> (t / 60 - off(t)) / 60 }.values.map { same -> same.minBy { (t, _) -> kotlin.math.abs(off(t)) } } }
        // large airports in the United States measure whole degrees Fahrenheit and send them as tenths Celsius; one that measures tenths soon sends some that are none of those
        fun isWhole(c: Double) = Math.abs((Math.rint(c * 1.8 + 32) - 32) / 1.8 - c) <= 0.0501
        val whole = all.flatMap { listOf(it.text("temp"), it.text("dewp")) }.mapNotNull { it?.toDoubleOrNull() }.filter { it != Math.rint(it) }.all(::isWhole)
        listOf("station,valid,tmpf,dwpf,relh,drct,sknt,gust,mslp,alti,p01i") + kept.map { (t, o) ->
            fun v(k: String) = o.text(k)?.toDoubleOrNull()
            fun f(c: Double) = (c * 1.8 + 32).let { if (whole && isWhole(c)) Math.rint(it) else it }
            fun e(f: Double) = ((f - 32) / 1.8).let { Math.exp(17.625 * it / (243.04 + it)) }
            val temp = v("temp")?.let(::f); val dew = v("dewp")?.let(::f)
            val inches = Regex(" A(\\d{4})\\b").find(o.text("rawOb").orEmpty().substringBefore(" RMK"))?.let { it.groupValues[1].toInt() / 100.0 } ?: v("altim")?.let { it / 33.8639 }
            listOf(code, STAMP.format(LocalDateTime.ofEpochSecond(t, 0, ZoneOffset.UTC)), temp, dew, if (temp != null && dew != null) 100 * e(dew) / e(temp) else null, v("wdir"), v("wspd"), v("wgst"), v("slp"), inches,
                v("precip")?.let { if (it < 0.0075) 0.0001 else it }).joinToString(",") { it?.toString().orEmpty() } }          // it writes a trace as 0.005
    } catch (e: CancellationException) { throw e } catch (e: RuntimeException) { throw IOException("the Aviation Weather Center sent something unexpected") }

    /** The reports since [from], from the Aviation Weather Center; null when it does not have them, and IEM is to be asked. */
    private suspend fun center(db: Sql, s: Site, from: Long, now: Long, minute: Int?): List<String>? = withContext(Dispatchers.IO) {
        fun meta(k: String) = db.query("SELECT v FROM meta WHERE k = ?", k) { if (it.next()) it.getString(0) else null }
        val test = meta("center_server"); if (test == null && meta("airport_server") != null) return@withContext null          // set only by tests
        // IEM leaves out the K of the lower 48
        val code = if (s.id.length == 4) s.id else if (s.id.length == 3 && s.rain) "K${s.id}" else return@withContext null
        if (now - from > RECENT + 86400) return@withContext null
        try {
            val c = URI("${test ?: CENTER}/api/data/metar?ids=${URLEncoder.encode(code, "UTF-8")}&format=json&hours=${(now - from) / 3600 + 2}").toURL().openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 6_000; c.readTimeout = 20_000; c.setRequestProperty("User-Agent", "weather-app")
                if (c.responseCode == 200) center(c.inputStream.bufferedReader().use { it.readText() }, code, minute).takeIf { it.size > 1 } else null
            } finally { c.disconnect() }
        } catch (e: IOException) { null }
    }

    /** All the reports between two times of the last [RECENT] seconds, as [reports]: from the Aviation Weather Center, or from IEM when that has none. */
    internal suspend fun recent(db: Sql, s: Site, from: Long, to: Long, now: Long) =
        center(db, s, from, now, null)?.let { l -> withContext(Dispatchers.Default) { parse(l, false, zone).filter { it.first in from..to } } }?.takeIf { it.isNotEmpty() } ?: reports(db, s, from, to)

    /** As [take], up to now and from the Aviation Weather Center; null when its newest hourly report is missing or old, so that IEM is asked. At which minute the hourly report comes, the stored ones tell. */
    private suspend fun takeNew(db: Sql, s: Site, from: Long, now: Long): Int? {
        val start = Daily.dayOf(from, zone).atStartOfDay(zone).toEpochSecond()
        val minute = withContext(Dispatchers.IO) { db.query("SELECT t FROM obs ORDER BY t DESC LIMIT 48") { c -> buildList { while (c.next()) add((c.getLong(0) / 60 % 60).toInt()) } } }
            .takeIf { it.size >= 24 }?.groupingBy { it }?.eachCount()?.maxBy { it.value }?.key ?: return null
        val rows = parse(center(db, s, start, now, minute) ?: return null, s.rain, zone).filter { it.first in start + 1..now }          // one at the very start would need the rain of the day before
        if (rows.isEmpty() || now - rows.last().first > LATE) return null
        return withContext(Dispatchers.IO) { Store.add(db, rows, over = true) }
    }

    /** The newest reports, up to 30 days of them; a longer time before them is left to [fill]. */
    suspend fun update(db: Sql, s: Site, newest: Long?, now: Long): Int {
        val from = maxOf(newest ?: 0, now - FIRST)
        if (newest != null && newest < from) withContext(Dispatchers.IO) { Gaps.add(db, newest, from) }
        if (now - from <= RECENT) takeNew(db, s, from - 3 * STEP, now)?.let { return it }
        return take(db, s, from - 3 * STEP, now)          // a report can come in after the one that follows it
    }
    /** One part of the newest gap. */
    suspend fun fill(db: Sql, s: Site, gap: Pair<Long, Long>) { val from = maxOf(gap.first, gap.second - PART); take(db, s, from, gap.second); withContext(Dispatchers.IO) { Gaps.done(db, from, gap.second) } }

    /** Older reports, from the oldest stored one back to [back], or to the start of IEM's record. [alone] keeps other updates out while a part is stored. */
    suspend fun history(db: Sql, s: Site, oldest: Long, back: LocalDate?, say: (String) -> Unit, alone: suspend (suspend () -> Int) -> Int, changed: () -> Unit): String {
        val last = maxOf(back ?: s.begin, s.begin).atStartOfDay(zone).toEpochSecond(); var to = oldest; var added = 0
        if (withContext(Dispatchers.IO) { Live.end(db) } != null) to = last          // IEM's record can begin some time after the day it names
        while (to > last) {
            val from = maxOf(last, to - PART)
            added += Live.patient { alone { take(db, s, from, to) } }
            to = from; say("Back to ${Daily.dayOf(to, zone).format(dayName)}, $added reports added"); changed()
        }
        if (back == null || back <= s.begin) withContext(Dispatchers.IO) { Live.ended(db) }
        return "Done: $added reports added" + if (back == null || back <= s.begin) ". IEM has nothing before ${s.begin.format(dayName)}." else "."
    }

    /** What the user typed: a state's two letters give all its airports, a code gives one. */
    suspend fun find(db: Sql, typed: String): List<Site> {
        val code = typed.trim().uppercase()
        if (!Regex("[A-Z0-9]{2,4}").matches(code)) throw IOException("type a state's two letters or an airport's code")
        if (code.length == 2) {
            val all = ask(db, "/geojson/network/${code}_ASOS.geojson")?.let { read(it) { o -> state(o) } }.orEmpty()
            return all.ifEmpty { throw IOException("no airports for $code. For another country, type the airport's four-letter code") }
        }
        // IEM leaves out the K that codes in the lower 48 begin with
        val id = if (code.length == 4 && code[0] == 'K') code.drop(1) else code
        return ask(db, "/api/1/station/$id.json")?.let { read(it) { o -> one(o) } }.orEmpty().ifEmpty { throw IOException("IEM has no airport $code. Outside the United States codes have four letters, such as EGLL") }
    }
    private fun read(text: String, of: (JsonObject) -> List<Site>): List<Site> = try { of(Json.parseToJsonElement(text).jsonObject) } catch (e: RuntimeException) { throw IOException("IEM sent something unexpected") }
    private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    /** Tabs part the stored fields. */
    private fun site(p: JsonObject, id: String, name: String, lat: Double, lon: Double) =
        Site(id, name.replace('\t', ' ').trim(), lat, lon, p.text("country") == "US", p.text("archive_begin")?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.of(1990, 1, 1))
    private fun state(o: JsonObject) = o["features"]!!.jsonArray.map { it.jsonObject }.mapNotNull { f ->
        val p = f["properties"]!!.jsonObject; val at = (f["geometry"] as? JsonObject)?.get("coordinates")?.jsonArray ?: return@mapNotNull null
        if (p.text("online") != "true") null else site(p, p.text("sid")!!, p.text("sname")!!, at[1].jsonPrimitive.double, at[0].jsonPrimitive.double)
    }.sortedBy { it.name.uppercase() }
    private fun one(o: JsonObject) = o["data"]!!.jsonArray.map { it.jsonObject }.filter { it.text("network")!!.endsWith("ASOS") }.take(1)
        .map { site(it, it.text("id")!!, it.text("name")!!, it["latitude"]!!.jsonPrimitive.double, it["longitude"]!!.jsonPrimitive.double) }

    private var before = 0L
    /** One request at a time, a second apart, as IEM asks; null when it knows nothing of that name. */
    private suspend fun ask(db: Sql, path: String, most: Int = 3): String? = gate.withLock { withContext(Dispatchers.IO) {
        val test = db.query("SELECT v FROM meta WHERE k = 'airport_server'") { if (it.next()) it.getString(0) else null }          // set only by tests
        var tries = 0
        while (true) {
            if (test == null && before != 0L) delay(1200 - (System.nanoTime() - before) / 1_000_000)
            val (code, text) = try {
                val c = URI((test ?: HOST) + path).toURL().openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 6_000; c.readTimeout = 90_000; c.setRequestProperty("User-Agent", "weather-app")
                    c.responseCode.let { it to if (it == 200) c.inputStream.bufferedReader().use { r -> r.readText() } else "" }
                } finally { c.disconnect(); before = System.nanoTime() }
            } catch (e: IOException) {          // the first attempt is sometimes left unanswered, and the next one is not
                if (e is java.net.UnknownHostException || ++tries == most) throw IOException("no connection to IEM"); continue
            }
            if (code == 200) return@withContext text
            if (code == 404 || code == 422) return@withContext null
            if (most < 3 || ++tries == most) throw IOException(if (code == 429 || code == 503) "IEM is busy" else "IEM answered with error $code")
            if (test == null) delay(10_000L * tries)
        }
        @Suppress("UNREACHABLE_CODE") null
    } }
    private val gate = kotlinx.coroutines.sync.Mutex()
    private suspend fun <T> kotlinx.coroutines.sync.Mutex.withLock(block: suspend () -> T): T { lock(); try { return block() } finally { unlock() } }
}

/** In Settings while an airport is home. */
@Composable
fun AirportHome(db: Db, s: Airport.Site, changed: () -> Unit) {
    val c = look(); val scope = rememberCoroutineScope(); var sure by remember { mutableStateOf(false) }
    Text("${s.name} (${s.id})", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    Text(if (Live.busy) "Updating" else Live.said.ifEmpty { "Waiting for the first update" }, color = c.ink, fontSize = 14.sp)
    Text("An airport reports once an hour, a few minutes before the hour. The newest come from the Aviation Weather Center, older ones from the Iowa Environmental Mesonet (IEM). Both are told the airport, not where you are. " +
        if (s.rain) "Some small airports do not report rain; it then shows as 0." else "Rain is left out: IEM has it only for the United States.", color = c.soft, fontSize = 13.sp)
    if (sure) {
        Text("This removes the ${s.name} reports from this $deviceName. They can be downloaded again.", color = c.ink, fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button({ sure = false; scope.launch { Live.leave(db); changed() } }) { Text("Remove") }
            TextButton({ sure = false }) { Text("Keep") }
        }
    } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button({ Live.asked++ }, enabled = !Live.busy) { Text("Update now") }
        TextButton({ sure = true }) { Text("Change station") }
    }
}

/** For someone without a station: an airport by its code, or from a state's list. Only while nothing is stored. */
@Composable
fun AirportChoice(db: Db) {
    val c = look(); val scope = rememberCoroutineScope()
    var typed by remember { mutableStateOf("") }; var some by remember { mutableStateOf("") }
    var found by remember { mutableStateOf(emptyList<Airport.Site>()) }; var said by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }
    fun take(s: Airport.Site) { busy = true; scope.launch { try { withContext(Dispatchers.IO) { Airport.choose(db.sql, s) }; Live.asked++ } catch (e: Exception) { said = "Not stored: ${e.real().why}" } finally { busy = false } } }
    Text("Type your state's two letters to see its airports, or an airport's code. Your location is not asked for. Reports are hourly, without indoor, lightning or air quality sensors.", color = c.soft, fontSize = 13.sp)
    OutlinedTextField(typed, { typed = it.take(4) }, Modifier.fillMaxWidth(), label = { Text("State or airport code, such as IA or KDSM") }, singleLine = true)
    Button({ busy = true; said = "Looking"; found = emptyList(); some = ""; scope.launch { try { found = Airport.find(db.sql, typed); said = "" } catch (e: Exception) { said = "Not found: ${e.real().why}" } finally { busy = false } } }, enabled = !busy && typed.trim().length >= 2) { Text("Find airports") }
    if (said.isNotEmpty()) Text(said, color = c.ink, fontSize = 14.sp)
    if (found.size > 12) OutlinedTextField(some, { some = it }, Modifier.fillMaxWidth(), label = { Text("Search these ${found.size}") }, singleLine = true)
    found.filter { some.isBlank() || some.trim().uppercase() in "${it.name} ${it.id}".uppercase() }.forEach { s ->
        Text("${s.name} (${s.id})", color = c.s1, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clickable(enabled = !busy) { take(s) }.padding(vertical = 10.dp)) }
}
