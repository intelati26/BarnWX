package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import kotlin.math.*
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** One hour at the station and in URMA: [gap] is how much warmer the station was, F. [wind] is the station's, NaN without an anemometer; [dew] is how much higher its dew point was, NaN where one is missing. */
class AreaHour(val t: Long, val gap: Float, val wind: Float, val dew: Float = Float.NaN, /** The area's temperature. */ val area: Float = Float.NaN) {
    val at = Instant.ofEpochSecond(t).atZone(zone)
    val date: LocalDate = at.toLocalDate()
    val night = at.hour >= 21 || at.hour <= 6
    val afternoon = at.hour in 12..17
}

/**
 * The station against the area around it: NOAA's hourly URMA temperature and dew point for the 2.5 km square the station is in. Off until the user turns it on.
 * It comes from NOAA's own files on Amazon, a 400-mile row of squares at a time. If those cannot be read it comes from dynamical.org, a free service that needs no key
 * but is told the square's number. The position itself is turned into that number here and is neither sent nor kept. 30 days are fetched once, then the new
 * hours, and older ones only when the user wants them.
 */
object Area {
    private const val ON = "urma_on"
    const val CELL = "urma_cell_key"                  // a place to within 2.5 km; named so that it stays out of backups
    private const val HOST = "https://api.dynamical.org"
    private var host = HOST
    private var files: String? = Noaa.HOST                   // null: only dynamical.org, in tests
    private const val PRODUCT = "noaa-urma-analysis-virtual"
    private const val RTMA = "noaa-rtma-analysis-virtual"      // on the same squares, numbered the same
    private const val HOUR = 3600L
    private const val PIECE = 48 * HOUR                       // at dynamical.org ten seconds of work for each variable; about 120 hours of one is the limit for a request
    private const val BACK = 30 * 24 * HOUR
    private const val LATE = 47 * 60L                          // RTMA comes 48 minutes after its hour
    private const val RUN = 7
    const val MODEL = "hrrr_key"                      // of the square too, so out of backups as well

    var on by mutableStateOf(false)
        private set
    var said by mutableStateOf("")
        private set
    /** The stored hours, oldest first, and those that have a reading of the station. */
    var hours by mutableStateOf(LongArray(0) to FloatArray(0))
        private set
    /** The dew points of the same hours. */
    @Volatile private var dews = FloatArray(0)
    var gaps by mutableStateOf(emptyList<AreaHour>())
        private set
    private var tried = 0L

    fun load(db: Sql) {
        host = db.query("SELECT v FROM meta WHERE k = 'area_server'") { if (it.next()) it.getString(0) else HOST }          // set only by tests
        files = db.query("SELECT v FROM meta WHERE k = 'area_files'") { if (it.next()) it.getString(0) else null } ?: if (host == HOST) Noaa.HOST else null
        val now = Settings.get(db, ON) == "yes"
        if (!now) { on = false; hours = LongArray(0) to FloatArray(0); gaps = emptyList(); return }
        val d = ArrayList<Float>()
        val all = db.query("SELECT t, temp, dew FROM urma WHERE temp IS NOT NULL ORDER BY t") { c -> val t = ArrayList<Long>(); val v = ArrayList<Float>(); while (c.next()) { t += c.getLong(0); v += c.getInt(1) / 10f; d += if (c.isNull(2)) Float.NaN else c.getInt(2) / 10f }; t.toLongArray() to v.toFloatArray() }
        dews = d.toFloatArray(); hours = all
        // the nearest reading within 5 minutes of each hour; plain SQL, because phones have older versions of SQLite
        gaps = db.query("SELECT u.t, u.temp, o.temp, o.wind, o.t, o.dew - u.dew FROM urma u JOIN obs o ON o.t >= u.t - 300 AND o.t <= u.t + 300 WHERE o.temp IS NOT NULL AND u.temp IS NOT NULL ORDER BY u.t") { c ->
            val out = ArrayList<AreaHour>(); var best = Long.MAX_VALUE
            while (c.next()) {
                val t = c.getLong(0); val far = abs(c.getLong(4) - t); val same = out.lastOrNull()?.t == t
                if (same && far >= best) continue
                if (same) out.removeAt(out.size - 1)
                out += AreaHour(t, (c.getInt(2) - c.getInt(1)) / 10f, if (c.isNull(3)) Float.NaN else c.getInt(3) / Field.WIND.scale, if (c.isNull(5)) Float.NaN else c.getInt(5) / 10f, c.getInt(1) / 10f); best = far
            }
            out
        }
        on = true
    }

    /** Turning it off stops every request and forgets the square; hours already stored stay, unseen. */
    fun turn(db: Sql, to: Boolean) { if (to) Settings.set(db, ON, "yes") else { Settings.remove(db, ON); Settings.remove(db, CELL); Settings.remove(db, MODEL); quick = null; quickAt = 0; guess = null; guessAt = 0 }; said = ""; tried = 0; load(db) }

    /** The hours after URMA's last, from RTMA: the same estimate made within the hour, before the late reports are in. Never stored: each gives way when URMA has it. */
    class Quick(val t: LongArray, val temp: FloatArray, val dew: FloatArray)
    var quick by mutableStateOf<Quick?>(null)
        private set
    private var quickAt = 0L

    /** Where URMA ends and RTMA takes over; null without RTMA. */
    val until get() = hours.first.lastOrNull()?.takeIf { e -> quick?.t?.any { it > e } == true }

    /** The hours after RTMA's last, up to the next full one, so that there is a line as far as now: RTMA's last hour, changed as much as the HRRR model expects it to change since. The first is that last hour itself. Temperature only. */
    class Guess(val t: LongArray, val temp: FloatArray)
    var guess by mutableStateOf<Guess?>(null)
        private set
    private var guessAt = 0L
    internal fun carry(from: Float, t: List<Long>, model: List<Float>) { guess = Guess(t.toLongArray(), FloatArray(t.size) { from + model[it] - model[0] }) }

