package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.tukaani.xz.XZInputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln

/** A long-term station and its 1991-2020 average high and low for each of the year's 366 days. */
class Normals(val id: String, val name: String, val years: Int, private val high: ShortArray, private val low: ShortArray) {
    fun high(d: LocalDate) = high[slot(d)] / 10f
    fun low(d: LocalDate) = low[slot(d)] / 10f

    /** How far the middle of the day's high and low is from the average one; null for a day whose real high or low may be missing. */
    fun off(d: Day): Float? = if (!d.whole || d.lowOpen || d.highOpen) null else (d.tmax + d.tmin) / 2 - (high(d.date) + low(d.date)) / 2
}

/** The usual dew point of each day at a station: the 1991-2020 normal and the 10th and 90th percentiles, between which it lies four times in five. */
class DewNormals(val name: String, val miles: Int, private val mid: ShortArray, private val low: ShortArray, private val high: ShortArray) {
    fun normal(d: LocalDate) = mid[slot(d)] / 10f
    fun low(d: LocalDate) = low[slot(d)] / 10f
    fun high(d: LocalDate) = high[slot(d)] / 10f
    /** In a few words, or null without a dew point. */
    fun word(dew: Float, d: LocalDate): String? = if (dew.isNaN()) null else (if (dew > high(d)) "humid" else if (dew < low(d)) "dry" else "usual") + " for " + d.format(DateTimeFormatter.ofPattern("MMM"))
    /** The day's mean moisture, as a dew point, against the normal. */
    fun off(d: Day): Float? = if (!d.whole || d.vapor.isNaN() || d.vapor <= 0f) null else ln(d.vapor / 6.112).let { 243.5 * it / (17.67 - it) * 1.8 + 32 }.toFloat() - normal(d.date)
}

/**
 * The average days are measured against: NOAA's normals for the U.S. station with a long record nearest the user's own.
 * All of them are in the app (tools/normals.py), so finding the nearest sends nothing anywhere. Settings keep which stations are near, never the position.
 */
object Climate {
    const val CHOSEN = "climate_station"
    const val NEAR = "climate_near"
    class Site(val id: String, val name: String, val lat: Double, val lon: Double, val years: Int, val index: Int)

    var normals by mutableStateOf<Normals?>(null)
        private set

    var dew by mutableStateOf<DewNormals?>(null)
        private set

    private class File(val sites: List<Site>, val data: ByteArray, val start: Int)
    private fun read(name: String = "normals"): File {
        val b = XZInputStream(Climate::class.java.getResourceAsStream("/$name.xz")!!).use { it.readBytes() }
        var end = 1; while (b[end] != 10.toByte() || b[end - 1] != 10.toByte()) end++
        val sites = String(b, 0, end - 1, Charsets.UTF_8).lines().mapIndexed { i, l -> l.split('\t').let { Site(it[0], it[1], it[2].toDouble(), it[3].toDouble(), it[4].toInt(), i) } }
        return File(sites, b, end + 1)
    }

    /** Every station, for the search in Settings. */
    fun sites(): List<Site> = read().sites

    private const val SIZE = 367          // bytes for one station's year
    private fun year(f: File, k: Int): ShortArray {
        val at = f.start + k * SIZE; var v = (f.data[at].toInt() shl 8) or (f.data[at + 1].toInt() and 255); var step = 0
        return ShortArray(366) { i -> if (i > 0) { step += f.data[at + 1 + i]; v += step }; v.toShort() }
    }

    /** Where the climate station is: latitude and longitude. */
    var place: Pair<Double, Double>? = null
        private set

    private const val CLOSE = "near_average"
    private var chosen by mutableStateOf(3f)
    /** A day no further than this from the average, °F, counts as near it: the user's choice, or the nearest to it among those of the unit shown. */
    val close get() = Units.close.minBy { abs(it - chosen) }
    fun close(db: Sql, v: Float) { Settings.set(db, CLOSE, "$v".removeSuffix(".0")); chosen = v }

    fun load(db: Sql) {
        chosen = Settings.get(db, CLOSE)?.toFloatOrNull()?.takeIf { it in 0.5f..6f } ?: 3f
        val id = Settings.get(db, CHOSEN)
        if (id == normals?.id) return
        if (id == null) { normals = null; dew = null; place = null; return }
        val f = read(); val home = f.sites.firstOrNull { it.id == id }
        place = home?.let { it.lat to it.lon }
        normals = home?.let { Normals(it.id, it.name, it.years, year(f, it.index), year(f, f.sites.size + it.index)) }
        // fewer stations have dew point normals, so it is the one nearest the climate station; the user's own position is not needed
        dew = home?.let { h -> val w = read("dew"); val n = w.sites.size
            w.sites.map { it to miles(h.lat, h.lon, it) }.minByOrNull { it.second }?.takeIf { it.second <= 100 }?.let { (s, far) -> DewNormals(s.name, Math.round(far).toInt(), year(w, s.index), year(w, n + s.index), year(w, 2 * n + s.index)) } }
    }

    /** [all] by their distance from the climate station; the user's own position is not kept. */
    fun around(all: List<Site>): List<Site> = place?.let { (a, b) -> all.sortedBy { miles(a, b, it) } }.orEmpty()

    fun choose(db: Sql, id: String) { Settings.set(db, CHOSEN, id); load(db) }

    fun known(db: Sql) = Settings.get(db, NEAR) != null
    fun near(db: Sql): List<String> = Settings.get(db, NEAR).orEmpty().split(',').filter { it.isNotEmpty() }

