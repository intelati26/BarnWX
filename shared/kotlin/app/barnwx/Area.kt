package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import kotlin.math.*
import kotlin.random.Random

/** One hour at the station and in URMA: [gap] is how much warmer the station was, F. [wind] is the station's, NaN without an anemometer. */
class AreaHour(val t: Long, val gap: Float, val wind: Float) {
    val at = Instant.ofEpochSecond(t).atZone(zone)
    val date: LocalDate = at.toLocalDate()
    val night = at.hour >= 21 || at.hour <= 6
    val afternoon = at.hour in 12..17
}

/**
 * The station against the area around it: NOAA's hourly URMA temperature for the 2.5 km square the station is in. Off until the user turns it on,
 * because the square's number is sent to dynamical.org, which serves URMA free and without a key. The position itself is turned into that number here
 * and is neither sent nor kept. Its reads are whole maps on their side, so little is asked for: 30 days once, then a few hours at a time.
 */
object Area {
    private const val ON = "urma_on"
    private const val CELL = "urma_cell_key"                  // a place to within 2.5 km; named so that it stays out of backups
    private const val HOST = "https://api.dynamical.org"
    private const val PRODUCT = "noaa-urma-analysis-virtual"
    private const val HOUR = 3600L
    private const val PIECE = 48 * HOUR                       // ten seconds of work for them; about 120 hours of one variable is their limit for a request
    private const val BACK = 30 * 24 * HOUR

    var on by mutableStateOf(false)
        private set
    var said by mutableStateOf("")
        private set
    /** The stored hours, oldest first, and those that have a reading of the station. */
    var hours by mutableStateOf(LongArray(0) to FloatArray(0))
        private set
    var gaps by mutableStateOf(emptyList<AreaHour>())
        private set
    private var tried = 0L

    fun load(db: Sql) {
        val now = Settings.get(db, ON) == "yes"
        if (!now) { on = false; hours = LongArray(0) to FloatArray(0); gaps = emptyList(); return }
        hours = db.query("SELECT t, temp FROM urma ORDER BY t") { c -> val t = ArrayList<Long>(); val v = ArrayList<Float>(); while (c.next()) { t += c.getLong(0); v += c.getInt(1) / 10f }; t.toLongArray() to v.toFloatArray() }
        // the nearest reading within 5 minutes of each hour; plain SQL, because phones have older versions of SQLite
        gaps = db.query("SELECT u.t, u.temp, o.temp, o.wind, o.t FROM urma u JOIN obs o ON o.t >= u.t - 300 AND o.t <= u.t + 300 WHERE o.temp IS NOT NULL ORDER BY u.t") { c ->
            val out = ArrayList<AreaHour>(); var best = Long.MAX_VALUE
            while (c.next()) {
                val t = c.getLong(0); val far = abs(c.getLong(4) - t); val same = out.lastOrNull()?.t == t
                if (same && far >= best) continue
                if (same) out.removeAt(out.size - 1)
                out += AreaHour(t, (c.getInt(2) - c.getInt(1)) / 10f, if (c.isNull(3)) Float.NaN else c.getInt(3) / Field.WIND.scale); best = far
            }
            out
        }
        on = true
    }

    /** Turning it off stops every request and forgets the square; hours already stored stay, unseen. */
    fun turn(db: Sql, to: Boolean) { if (to) Settings.set(db, ON, "yes") else { Settings.remove(db, ON); Settings.remove(db, CELL) }; said = ""; tried = 0; load(db) }

    /** URMA at each of [t], drawn straight between its hours; NaN where an hour is missing. */
    fun line(t: LongArray): FloatArray { val (h, v) = hours
        return FloatArray(t.size) { i ->
            val j = h.binarySearch(t[i]); if (j >= 0) return@FloatArray v[j]
            val b = -j - 1
            if (b == 0 || b == h.size || h[b] - h[b - 1] > HOUR) Float.NaN else v[b - 1] + (v[b] - v[b - 1]) * (t[i] - h[b - 1]) / HOUR
        }
    }

    /** The column and row of the 2.5 km square holding a position, on the grid the service describes: Lambert conformal, 25 N, 95 W. Null outside the grid. */
    fun cell(lat: Double, lon: Double, x0: Double, x1: Double, nx: Int, y1: Double, y0: Double, ny: Int): Pair<Int, Int>? {
        val p = Math.toRadians(25.0); val n = sin(p); val f = cos(p) * tan(PI / 4 + p / 2).pow(n) / n; val r = 6371200.0
        val rho = { a: Double -> r * f / tan(PI / 4 + Math.toRadians(a) / 2).pow(n) }; val th = n * Math.toRadians(lon + 95)
        val col = ((rho(lat) * sin(th) - x0) / ((x1 - x0) / (nx - 1))).roundToInt(); val row = ((y1 - (rho(25.0) - rho(lat) * cos(th))) / ((y1 - y0) / (ny - 1))).roundToInt()
        return if (row in 0 until ny && col in 0 until nx) row to col else null
    }