    /** The last hour with an estimate from reports, URMA's or RTMA's, and its temperature. */
    private fun latest(): Pair<Long, Float>? { val h = hours; val end = h.first.lastOrNull() ?: return null; val q = quick; val k = q?.t?.lastIndex ?: -1; return if (k >= 0 && q!!.t[k] > end) q.t[k] to q.temp[k] else end to h.second.last() }

    val last get() = latest()?.first ?: 0

    /** Where the guess begins; null without one that follows on from the last hour. */
    val guessed get() = guess?.t?.first()?.takeIf { it == latest()?.first }

    /** The area at each of [t], drawn straight between its hours and across one or two that the archive lacks; NaN elsewhere. With [on], also the guess after them. */
    fun line(t: LongArray, dew: Boolean = false, on: Boolean = false): FloatArray {
        val end = hours.first.lastOrNull() ?: return FloatArray(t.size) { Float.NaN }; val q = quick; val more = q?.t?.indices?.filter { q.t[it] > end }.orEmpty(); val g = if (on && !dew && guessed != null) guess else null
        val h = hours.first + more.map { q!!.t[it] } + (g?.t?.drop(1) ?: emptyList()); val v = (if (dew) dews else hours.second) + more.map { (if (dew) q!!.dew else q!!.temp)[it] } + (g?.temp?.drop(1) ?: emptyList())
        return FloatArray(t.size) { i ->
            val j = h.binarySearch(t[i]); if (j >= 0) return@FloatArray v[j]
            val b = -j - 1
            if (b == 0 || b == h.size || h[b] - h[b - 1] > 3 * HOUR) Float.NaN else v[b - 1] + (v[b] - v[b - 1]) * (t[i] - h[b - 1]) / (h[b] - h[b - 1])
        }
    }

    /** While a graph with the area's newest hours can be seen: RTMA for the hours URMA does not have yet, then the guess. Only what is not already here is fetched. */
    private val newer = Mutex()
    suspend fun newest(db: Sql) { if (!on || !newer.tryLock()) return; try { rtma(db); ahead(db) } finally { newer.unlock() } }

    private suspend fun rtma(db: Sql) {
        val now = System.currentTimeMillis() / 1000; val end = hours.first.lastOrNull() ?: return; val cell = withContext(Dispatchers.IO) { Settings.get(db, CELL) } ?: return
        val held = quick; val keep = held?.t?.indices?.filter { held.t[it] > end }.orEmpty()
        val from = maxOf(end, keep.lastOrNull()?.let { held!!.t[it] } ?: 0) + HOUR
        if (from > now - LATE || now - quickAt < (if (now < avoid || files == null) HOUR / 2 else HOUR / 6) || now - end > 48 * HOUR) return
        quickAt = now
        try {
            val got = fetch(RTMA, cell, from, now / HOUR * HOUR + HOUR)
            val ok = got.first.indices.filter { got.second[0][it] != null }
            quick = Quick((keep.map { held!!.t[it] } + ok.map { got.first[it] }).toLongArray(), (keep.map { held!!.temp[it] } + ok.map { got.second[0][it]!! / 10f }).toFloatArray(),
                (keep.map { held!!.dew[it] } + ok.map { got.second[1][it]?.let { v -> v / 10f } ?: Float.NaN }).toFloatArray())
        } catch (e: IOException) { logBench("RTMA: ${e.message}") } catch (e: Spent) { }          // the graph then ends where URMA does
        catch (e: kotlinx.coroutines.CancellationException) { quickAt = 0; throw e }          // the page was left: try again when it is back
    }

    /**
     * Tried on 16 hours of winter and summer at 4,000 places: this misses what URMA says later by 1.0 F on average an hour on and 1.4 two hours on; the model alone by 1.6 and 1.9, and
     * the last hour held still by 1.8 and 3.3. An older run does as well, so one is used for up to [RUN] hours, and mostly a single new map is fetched each hour.
     */
    private suspend fun ahead(db: Sql) {
        val now = System.currentTimeMillis() / 1000; val place = files ?: return; val (last, warm) = latest() ?: return; val next = now / HOUR * HOUR + HOUR
        if (now - last > 4 * HOUR) { guess = null; return }
        if (guess?.let { it.t.first() == last && it.t.last() == next } == true || now - guessAt < HOUR / 12) return
        guessAt = now; val need = (last..next step HOUR).toList()
        try { withContext(Dispatchers.IO) {
            val (row, col) = Settings.get(db, CELL)?.split(',')?.map { it.toInt() } ?: return@withContext; val (up, side) = Noaa.hrrr(row, col) ?: return@withContext
            // "run,lead=F,lead=F"
            val kept = Settings.get(db, MODEL)?.split(','); val old = kept?.firstOrNull()?.toLongOrNull(); val had = kept?.drop(1)?.mapNotNull { x -> x.split('=').let { p -> p[0].toIntOrNull()?.let { l -> p.getOrNull(1)?.toFloatOrNull()?.let { l to it } } } }?.toMap().orEmpty()
            for (run in listOfNotNull(old?.takeIf { last >= it && next - it <= RUN * HOUR }, last - HOUR, last - 2 * HOUR).distinct()) {
                val mine = java.util.concurrent.ConcurrentHashMap(if (run == old) had else emptyMap())
                try { coroutineScope { need.map { t -> val lead = ((t - run) / HOUR).toInt(); async { mine[lead] ?: Noaa.ahead(place, run, lead, up, side)?.also { mine[lead] = it } } }.awaitAll() }
                } finally { if (mine.isNotEmpty()) Settings.set(db, MODEL, "$run," + mine.entries.joinToString(",") { "${it.key}=${it.value}" }) }
                val f = need.mapNotNull { mine[((it - run) / HOUR).toInt()] }
                if (f.size == need.size) { carry(warm, need, f); return@withContext }
            }
        } } catch (e: IOException) { logBench("HRRR: ${e.message}") } catch (e: kotlinx.coroutines.CancellationException) { guessAt = 0; throw e }
    }