    /** Remembers the five nearest stations and, if none is chosen yet, takes the first. None within 100 miles: outside the United States. */
    fun locate(db: Sql, lat: Double, lon: Double) {
        val near = read().sites.map { it to miles(lat, lon, it) }.filter { it.second <= 100 }.sortedBy { it.second }.take(5).map { it.first.id }
        Settings.set(db, NEAR, near.joinToString(","))
        if (Settings.get(db, CHOSEN) == null) near.firstOrNull()?.let { choose(db, it) }
    }
    private fun miles(lat: Double, lon: Double, s: Site): Double {
        val x = (s.lon - lon) * cos(Math.toRadians((lat + s.lat) / 2)); val y = s.lat - lat
        return Math.hypot(x, y) * 69.1
    }
}

/** "+6" or "\u22123": whole degrees from the average. */
fun off(v: Float, dec: Int = 0): String = num(abs(v), dec).let { if (v.isNaN() || it.toFloat() == 0f) it else (if (v > 0) "+" else "\u2212") + it }

/** Days further from the average than the user calls near, and the rest. */
class Balance(offs: List<Float>, close: Float = Climate.close) {
    val above = offs.count { it > close }; val below = offs.count { it < -close }; val near = offs.size - above - below
    val mean = if (offs.isEmpty()) Float.NaN else offs.average().toFloat()
    val text get() = "$above above, $below below" + if (near > 0) ", $near near" else ""
}
fun Normals.balance(days: List<Day>) = Balance(days.mapNotNull(::off))

private val full = DateTimeFormatter.ofPattern("d MMM yyyy")

/** Days above and below average each year, the days furthest from it, and the longest runs. */
@Composable
fun Against(h: Home, n: Normals, go: (LocalDate) -> Unit) {
    val c = look()
    Text("Above and below average", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    Text("Middle of each day's high and low against the 1991\u20132020 average at ${n.name}", color = c.soft, fontSize = 12.sp)
    val years = remember(h, n, Climate.close) { h.days.groupBy { it.date.year }.toSortedMap(reverseOrder()).map { (y, d) -> y to n.balance(d) } }
    years.forEach { (y, b) -> if (!b.mean.isNaN()) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("$y", color = c.soft, fontSize = 13.sp, modifier = Modifier.width(48.dp))
        Text(b.text, color = c.ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text("${Show.GAP.off(b.mean, 1)} overall", color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    } }
    val offs = remember(h, n) { h.days.mapNotNull { d -> n.off(d)?.let { d to it } } }
    offs.maxByOrNull { it.second }?.takeIf { it.second > 0 }?.let { (d, v) -> Line("Furthest above", Show.GAP.off(v, 1), d.date, go) }
    offs.minByOrNull { it.second }?.takeIf { it.second < 0 }?.let { (d, v) -> Line("Furthest below", Show.GAP.off(v, 1), d.date, go) }
    for ((name, sign) in listOf("above" to 1, "below" to -1)) {
        val all = remember(h, n, Climate.close) { runs(h.days) { d -> n.off(d)?.let { it * sign > Climate.close } } }
        all.maxByOrNull { it.days }?.let { Line("Longest run $name", if (it.days == 1) "1 day" else "${it.days} days", it.from, go) }
    }
}

internal fun closeText(v: Float) = Show.GAP.n(v, 1).removeSuffix(".0") + Show.GAP.unit
/** How far from the average still counts as near it. */
@Composable
fun CloseChoice(db: Db) = Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
    Text("Near average, within", color = look().soft, fontSize = 13.sp)
    Units.close.forEach { v -> Choice(closeText(v), v == Climate.close) { Climate.close(db.sql, v) } }
}

/** Which station the average comes from: the nearest ones, or any by name. */
@Composable
fun ClimateChoice(db: Db) {
    val c = look(); val scope = rememberCoroutineScope(); val n = Climate.normals
    val sites by produceState(emptyList<Climate.Site>()) { value = withContext(Dispatchers.IO) { Climate.sites() } }
    var find by remember { mutableStateOf("") }
    val near = remember(n, Live.busy) { Climate.near(db.sql) }
    Text("Climate average", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    Text(if (n == null) "Choose a long-term station to see which days are above or below average." else "${n.name}, ${n.years} years of 1991\u20132020", color = c.ink, fontSize = 14.sp)
    if (n != null) CloseChoice(db)
    if (n != null) Text(Climate.dew?.let { "Dew point normals: ${it.name}" + if (it.miles > 0) ", ${Show.FAR.words(it.miles.toFloat())} from there" else "" } ?: "No dew point normals within ${Show.FAR.words(100f)} of there", color = c.soft, fontSize = 13.sp)
    Text("NOAA averages for 2,272 U.S. stations are part of the app. With Ambient keys or an airport the nearest is found on this $deviceName; your location is not sent anywhere, and only the names of the nearby stations are kept.", color = c.soft, fontSize = 13.sp)
    val shown = if (find.length >= 3) sites.like(find).take(8) else near.mapNotNull { id -> sites.firstOrNull { it.id == id } }
    if (find.length < 3 && shown.isNotEmpty()) Text("Nearest first", color = c.soft, fontSize = 12.sp)
    shown.forEach { s ->
        Text(s.name + if (s.id == n?.id) "  \u2713" else "", color = c.ink, fontSize = 14.sp, fontWeight = if (s.id == n?.id) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.fillMaxWidth().clickable { scope.launch(Dispatchers.IO) { Climate.choose(db.sql, s.id) }; find = "" }.padding(vertical = 8.dp))
    }
    if (find.length >= 3 && shown.isEmpty() && sites.isNotEmpty()) Text("No station by that name", color = c.soft, fontSize = 13.sp)
    OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), label = { Text("Find another station by name") }, singleLine = true)
}