    private class Stop(m: String) : IOException(m)

    /** One request. Nothing is asked again at once: the next hour is soon enough. */
    private fun ask(path: String, body: String? = null): JsonObject? {
        val (code, text) = try {
            val c = URI(HOST + path).toURL().openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000; c.readTimeout = 90_000; c.setRequestProperty("User-Agent", "weather-app"); c.setRequestProperty("Accept", "application/json")
                if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
                c.responseCode.let { it to if (it == 200) c.inputStream.bufferedReader().use { r -> r.readText() } else "" }
            } finally { c.disconnect() }
        } catch (e: IOException) { throw IOException("no connection to dynamical.org") }
        if (code == 404) return null                          // those hours are not there yet
        if (code != 200) throw IOException(if (code == 429 || code == 503) "dynamical.org is busy" else "dynamical.org answered with error $code")
        return try { Json.parseToJsonElement(text).jsonObject } catch (e: IllegalArgumentException) { throw odd() }
    }
    private fun odd() = IOException("dynamical.org sent something unexpected")

    private suspend fun findCell(db: Sql): String {
        val (lat, lon) = Live.position(db) ?: throw Stop("Ambient has no position for this station")
        return withContext(Dispatchers.IO) {
            val d = ask("/v1/data-products/$PRODUCT")?.get("dimensions")?.jsonObject ?: throw odd()
            fun side(k: String) = d[k]!!.jsonObject.let { o -> val e = o["extent"]!!.jsonArray; Triple(e[0].jsonPrimitive.double, e[1].jsonPrimitive.double, o["size"]!!.jsonPrimitive.int) }
            val (x, y) = try { side("x") to side("y") } catch (e: RuntimeException) { throw odd() }
            val (row, col) = cell(lat, lon, x.first, x.second, x.third, y.second, y.first, y.third) ?: throw Stop("URMA covers the lower 48 states and nearby, and this station is outside it")
            "$row,$col".also { Settings.set(db, CELL, it) }
        }
    }

    /** Fetches the hours after the last stored one, 30 days at most. Returns how many were new. */
    private suspend fun update(db: Sql, now: Long): Int {
        val cell = withContext(Dispatchers.IO) { Settings.get(db, CELL) } ?: findCell(db)
        val last = withContext(Dispatchers.IO) { db.query("SELECT MAX(t) FROM urma") { it.next(); if (it.isNull(0)) 0L else it.getLong(0) } }
        var from = maxOf(last + HOUR, (now - BACK) / HOUR * HOUR); val end = now / HOUR * HOUR + HOUR; var added = 0
        // the version of the archive to read is asked for at a fixed place, the middle of the country
        val a = Instant.ofEpochSecond(end - 25 * HOUR); val b = a.plusSeconds(HOUR)
        val snap = withContext(Dispatchers.IO) { ask("/v1/analyses", """{"queries":[{"dataProductId":"$PRODUCT","location":{"latitude":39.8,"longitude":-98.6},"startTime":"$a","endTime":"$b","variables":["temperature_2m"]}]}""") }
            ?.let { runCatching { it["results"]!!.jsonArray[0].jsonObject["snapshotId"]!!.jsonPrimitive.content }.getOrNull() }?.takeIf { it.all(Char::isLetterOrDigit) } ?: throw odd()
        while (from < end) {
            delay(2000)
            val to = minOf(from + PIECE, end)
            val o = withContext(Dispatchers.IO) { ask("/v1/data/$PRODUCT/$snap/points/$cell?variables=temperature_2m&startTime=${Instant.ofEpochSecond(from)}&endTime=${Instant.ofEpochSecond(to)}") }
            if (o != null) {
                val rows = try {
                    val v = o["data"]!!.jsonObject["temperature_2m"]!!.jsonArray
                    o["analysisTimes"]!!.jsonArray.mapIndexedNotNull { i, t -> v[i].jsonPrimitive.doubleOrNull?.let { c -> Instant.parse(t.jsonPrimitive.content).epochSecond to ((c * 9 / 5 + 32) * 10).roundToInt() } }
                } catch (e: RuntimeException) { throw odd() }
                withContext(Dispatchers.IO) { db.transaction { rows.forEach { (t, v) -> db.put("urma", "REPLACE", "t" to t, "temp" to v) } }; load(db) }
                added += rows.size; said = "$added hours fetched"
            }
            from = to
        }
        return added
    }

    /** Keeps it current while the app can be seen: a request when ten hours or more are missing (URMA itself is about six hours late). */
    @Composable
    fun Keep(db: Sql) {
        val owner = LocalLifecycleOwner.current
        LaunchedEffect(db, on, Live.asked, owner) {
            if (on) owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val now = System.currentTimeMillis() / 1000
                    if (now - tried >= HOUR && now - (hours.first.lastOrNull() ?: 0) >= 10 * HOUR) try {
                        if (withContext(Dispatchers.IO) { Settings.get(db, CELL) == null && !Live.ready(db) }) said = "This needs your Ambient keys once, to find the square your station is in."
                        else { tried = now; said = "Fetching"; val n = update(db, now); said = if (n == 0) "Checked at ${clockTime(now)}: nothing new yet" else "$n hours added at ${clockTime(now)}" }
                    } catch (e: Stop) { said = e.message!!; return@repeatOnLifecycle
                    } catch (e: IOException) { said = "Stopped: ${e.message}. It tries again in an hour." }
                    delay(HOUR * 1000 + Random.nextLong(300_000))
                }
            }
        }
    }

    const val ABOUT = "URMA is NOAA's hourly estimate of the temperature across the country, worked out from weather stations and a forecast model in squares about 1.6 miles wide. " +
        "Comparing it with your readings shows how your own spot differs from the area around it."
    const val READING = "Much colder on calm nights: cold air settles where you are, as in a low spot or open ground. " +
        "The same gap in wind or calm, day and night: more likely the sensor or where it is mounted. Warmer on sunny afternoons: often sun on the sensor. " +
        "URMA is an estimate too, so a degree or two means little."
}