    /** The column and row of the 2.5 km square holding a position, on the grid the service describes: Lambert conformal, 25 N, 95 W. Null outside the grid. */
    fun cell(lat: Double, lon: Double, x0: Double, x1: Double, nx: Int, y1: Double, y0: Double, ny: Int): Pair<Int, Int>? {
        val p = Math.toRadians(25.0); val n = sin(p); val f = cos(p) * tan(PI / 4 + p / 2).pow(n) / n; val r = 6371200.0
        val rho = { a: Double -> r * f / tan(PI / 4 + Math.toRadians(a) / 2).pow(n) }; val th = n * Math.toRadians(lon + 95)
        val col = ((rho(lat) * sin(th) - x0) / ((x1 - x0) / (nx - 1))).roundToInt(); val row = ((y1 - (rho(25.0) - rho(lat) * cos(th))) / ((y1 - y0) / (ny - 1))).roundToInt()
        return if (row in 0 until ny && col in 0 until nx) row to col else null
    }

    private val spreads = java.util.concurrent.ConcurrentHashMap<Long, Float>()          // 0.01 MB each, and only for a picture: not stored

    /**
     * The picture of [from] to [now] for [Check]. [say] is told how far it is. [live]: [now] is now, so RTMA and the guess belong in it.
     * How much the squares around the station differ is fetched for up to a week, 0.3 MB a day; it is left out where it cannot be had.
     */
    suspend fun check(db: Db, r: Readings, from: Long, now: Long, live: Boolean, say: (String) -> Unit): Check = withContext(Dispatchers.IO) {
        val end = hours.first.lastOrNull() ?: 0; val q = quick; val (at, model) = run { val a = hours.first.indices.filter { hours.first[it] in from - HOUR..now + HOUR }; val b = q?.t?.indices?.filter { q.t[it] > end && q.t[it] in from - HOUR..now + HOUR }.orEmpty()
            (a.map { hours.first[it] } + b.map { q!!.t[it] }).toLongArray() to (a.map { hours.second[it] } + b.map { q!!.temp[it] }).toFloatArray() }
        val cell = Settings.get(db.sql, CELL)?.split(',')?.map { it.toInt() }; val place = files
        if (cell != null && place != null && now - from <= 8 * 24 * HOUR) { val lack = at.filter { !spreads.containsKey(it) }; val four = Semaphore(4); val done = java.util.concurrent.atomic.AtomicInteger(); val failed = java.util.concurrent.atomic.AtomicInteger()
            coroutineScope { lack.forEach { t -> launch { four.withPermit { ensureActive(); if (failed.get() < 5) try { Noaa.spread(place, if (t > end) "rtma" else "urma", t, cell[0], cell[1])?.let { spreads[t] = it } } catch (e: IOException) { failed.incrementAndGet() }; say("Fetching the squares around, ${done.incrementAndGet()} of ${lack.size}") } } } } }
        say("Drawing"); val g = if (live && guessed != null) guess else null; val site = Climate.place; val day = r.rainTotal; var was = Float.NaN
        val rain = FloatArray(r.size) { val v = day[it]; val more = if (v.isNaN()) Float.NaN else if (was.isNaN()) 0f else v - was; if (!v.isNaN()) was = v; more }
        Check(from, now, zone, r.t, r[Field.TEMP], r.get(Field.WIND), rain, r[Field.SOLAR], Sun.sky?.line(r.t), at, model, FloatArray(at.size) { spreads[at[it]] ?: Float.NaN }, end.takeIf { it > 0 && it <= now }, g?.t ?: LongArray(0), g?.temp ?: FloatArray(0), site?.let { (lat, lon) -> { s: Long -> Sun.height(s, lat, lon) } })
    }

    private class Stop(m: String) : IOException(m)
    private class Spent : Exception()                          // not worth trying again today

    // the service counts the seconds it works for each address, and allows so many a day (UTC); both numbers come with its answers
    @Volatile private var used = 0
    @Volatile private var limit = 7200
    @Volatile private var usedDay = 0L
    private fun spent() = usedDay == System.currentTimeMillis() / 86_400_000 && used >= limit * 4 / 5
    private val gate = Mutex()                                 // one stretch of hours at a time
    @Volatile private var avoid = 0L                           // no use trying NOAA's files before this
    private val kept = java.util.concurrent.ConcurrentHashMap<Pair<String, Long>, Pair<Int, Int>>()          // hours that came before a dropped connection

    /** The hours there are from [from] until [to], and their temperatures and dew points, tenths F. */
    private suspend fun fetch(product: String, cell: String, from: Long, to: Long): Pair<List<Long>, List<List<Int?>>> = gate.withLock {
        val now = System.currentTimeMillis() / 1000; val place = files
        if (place != null && now >= avoid) try {
            val (row, col) = cell.split(',').map { it.toInt() }; val late = if (product == PRODUCT) 6 * HOUR else LATE          // they are never there sooner
            val four = Semaphore(4)
            val got = coroutineScope { (from until to step HOUR).filter { it <= now - late }.map { t -> async(Dispatchers.IO) { four.withPermit {
                val kind = if (product == PRODUCT) "urma" else "rtma"; fun get() = Noaa.hour(place, kind, t, row, col)
                (kept[kind to t] ?: try { ensureActive(); get() } catch (e: IOException) { delay(1500); get() })?.let { kept[kind to t] = it; t to it } } } }.awaitAll() }.filterNotNull()
            kept.clear()
            return@withLock got.map { it.first } to listOf(got.map { it.second.first }, got.map { it.second.second })
        } catch (e: IOException) { logBench("NOAA's files: ${e.message}; asking dynamical.org") }
        if (spent()) throw Spent()
        delay(if (host == HOST) 2000 else 5)
        val got = withContext(Dispatchers.IO) { read(product, cell, version(now, product), from, to, KINDS) }
        if (place != null) avoid = now + HOUR / 6               // the line is fine, so it is the files
        got ?: (emptyList<Long>() to listOf(emptyList(), emptyList()))
    }

    /** One request. Nothing is asked again at once: the next hour is soon enough. */
    private fun ask(path: String, body: String? = null): JsonObject? {
        val (code, text) = try {
            val c = URI(host + path).toURL().openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000; c.readTimeout = 90_000; c.setRequestProperty("User-Agent", "weather-app"); c.setRequestProperty("Accept", "application/json")
                if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
                val code = c.responseCode
                fun count(k: String) = c.getHeaderField("X-Dynamical-Usage-$k")?.toIntOrNull()
                count("Used")?.let { used = it; usedDay = System.currentTimeMillis() / 86_400_000 }; count("Limit")?.let { limit = it }
                code.let { it to if (it == 200) c.inputStream.bufferedReader().use { r -> r.readText() } else "" }
            } finally { c.disconnect() }
        } catch (e: IOException) { throw IOException("no connection to dynamical.org") }
        if (code == 404) return null                          // those hours are not there yet
        if (code != 200) throw IOException(if (code == 429 || code == 503) "dynamical.org is busy" else "dynamical.org answered with error $code")
        return try { Json.parseToJsonElement(text).jsonObject } catch (e: IllegalArgumentException) { throw odd() }
    }
    private fun odd() = IOException("dynamical.org sent something unexpected")

    private suspend fun findCell(db: Sql): String {
        val (lat, lon) = Live.position(db) ?: throw Stop("Ambient has no position for this station")
        val (row, col) = cell(lat, lon, Noaa.X0, Noaa.X1, Noaa.NX, Noaa.Y1, Noaa.Y0, Noaa.NY) ?: throw Stop("URMA covers the lower 48 states and nearby, and this station is outside it")
        return withContext(Dispatchers.IO) { "$row,$col".also { Settings.set(db, CELL, it) } }
    }

    /** The stretches from [first] until [end], newest first, that lack hours or their dew points, each from its first missing hour. A few are missing in the archive itself: they must not be asked for each time. */
    internal fun missing(db: Sql, first: Long, end: Long): List<Pair<Long, Long>> {
        val have = db.query("SELECT t FROM urma WHERE temp IS NOT NULL AND dew IS NOT NULL AND t >= ? AND t < ?", first, end) { c -> buildSet { while (c.next()) add(c.getLong(0)) } }
        return ((end - 1) / PIECE downTo first / PIECE).mapNotNull { b ->
            val from = maxOf(b * PIECE, first); val to = minOf((b + 1) * PIECE, end); val lack = (from until to step HOUR).filter { it !in have }
            if (lack.size > minOf(4, (to - from) / HOUR / 2)) lack[0] to to else null
        }
    }

    /** Fetches what is missing of the last 30 days, the newest first. Returns how many hours came. */
    private suspend fun update(db: Sql, now: Long): Int {
        val cell = withContext(Dispatchers.IO) { Settings.get(db, CELL) } ?: findCell(db); var added = 0; owed = true
        for ((from, to) in withContext(Dispatchers.IO) { missing(db, (now - BACK) / HOUR * HOUR, now / HOUR * HOUR + HOUR) }) {
            val n = piece(db, cell, from, to)
            if (n > 0) { withContext(Dispatchers.IO) { load(db) }; added += n; said = "$added hours fetched" }
        }
        owed = false
        return added
    }
    @Volatile private var owed = true                          // the last look did not get to its end

    /** What is fetched: the column here and the name there. */
    private val KINDS = listOf("temp" to "temperature_2m", "dew" to "dew_point_temperature_2m")

    /** The version of dynamical.org's archive to read, asked for at a fixed place, the middle of the country, once an hour: old ones are cleared away in time. */
    private val versions = HashMap<String, Pair<Long, String>>()
    private fun version(now: Long, product: String): String = versions[product]?.takeIf { now - it.first < HOUR }?.second ?: newest(now, product).also { versions[product] = now to it }
    private fun newest(now: Long, product: String): String {
        val a = Instant.ofEpochSecond(now / HOUR * HOUR - 24 * HOUR); val b = a.plusSeconds(HOUR)
        return ask("/v1/analyses", """{"queries":[{"dataProductId":"$product","location":{"latitude":39.8,"longitude":-98.6},"startTime":"$a","endTime":"$b","variables":["temperature_2m"]}]}""")
            ?.let { runCatching { it["results"]!!.jsonArray[0].jsonObject["snapshotId"]!!.jsonPrimitive.content }.getOrNull() }?.takeIf { it.all(Char::isLetterOrDigit) } ?: throw odd()
    }

    /** The hours there are from [from] until [to] and the values of each of [kinds], tenths F; null if none are there. */
    private fun read(product: String, cell: String, snap: String, from: Long, to: Long, kinds: List<Pair<String, String>>): Pair<List<Long>, List<List<Int?>>>? {
        val o = ask("/v1/data/$product/$snap/points/$cell?variables=${kinds.joinToString(",") { it.second }}&startTime=${Instant.ofEpochSecond(from)}&endTime=${Instant.ofEpochSecond(to)}") ?: return null
        val got = try {
            o["analysisTimes"]!!.jsonArray.map { Instant.parse(it.jsonPrimitive.content).epochSecond } to
                kinds.map { (_, name) -> o["data"]!!.jsonObject[name]!!.jsonArray.map { v -> v.jsonPrimitive.doubleOrNull?.let { c -> ((c * 9 / 5 + 32) * 10).roundToInt() } } }
        } catch (e: RuntimeException) { throw odd() }
        if (got.second.any { it.size != got.first.size }) throw odd()
        return got
    }

    /** Fetches and stores the hours from [from] until [to]; returns how many came, 0 if they are not there. */
    private suspend fun piece(db: Sql, cell: String, from: Long, to: Long): Int {
        val (times, values) = fetch(PRODUCT, cell, from, to)
        withContext(Dispatchers.IO) { db.transaction { KINDS.forEachIndexed { k, (col, _) -> times.forEachIndexed { i, t -> values[k][i]?.let { v ->
            db.put("urma", "IGNORE", "t" to t); db.exec("UPDATE urma SET $col = ? WHERE t = ?", v, t) } } } } }
        return values[0].count { it != null }
    }

    /**
     * Fills in the hours before the first 30 days, newest first. What is stored is not asked for again: starting it once more carries on. dynamical.org allows
     * 7,200 seconds of its work a day, and two days of URMA are 22, so with it this stops at four fifths of that and leaves the rest for the new hours.
     */
    suspend fun backfill(db: Sql, back: LocalDate?, say: (String) -> Unit, stored: () -> Unit): String {
        val now = System.currentTimeMillis() / 1000; val end = now / HOUR * HOUR - 12 * HOUR          // the hours after that are the daily update's
        val start = withContext(Dispatchers.IO) { db.query("SELECT MIN(t) FROM obs") { it.next(); if (it.isNull(0)) null else it.getLong(0) } } ?: return "There are no readings to compare with yet."
        val first = maxOf(start, back?.atStartOfDay(zone)?.toEpochSecond() ?: 0, START).let { (it + HOUR - 1) / HOUR * HOUR }
        val cell = withContext(Dispatchers.IO) { Settings.get(db, CELL) } ?: findCell(db)
        val todo = withContext(Dispatchers.IO) { missing(db, first, end) }
        if (todo.isEmpty()) return "Done: nothing is missing since ${day(first)}."
        val began = System.nanoTime(); var hours = 0
        todo.forEachIndexed { i, (from, to) ->
            val left = if (i < 3) "" else ((System.nanoTime() - began) / 1e9 / i * (todo.size - i) / 60).let { m -> if (m < 1.5) ", about a minute left" else ", about ${m.roundToInt()} minutes left" }
            say("Back to ${day(to)}$left")
            try { hours += Live.patient { piece(db, cell, from, to) } } catch (e: Spent) {
                return "Back to ${day(to)}. NOAA's files cannot be read now, and that is today's share of dynamical.org, the free service used instead. Start it again later to carry on." }
            if (i % 12 == 11) stored()
        }
        return "Done: back to ${day(first)}, $hours hours added."
    }
    private fun day(t: Long) = Daily.dayOf(t, zone).format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy"))
    private const val START = 1_493_683_200L                   // 2 May 2017, where the archive begins

    /** Keeps it current while the app can be seen: looks once after the start, and when ten hours or more are missing (URMA itself is about six hours late). */
    @Composable
    fun Keep(db: Sql) {
        val owner = LocalLifecycleOwner.current
        LaunchedEffect(db, on, Live.asked, owner) {
            if (on) owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val now = System.currentTimeMillis() / 1000
                    if (now - tried >= HOUR && (owed || now - (hours.first.lastOrNull() ?: 0) >= 10 * HOUR)) try {
                        if (withContext(Dispatchers.IO) { Settings.get(db, CELL) == null && !Live.ready(db) }) said = "This needs your station once, to find the square your station is in."
                        else { tried = now; said = "Fetching"; val n = update(db, now); said = if (n == 0) "Checked at ${clockTime(now)}: nothing new yet" else "$n hours added at ${clockTime(now)}" }
                    } catch (e: Stop) { said = e.message!!; return@repeatOnLifecycle
                    } catch (e: Spent) { said = "NOAA's files cannot be read now. It tries again in an hour."
                    } catch (e: Exception) { said = "Stopped: ${e.real().why}. It tries again in an hour." }
                    delay(HOUR * 1000 + Random.nextLong(300_000))
                }
            }
        }
    }

    val ABOUT get() = "URMA is NOAA's hourly estimate of the temperature and dew point across the country, worked out from weather stations and a forecast model in squares about ${Show.FAR.words(1.6f, 1)} wide. " +
        "Comparing it with your readings shows how your own spot differs from the area around it."
    const val READING = "Much colder on calm nights: cold air settles where you are, as in a low spot or open ground. " +
        "The same gap in wind or calm, day and night: more likely the sensor or where it is mounted. Warmer on sunny afternoons: often sun on the sensor. " +
        "A dew point gap that grows month by month: the humidity sensor may be drifting. " +
        "URMA is an estimate too, so a degree or two means little."
}