/** The switch, what it sends, and what it did. */
@Composable
fun AreaChoice(db: Db) {
    val c = look(); val scope = rememberCoroutineScope()
    Text("Compare with the area", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    Text(Area.ABOUT, color = c.soft, fontSize = 13.sp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Fetch URMA for my area", color = c.ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(Area.on, { to -> scope.launch(Dispatchers.IO) { Area.turn(db.sql, to) } })
    }
    Text("When on, BarnWX asks dynamical.org, a free weather data service, for the 1.6-mile square your station is in. That square's number is sent, not your position, name or keys. " +
        "It starts with the last 30 days and adds new hours while the app is open. U.S. lower 48 only.", color = c.soft, fontSize = 13.sp)
    if (Area.on && Area.said.isNotEmpty()) Text(Area.said, color = c.ink, fontSize = 14.sp)
}

private fun List<AreaHour>.mean() = map { it.gap }.average().toFloat()
private fun words(v: Float) = if (abs(v) < 0.05f) "the same" else "${num(abs(v), 1)}\u00B0 ${if (v < 0) "colder" else "warmer"}"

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
    Text("Against NOAA's URMA estimate, ${"%,d".format(gaps.size)} hours since ${gaps[0].date.format(dayName)}", color = c.soft, fontSize = 12.sp)
    val rows = remember(gaps) { listOf("Calm nights, under 1 mph" to gaps.filter { it.night && it.wind < 1 }, "Windy nights, 5 mph or more" to gaps.filter { it.night && it.wind >= 5 }, "All nights, 9 PM to 7 AM" to gaps.filter { it.night }, "Afternoons, noon to 6 PM" to gaps.filter { it.afternoon })
        .filter { it.second.size >= 20 }.map { (k, v) -> Triple(k, words(v.mean()), "${"%,d".format(v.size)} h") } }
    rows.forEach { (k, v, n) -> Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(k, color = c.soft, fontSize = 13.sp, modifier = Modifier.weight(1f)); Text(v, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Text(n, color = c.soft, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(64.dp)) } }
    gaps.minBy { it.gap }.takeIf { it.gap < 0 }?.let { Line("Coldest hour against it", "${num(-it.gap, 1)}\u00B0", it.date, go) }
    gaps.maxBy { it.gap }.takeIf { it.gap > 0 }?.let { Line("Warmest hour against it", "${num(it.gap, 1)}\u00B0", it.date, go) }
    Text("NOAA NWS NCEP URMA data processed by dynamical.org, CC BY 4.0", color = c.soft, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
}