/** The switch, what it sends, and what it did. */
@Composable
fun AreaChoice(db: Db) {
    val c = look(); val scope = rememberCoroutineScope()
    Text(Area.ABOUT, color = c.soft, fontSize = 13.sp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Fetch URMA for my area", color = c.ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(Area.on, { to -> scope.launch(Dispatchers.IO) { Area.turn(db.sql, to) } })
    }
    Text("When on, BarnWX reads NOAA's files on Amazon: the values for a row of squares ${Show.FAR.words(400f)} long that your station is somewhere in. " +
        "If they cannot be read, it asks dynamical.org, a free weather data service, for the number of your own square. Your exact position, name and keys are not sent. " +
        "It starts with the last 30 days and adds new hours while the app is open. The hours before now are a guess, from NOAA's HRRR forecast: about 2 MB when you first open a temperature graph, then under 1 MB an hour while you look. U.S. lower 48 only.", color = c.soft, fontSize = 13.sp)
    if (Area.on && Area.said.isNotEmpty()) Text(Area.said, color = c.ink, fontSize = 14.sp)
    if (Area.on) AreaBack(db.sql, null)
}

/** Fetches older hours: back to a month, or as far as there are readings. */
@Composable
fun AreaBack(db: Sql, month: java.time.YearMonth?) {
    val c = look(); val running = Live.want; val mine = Live.last?.area == true
    Text("Earlier hours of the area", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 6.dp))
    if (mine && Live.progress.isNotEmpty()) Text(Live.progress, color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
    if (running?.area == true) TextButton({ Live.stop() }) { Text("Stop") }
    else if (running != null) Text("Your station's own download is running; this can start after it.", color = c.soft, fontSize = 13.sp)
    else Row {
        if (month != null) TextButton({ Live.start(db, Live.Want(month.atDay(1), true)) }) { Text("Back to ${month.format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy"))}") }
        TextButton({ Live.start(db, Live.Want(null, true)) }) { Text("All my readings") }
    }
    Text("A year is about 45 MB: 20 minutes on a good connection, an hour or more on a slow one. Stop it whenever you like; it carries on from there.", color = c.soft, fontSize = 12.sp)
}

/** One month's averages against the area: nights, afternoons and the dew point; NaN below 60 hours. */
class AreaMonth(val month: java.time.YearMonth, val night: Float, val afternoon: Float, val dew: Float)
fun areaMonths(gaps: List<AreaHour>): List<AreaMonth> {
    fun List<Float>.enough() = if (size < 60) Float.NaN else average().toFloat()
    return gaps.groupBy { java.time.YearMonth.from(it.date) }.toSortedMap().map { (m, g) -> AreaMonth(m, g.filter { it.night }.map { it.gap }.enough(), g.filter { it.afternoon }.map { it.gap }.enough(), g.map { it.dew }.filter { !it.isNaN() }.enough()) }
}

@Composable
private fun MonthGraph(m: List<AreaMonth>, there: String) = Column {
    val times = tallness()
    val c = look(); val measurer = rememberTextMeasurer(); val style = TextStyle(fontSize = 10.sp, color = c.soft)
    val lines = listOf(Triple("Nights", c.s1, m.map { Show.GAP.to(it.night) }), Triple("Afternoons", c.s2, m.map { Show.GAP.to(it.afternoon) }), Triple("Dew point", c.s3, m.map { Show.GAP.to(it.dew) })).filter { l -> l.third.any { !it.isNaN() } }
    val shot = LocalShot.current; val sift = remember(shot) { shot?.sift ?: Sift() }; SideEffect { shot?.name = "Against $there" }
    val all = lines.filter { !sift.hidden(it.second) }.ifEmpty { lines }.flatMap { it.third }.filter { !it.isNaN() }; if (all.isEmpty()) return@Column
    val lo = floor(minOf(all.min(), -1f)).toInt(); val hi = ceil(maxOf(all.max(), 1f)).toInt(); val step = if (times.floatValue >= 2f) 1 else if (hi - lo > 12) 4 else if (hi - lo > 6) 2 else 1
    Text("Monthly average against $there, ${Show.TEMP.short}", color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) { lines.forEach { (n, col, _) -> Sifting(col) { Row(verticalAlignment = Alignment.CenterVertically) { Canvas(Modifier.size(14.dp, 3.dp)) { drawRect(col) }; Text(" $n   ", color = c.soft, fontSize = 11.sp) } } } }
    Canvas(Modifier.fillMaxWidth().height(150.dp * times.floatValue).padding(top = 4.dp)) {
        val left = 28.dp.toPx(); val bottom = size.height - 16.dp.toPx(); val top = 6.dp.toPx(); val w = (size.width - left - 8.dp.toPx()) / maxOf(1, m.size - 1)
        fun y(v: Float) = bottom - (v - lo) / (hi - lo) * (bottom - top)
        for (v in lo..hi) if (v % step == 0) { drawLine(if (v == 0) c.soft else c.grid, Offset(left, y(v.toFloat())), Offset(size.width, y(v.toFloat())), 1.dp.toPx())
            val t = measurer.measure(if (v > 0) "+$v" else "$v".replace('-', '\u2212'), style); drawText(t, topLeft = Offset(left - t.size.width - 4.dp.toPx(), y(v.toFloat()) - t.size.height / 2)) }
        val every = ceil(m.size / 6f).toInt()
        m.forEachIndexed { i, x -> if (i % every == 0) { val t = measurer.measure(x.month.format(java.time.format.DateTimeFormatter.ofPattern(if (m.size > 12) "MMM yy" else "MMM")), style); val at = left + i * w - t.size.width / 2; if (at + t.size.width <= size.width) drawText(t, topLeft = Offset(maxOf(at, left - 6.dp.toPx()), bottom + 2.dp.toPx())) } }
        with(Sifted(this, sift, c, null) { it }) { lines.forEach { (_, col, v) -> v.forEachIndexed { i, a -> if (!a.isNaN()) {
            drawCircle(col, 2.5.dp.toPx(), Offset(left + i * w, y(a))); if (i > 0 && !v[i - 1].isNaN()) drawLine(col, Offset(left + (i - 1) * w, y(v[i - 1])), Offset(left + i * w, y(a)), 2.dp.toPx()) } } } }
    }
    Grip(times, 150.dp)
}

/** The gap in one hour of the day: the average, and the middle 8 of 10. */
class HourGap(val n: Int, val mean: Float, val lo: Float, val hi: Float)
fun byHour(gaps: List<AreaHour>): List<HourGap> { val on = gaps.groupBy { it.at.hour }; return (0..23).map { h -> val v = on[h].orEmpty().map { it.gap }.toFloatArray().also { it.sort() }; HourGap(v.size, if (v.isEmpty()) Float.NaN else v.average().toFloat(), quantile(v, 0.1f), quantile(v, 0.9f)) } }

/** How well the two agree: average and typical difference, and the line through the points that allows for error in both (Deming, equal errors), as in station_compare.py. */
class Fit(val n: Int, val bias: Float, val typical: Float, val rmse: Float, val lo: Float, val hi: Float, val r: Float, val slope: Float, val base: Float)
fun fit(gaps: List<AreaHour>): Fit {
    val n = gaps.size.toDouble(); val x = gaps.map { it.area.toDouble() }; val y = gaps.map { (it.area + it.gap).toDouble() }; val d = gaps.map { it.gap.toDouble() }
    val mx = x.average(); val my = y.average(); val md = d.average(); var xx = 0.0; var yy = 0.0; var xy = 0.0; for (i in x.indices) { xx += (x[i] - mx) * (x[i] - mx); yy += (y[i] - my) * (y[i] - my); xy += (x[i] - mx) * (y[i] - my) }
    val sd = kotlin.math.sqrt(d.sumOf { (it - md) * (it - md) } / (n - 1)); val k = (yy - xx + kotlin.math.sqrt((yy - xx) * (yy - xx) + 4 * xy * xy)) / (2 * xy)
    return Fit(gaps.size, md.toFloat(), d.sumOf { abs(it) }.div(n).toFloat(), kotlin.math.sqrt(d.sumOf { it * it } / n).toFloat(), (md - 1.96 * sd).toFloat(), (md + 1.96 * sd).toFloat(), (xy / kotlin.math.sqrt(xx * yy)).toFloat(), k.toFloat(), (my - k * mx).toFloat())
}

@Composable
private fun ByHour(gaps: List<AreaHour>, there: String) {
    val c = look(); val r = remember(gaps) { byHour(gaps) }; val at = remember { mutableStateOf<Int?>(null) }; val i = at.value ?: r.indices.filter { !r[it].mean.isNaN() }.maxBy { abs(r[it].mean) }
    Text("Through the day, ${Show.TEMP.short} against $there", color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    Marks { Tag(c.s1, hourOf(i), Show.GAP.off(r[i].mean, 1)); Tag(c.mute, "8 of 10", "${off(Show.GAP.to(r[i].lo), 1)} to ${Show.GAP.off(r[i].hi, 1)}") }
    Frame(24, listOf(0f) + r.flatMap { listOf(it.lo, it.hi) }, (0 until 24 step 6).map { it to hourOf(it) }, at, "\u00B0", true, 150, Show.GAP) { x, y, _ ->
        band(FloatArray(24) { r[it].lo }, FloatArray(24) { r[it].hi }, c.usual, x, y); drawLine(c.soft, Offset(x(0), y(0f)), Offset(size.width, y(0f)), 1.5.dp.toPx()); curve(FloatArray(24) { r[it].mean }, c.s1, 2.5f, x, y) }
}

/** Every hour's difference against how warm it was: a tilt means the station swings more or less than the area. */
@Composable
private fun Scatter(gaps: List<AreaHour>, there: String) = Column {
    val times = tallness(); val marks = marksFor(times.floatValue); val shot = LocalShot.current; val sift = remember(shot) { shot?.sift ?: Sift() }
    val c = look(); val m = rememberTextMeasurer(); val style = TextStyle(fontSize = 10.sp, color = c.soft); val f = remember(gaps) { fit(gaps) }
    val across = remember(gaps) { fitted(gaps.minOf { it.area }, gaps.maxOf { it.area }, Show.TEMP).marks }; val up = remember(gaps, marks) { fitted(minOf(0f, gaps.minOf { it.gap }), maxOf(0f, gaps.maxOf { it.gap }), Show.GAP, least = marks) }
    val a = gaps.minOf { it.area } - 1; val b = gaps.maxOf { it.area } + 1; val lo = up.lo; val hi = up.hi
    Text("Every hour's difference, by how warm $there was, ${Show.TEMP.short}", color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
    Marks { Tag(c.s2, "Best line"); Tag(c.mute, "19 in 20 hours", "${off(Show.GAP.to(f.lo), 1)} to ${Show.GAP.off(f.hi, 1)}") }
    Canvas(Modifier.fillMaxWidth().padding(top = 4.dp).height(210.dp * times.floatValue)) {
        val left = 34.dp.toPx(); val foot = 16.dp.toPx(); val top = 6.dp.toPx(); val w = size.width - left - 8.dp.toPx(); val h = size.height - top - foot
        fun x(v: Float) = left + w * (v - a) / (b - a)
        fun y(v: Float) = top + h * (1 - (v - lo) / (hi - lo))
        with(Sifted(this, sift, c, null) { it }) { drawRect(c.usual, Offset(left, y(f.hi.coerceAtMost(hi))), androidx.compose.ui.geometry.Size(w, y(f.lo.coerceAtLeast(lo)) - y(f.hi.coerceAtMost(hi)))) }
        levels(m, style, c.grid, up.marks, left, ::y, left + w) { Show.GAP.off(it) }
        for (v in across) if (v in a..b) { val t = m.measure(Show.TEMP(v), style); drawText(t, topLeft = Offset((x(v) - t.size.width / 2).coerceAtMost(size.width - t.size.width), top + h + 2.dp.toPx())) }
        drawPoints(gaps.map { Offset(x(it.area), y(it.gap)) }, androidx.compose.ui.graphics.PointMode.Points, c.s1.copy(alpha = 0.18f), 2.5.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
        drawLine(c.soft, Offset(left, y(0f)), Offset(left + w, y(0f)), 1.5.dp.toPx())
        fun line(v: Float) = (f.base + (f.slope - 1) * v).coerceIn(lo, hi)
        with(Sifted(this, sift, c, null) { it }) { drawLine(c.s2, Offset(x(a), y(line(a))), Offset(x(b), y(line(b))), 2.5.dp.toPx()) }
    }
    Grip(times, 210.dp)
    Text("On average ${words(f.bias)}; a typical hour differs by ${Show.GAP(f.typical, 1)}. " + (if (f.slope > 1.005f) "Your station swings more: " else if (f.slope < 0.995f) "Your station swings less: " else "Both swing alike: ") + "${num(f.slope * 10, 1)}\u00B0 for every 10\u00B0 there.", color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
}

private fun List<AreaHour>.mean() = map { it.gap }.average().toFloat()
private fun words(v: Float) = if (abs(v) < 0.05f) "the same" else "${Show.GAP(abs(v), 1)} ${if (v < 0) "colder" else "warmer"}"

/** For a day's card: before 7 AM and 12 to 6 PM, each when at least four hours can be compared. */
fun areaFact(d: Day, gaps: List<AreaHour>): String? {
    val from = gaps.binarySearchBy(d.start) { it.t }.let { if (it >= 0) it else -it - 1 }
    val day = ArrayList<AreaHour>(); var i = from; while (i < gaps.size && gaps[i].t < d.end) day += gaps[i++]
    return listOfNotNull(day.filter { it.at.hour <= 6 }.takeIf { it.size >= 4 }?.let { "${words(it.mean())} overnight" }, day.filter { it.afternoon }.takeIf { it.size >= 4 }?.let { "${words(it.mean())} in the afternoon" })
        .takeIf { it.isNotEmpty() }?.joinToString()
}

/** The station against URMA in calm and wind, night and afternoon. */
@Composable
fun AreaCard(h: Home, go: (LocalDate) -> Unit) {
    val c = look(); val gaps = Area.gaps
    var about by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Your spot against the area", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        Text(if (about) "Close" else "What is this?", color = c.s1, fontSize = 13.sp, modifier = Modifier.clickable { about = !about }.padding(horizontal = 6.dp, vertical = 8.dp))
    }
    if (about) { Text(Area.ABOUT, color = c.ink, fontSize = 13.sp); Text(Area.READING, color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(vertical = 6.dp)) }
    if (gaps.isEmpty()) { Text(Area.said.ifEmpty { "No hours to compare yet" }, color = c.soft, fontSize = 13.sp); return }
    Text("Against NOAA's URMA estimate, ${"%,d".format(java.util.Locale.US, gaps.size)} hours since ${gaps[0].date.format(dayName)}", color = c.soft, fontSize = 12.sp)
    Verdict(gaps, "the area", "For a month-by-month graph, fetch earlier hours below.", go)
    Text("NOAA NWS NCEP URMA, from NOAA's files on Amazon or, if those cannot be read, processed by dynamical.org, CC BY 4.0", color = c.soft, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
}

/** What the hours say of the station against another place, called [there]: the averages in wind and calm, by month, through the day and by how warm it was. [few] is said while there are no three months. */
@Composable
internal fun Verdict(gaps: List<AreaHour>, there: String, few: String?, go: (LocalDate) -> Unit) {
    val c = look()
    val rows = remember(gaps) { listOf("Calm nights, under ${Show.WIND(1f)}" to gaps.filter { it.night && it.wind < 1 }, "Windy nights, ${Show.WIND(5f)} or more" to gaps.filter { it.night && it.wind >= 5 }, "All nights, ${hourOf(21)} to ${hourOf(7)}" to gaps.filter { it.night }, "Afternoons, noon to ${hourOf(18)}" to gaps.filter { it.afternoon })
        .filter { it.second.size >= 20 }.map { (k, v) -> Triple(k, words(v.mean()), "${"%,d".format(java.util.Locale.US, v.size)} h") } }
    rows.forEach { (k, v, n) -> Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(k, color = c.soft, fontSize = 13.sp, modifier = Modifier.weight(1f)); Text(v, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Text(n, color = c.soft, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(64.dp)) } }
    val dew = remember(gaps) { gaps.filter { !it.dew.isNaN() } }
    if (dew.size >= 20) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) { val d = dew.map { it.dew }.average().toFloat()
        Text("Dew point, all hours", color = c.soft, fontSize = 13.sp, modifier = Modifier.weight(1f)); Text(if (abs(d) < 0.05f) "the same" else "${Show.GAP(abs(d), 1)} ${if (d < 0) "lower" else "higher"}", color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Text("${"%,d".format(java.util.Locale.US, dew.size)} h", color = c.soft, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(64.dp)) }
    val months = remember(gaps) { areaMonths(gaps) }
    if (months.size >= 3) MonthGraph(months, there) else if (few != null) Text(few, color = c.soft, fontSize = 12.sp)
    if (gaps.size >= 240) { ByHour(gaps, there); Scatter(gaps, there) }
    gaps.minBy { it.gap }.takeIf { it.gap < 0 }?.let { Line("Coldest hour against it", Show.GAP(-it.gap, 1), it.date, go) }
    gaps.maxBy { it.gap }.takeIf { it.gap > 0 }?.let { Line("Warmest hour against it", Show.GAP(it.gap, 1), it.date, go) }
}
