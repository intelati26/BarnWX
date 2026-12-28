package app.barnwx

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.LocalDate
import java.time.Month
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A station's daily record from [start] (a day number) on, one place for every calendar day; NaN where a value is missing. The user's own station fits in it as well. */
class Past(val id: String, val name: String, val start: Long, val hi: FloatArray, val lo: FloatArray, val rain: FloatArray, val snow: FloatArray) {
    val size get() = hi.size
    /** Each day's year, month and day as one number, 20261225. */
    val on = IntArray(size).also { var d = LocalDate.ofEpochDay(start); for (i in it.indices) { it[i] = d.year * 10000 + d.monthValue * 100 + d.dayOfMonth; d = d.plusDays(1) } }
    fun date(i: Int): LocalDate = LocalDate.ofEpochDay(start + i)
    fun index(d: LocalDate) = (d.toEpochDay() - start).toInt()
    private fun make(f: (Float, Float) -> Float) = FloatArray(size) { f(hi[it], lo[it]) }          // NaN if either is
    fun of(v: Value): FloatArray = when (v) {
        Value.HIGH -> hi; Value.LOW -> lo; Value.RAIN -> rain; Value.SNOW -> snow
        Value.MEAN -> make { a, b -> (a + b) / 2 }
        else -> make { a, b -> degrees(v, a, b) }
    }
    val firstYear by lazy { on[hi.indices.firstOrNull { !hi[it].isNaN() || !rain[it].isNaN() } ?: 0] / 10000 }
    val snows by lazy { snow.any { !it.isNaN() } }

    companion object {
        /** The user's own days, those that are over, are whole and have their real high and low. [newestFirst] as the app keeps them. */
        fun mine(newestFirst: List<Day>, now: Long = System.currentTimeMillis() / 1000): Past {
            if (newestFirst.isEmpty()) return FloatArray(1) { Float.NaN }.let { Past("", "Your station", LocalDate.now().toEpochDay(), it, it, it, it) }          // no outdoor thermometer
            val a = newestFirst.last().date.toEpochDay(); val n = (newestFirst.first().date.toEpochDay() - a).toInt() + 1
            val p = Array(4) { FloatArray(n) { Float.NaN } }
            for (d in newestFirst) { val i = (d.date.toEpochDay() - a).toInt(); if (!d.whole || d.end > now) continue; if (!d.highOpen) p[0][i] = d.tmax; if (!d.lowOpen) p[1][i] = d.tmin; p[2][i] = d.rain }
            return Past("", "Your station", a, p[0], p[1], p[2], p[3])
        }

        /** ACIS's plain text: the name, then a line for each day: date, high, low, rain, snow. M is missing, T a trace; a letter behind a number marks a total of several days. */
        fun read(id: String, lines: List<String>): Past {
            val rows = lines.filter { it.length > 11 && it[4] == '-' && it[7] == '-' && it[10] == ',' }
            if (rows.isEmpty()) throw IOException("no days in this record")
            val a = LocalDate.parse(rows.first().take(10)).toEpochDay(); val n = (LocalDate.parse(rows.last().take(10)).toEpochDay() - a).toInt() + 1
            val p = Array(4) { FloatArray(n) { Float.NaN } }
            for (r in rows) { val i = (LocalDate.parse(r.take(10)).toEpochDay() - a).toInt(); r.substring(11).split(',').take(4).forEachIndexed { k, s -> p[k][i] = if (s == "T") 0f else s.trimEnd('A').toFloatOrNull() ?: Float.NaN } }
            return Past(id, lines.first(), a, p[0], p[1], p[2], p[3])
        }
    }
}

enum class Value(val label: String, val show: Show, val dec: Int) {
    HIGH("High", Show.TEMP, 0), LOW("Low", Show.TEMP, 0), MEAN("Mean", Show.TEMP, 0), RAIN("Rain", Show.RAIN, 2), SNOW("Snow", Show.SNOW, 1), HEAT("Heating", Show.DAYS, 0), COOL("Cooling", Show.DAYS, 0), GROW("Growing", Show.DAYS, 0);
    val temp get() = ordinal < 3
    val ways get() = if (temp) listOf(Way.AVG, Way.TOP, Way.BOTTOM, Way.DAYS) else if (this == RAIN || this == SNOW) listOf(Way.TOTAL, Way.TOP, Way.DAYS) else listOf(Way.TOTAL)
}
enum class Way(val label: String) { AVG("Average"), TOP("Highest"), BOTTOM("Lowest"), TOTAL("Total"), DAYS("Days") }

/** What is asked of a record: a value, how a year of it becomes one number, and for [Way.DAYS] the [limit] a day has to reach or stay at. [months] are the ones that count, all of them when empty. */
data class Ask(val value: Value, val way: Way, val above: Boolean, val limit: Float, val months: Set<Int> = emptySet()) {
    /** Cold things are counted from July to June, so that a winter stays in one piece. */
    val cold = value == Value.SNOW || value == Value.HEAT || way == Way.BOTTOM || (way == Way.DAYS && value.temp && !above)
    val winter = months.isNotEmpty() && 12 in months && 1 in months
    /** Rain and snow stay under a limit, so that "less than any" is a dry day. */
    fun meets(v: Float) = if (above) v >= limit else if (value.temp) v <= limit else v < limit
    fun counts(on: Int) = months.isEmpty() || on / 100 % 100 in months
    /** The year a day belongs to; a season that runs past New Year is named by its second year. */
    fun year(on: Int): Int { val m = on / 100 % 100; return on / 10000 + if (months.isEmpty() && cold && m >= 7 || winter && m == 12) 1 else 0 }
    fun name(year: Int) = if (months.isEmpty() && cold || winter) "${year - 1}\u2013${"%02d".format(java.util.Locale.US, year % 100)}" else "$year"
}

/** Every share of [v], which must be sorted, as numpy and pandas work it out. */
fun quantile(v: FloatArray, q: Float): Float { if (v.isEmpty()) return Float.NaN; val x = (v.size - 1) * q; val i = x.toInt(); return if (i + 1 < v.size) v[i] + (v[i + 1] - v[i]) * (x - i) else v[i] }

/** The day's place in a year of 366. */
private val before = IntArray(13).also { for (m in 1..12) it[m] = LocalDate.of(2020, m, 1).dayOfYear - 1 }
fun slot(on: Int, july: Boolean): Int { val k = before[on / 100 % 100] + on % 100 - 1; return if (july) (k + 366 - 182) % 366 else k }
fun slotDate(k: Int, july: Boolean): LocalDate = LocalDate.ofYearDay(2020, (if (july) (k + 182) % 366 else k) + 1)

/** The questions Explore can put to a record. A year with fewer than nine days in ten is left out, except the one under way. */
object Study {
    private const val ENOUGH = 0.9f
    class Year(val year: Int, val value: Float, val days: Int, /** Still under way. */ val open: Boolean)

    private class Sum(val ask: Ask) {
        var n = 0; var s = 0.0; var v = Float.NaN
        fun add(x: Float) { if (x.isNaN()) return; n++
            when (ask.way) { Way.AVG, Way.TOTAL -> s += x; Way.DAYS -> if (ask.meets(x)) s += 1; Way.TOP -> if (v.isNaN() || x > v) v = x; Way.BOTTOM -> if (v.isNaN() || x < v) v = x } }
        fun now() = if (n == 0) Float.NaN else when (ask.way) { Way.AVG -> (s / n).toFloat(); Way.TOTAL, Way.DAYS -> s.toFloat(); else -> v }
    }
    private class Season(val year: Int, val from: Int, val to: Int)          // places in the record, both ends included
    /** The runs of days that make each year of [a]; [due] is how many days such a year has. */
    private fun seasons(p: Past, a: Ask): List<Season> {
        val out = ArrayList<Season>(); var y = Int.MIN_VALUE; var from = 0; var to = 0
        for (i in p.on.indices) { if (!a.counts(p.on[i])) continue; val k = a.year(p.on[i]); if (k != y) { if (y != Int.MIN_VALUE) out += Season(y, from, to); y = k; from = i }; to = i }
        if (y != Int.MIN_VALUE) out += Season(y, from, to)
        return out
    }
    private fun due(a: Ask) = if (a.months.isEmpty()) 365 else a.months.sumOf { Month.of(it).minLength() }
    /** True until the season's last day is in the record. */
    private fun open(p: Past, a: Ask, s: Season): Boolean { if (s.to != p.size - 1) return false; val next = p.date(s.to).plusDays(1); return a.counts(next.year * 10000 + next.monthValue * 100 + 1) && a.year(next.year * 10000 + next.monthValue * 100 + next.dayOfMonth) == s.year }

    fun years(p: Past, a: Ask): List<Year> {
        val v = p.of(a.value)
        return seasons(p, a).mapNotNull { s -> val sum = Sum(a); for (i in s.from..s.to) sum.add(v[i]); val o = open(p, a, s); if (sum.n > 0 && (sum.n >= due(a) * ENOUGH || o)) Year(s.year, sum.now(), sum.n, o) else null }
    }

    /** The year so far: the running number of the [now] year against every whole year. Lines have 366 places, from January or July. */
    class Pace(val july: Boolean, val years: Int, val low: FloatArray, val p10: FloatArray, val avg: FloatArray, val p90: FloatArray, val high: FloatArray, val now: FloatArray, val year: Int)
    fun running(p: Past, a: Ask, year: Int): FloatArray {
        val v = p.of(a.value); val out = FloatArray(366) { Float.NaN }; val sum = Sum(a); var last = -1
        for (i in p.on.indices) if (a.year(p.on[i]) == year) { sum.add(v[i]); val k = slot(p.on[i], a.cold); for (j in last + 1 until k) out[j] = if (last >= 0) out[last] else Float.NaN; out[k] = sum.now(); last = k }
        return out
    }
    fun pace(p: Past, ask: Ask): Pace? {
        val a = ask.copy(months = emptySet()); val all = years(p, a); val whole = all.filter { !it.open }; val now = all.lastOrNull()?.takeIf { it.open }?.year ?: whole.lastOrNull()?.year ?: return null
        val lines = whole.map { running(p, a, it.year) }
        val sorted = Array(366) { k -> FloatArray(lines.size) { lines[it][k] }.filter { !it.isNaN() }.toFloatArray().also { it.sort() } }
        fun q(x: Float) = FloatArray(366) { quantile(sorted[it], x) }
        return Pace(a.cold, whole.size, q(0f), q(0.1f), FloatArray(366) { if (sorted[it].isEmpty()) Float.NaN else sorted[it].average().toFloat() }, q(0.9f), q(1f), running(p, a, now), now)
    }

    /** Each calendar day's records, and what is usual around it: the days up to a week away in every year. */
    class Usual(val low: FloatArray, val lowYear: IntArray, val p10: FloatArray, val mid: FloatArray, val p90: FloatArray, val high: FloatArray, val highYear: IntArray, val years: Int)
    fun usual(p: Past, value: Value): Usual {
        val v = p.of(value); val on = Array(366) { ArrayList<Float>() }; val low = FloatArray(366) { Float.NaN }; val high = FloatArray(366) { Float.NaN }; val ly = IntArray(366); val hy = IntArray(366)
        for (i in v.indices) { val x = v[i]; if (x.isNaN()) continue; val k = slot(p.on[i], false); on[k] += x
            if (low[k].isNaN() || x <= low[k]) { low[k] = x; ly[k] = p.on[i] / 10000 }; if (high[k].isNaN() || x >= high[k]) { high[k] = x; hy[k] = p.on[i] / 10000 } }          // the latest of equals
        val near = Array(366) { k -> (-7..7).flatMap { on[(k + it + 366) % 366] }.toFloatArray().also { it.sort() } }
        return Usual(low, ly, FloatArray(366) { quantile(near[it], 0.1f) }, FloatArray(366) { if (near[it].isEmpty()) Float.NaN else near[it].average().toFloat() }, FloatArray(366) { quantile(near[it], 0.9f) }, high, hy, on.maxOf { it.size })
    }
    /** The last twelve months of a record in the places of a calendar year. */
    fun latest(p: Past, value: Value): FloatArray { val v = p.of(value); val out = FloatArray(366) { Float.NaN }; val y = p.on.last() / 10000; for (i in v.indices) if (p.on[i] / 10000 == y) out[slot(p.on[i], false)] = v[i]; return out }

    /** How many of the years each calendar day passed, and the share smoothed over a week. */
    class Chance(val july: Boolean, val hit: IntArray, val of: IntArray, val smooth: FloatArray)
    fun chance(p: Past, a: Ask): Chance {
        val v = p.of(a.value); val hit = IntArray(366); val of = IntArray(366)
        for (i in v.indices) if (!v[i].isNaN()) { val k = slot(p.on[i], a.cold); of[k]++; if (a.meets(v[i])) hit[k]++ }
        return Chance(a.cold, hit, of, FloatArray(366) { k -> var h = 0; var n = 0; for (j in -3..3) { h += hit[(k + j + 366) % 366]; n += of[(k + j + 366) % 366] }; if (n == 0) Float.NaN else 100f * h / n })
    }

    /** The first and last day of each year that passes, as places in the year; -1 for a year without one. */
    class Ends(val year: Int, val first: Int, val last: Int, val open: Boolean)
    fun ends(p: Past, ask: Ask): List<Ends> {
        val a = ask.copy(way = Way.DAYS, months = emptySet()); val v = p.of(a.value); val full = years(p, a).associateBy { it.year }
        return seasons(p, a).mapNotNull { s -> val y = full[s.year] ?: return@mapNotNull null; var f = -1; var l = -1; for (i in s.from..s.to) if (a.meets(v[i])) { val k = slot(p.on[i], a.cold); if (f < 0) f = k; l = k }; Ends(s.year, f, l, y.open) }
    }

    /** Runs of days that pass, oldest first; a missing day ends one. */
    class Spell(val from: LocalDate, val days: Int, val year: Int)
    fun spells(p: Past, ask: Ask): List<Spell> {
        val a = ask.copy(way = Way.DAYS, months = emptySet()); val v = p.of(a.value); val out = ArrayList<Spell>(); var n = 0
        for (i in 0..v.size) { if (i < v.size && a.meets(v[i])) n++ else { if (n > 0) out += Spell(p.date(i - n), n, a.year(p.on[i - 1])); n = 0 } }
        return out
    }

    /** How often each temperature comes up in the chosen months, in steps of [STEP] degrees from [from]; shares in percent. */
    const val STEP = 2
    class Often(val from: Int, val share: FloatArray, val sorted: FloatArray) { val mean = if (sorted.isEmpty()) Float.NaN else sorted.average().toFloat() }
    fun often(p: Past, value: Value, months: Set<Int>, from: Int, bins: Int): Often {
        val v = p.of(value); val all = v.indices.filter { !v[it].isNaN() && (months.isEmpty() || p.on[it] / 100 % 100 in months) }.map { v[it] }.toFloatArray().also { it.sort() }; val c = FloatArray(bins)
        all.forEach { val k = floor((it.roundToInt() - from) / STEP.toFloat()).toInt(); if (k in 0 until bins) c[k] += 100f / all.size }
        return Often(from, c, all)
    }

    /** The user's station against another over the days both have: how much warmer its highs and lows are, and both rains. [month] 0 is all of them. */
    class Gap(val month: Int, val days: Int, val high: Float, val low: Float, val mine: Float, val theirs: Float, val wet: Int, /** The share of days with the warmer high, percent. */ val warm: Float = Float.NaN)
    fun gaps(mine: Past, p: Past): List<Gap> = (0..12).map { m ->
        var h = 0.0; var hn = 0; var l = 0.0; var ln = 0; var a = 0.0; var b = 0.0; var rn = 0; var w = 0
        for (i in 0 until mine.size) { if (m > 0 && mine.on[i] / 100 % 100 != m) continue; val j = (mine.start + i - p.start).toInt(); if (j !in 0 until p.size) continue
            (mine.hi[i] - p.hi[j]).let { if (!it.isNaN()) { h += it; hn++; if (it > 0) w++ } }; (mine.lo[i] - p.lo[j]).let { if (!it.isNaN()) { l += it; ln++ } }
            if (!mine.rain[i].isNaN() && !p.rain[j].isNaN()) { a += mine.rain[i]; b += p.rain[j]; rn++ } }
        Gap(m, min(hn, ln), if (hn == 0) Float.NaN else (h / hn).toFloat(), if (ln == 0) Float.NaN else (l / ln).toFloat(), if (rn == 0) Float.NaN else a.toFloat(), if (rn == 0) Float.NaN else b.toFloat(), rn, if (hn == 0) Float.NaN else 100f * w / hn)
    }

    /** Where the wind blew from: the share of readings from each of 16 directions in each class of speed, in percent. Calm readings have no direction. */
    const val CALM = 2.3f          // mph, or less: 2 knots, what the airport stations (ASOS) report as calm
    /** Where the classes of speed end, mph: round numbers in the unit shown. */
    val speeds get() = Units.speeds.map { Show.WIND.back(it.toFloat()) }
    class Rose(val share: Array<FloatArray>, val calm: Float, val n: Int, val mean: Float)
    fun rose(db: Sql, months: Set<Int>, hours: IntRange?): Rose {
        val g = Winds(); var hour = Long.MIN_VALUE; var ok = false
        db.query("SELECT t, ${Field.WIND.col}, ${Field.DIR.col} FROM obs WHERE ${Field.WIND.col} IS NOT NULL") { r -> while (r.next()) {
            val t = r.getLong(0); if (t / 900 != hour) { hour = t / 900; val z = java.time.Instant.ofEpochSecond(t).atZone(zone); ok = (months.isEmpty() || z.monthValue in months) && (hours == null || z.hour in hours) }          // no zone changes within a quarter hour
            if (ok) g.add(r.getInt(1) / Field.WIND.scale, if (r.isNull(2)) Float.NaN else r.getInt(2) / Field.DIR.scale) } }
        return g.rose()
    }
    /** The same for readings already at hand. */
    fun rose(r: Readings): Rose { val g = Winds(); val w = r[Field.WIND]; val d = r[Field.DIR]; for (i in 0 until r.size) if (!w[i].isNaN()) g.add(w[i], d[i]); return g.rose() }
    private class Winds {
        val speeds = Study.speeds; val c = Array(16) { IntArray(speeds.size + 1) }; var calm = 0; var n = 0; var sum = 0.0
        fun add(w: Float, dir: Float) { if (w > CALM && dir.isNaN()) return; n++; sum += w; if (w <= CALM) calm++ else c[(dir / 22.5f).roundToInt() % 16][speeds.count { w >= it }]++ }
        fun rose() = Rose(Array(16) { d -> FloatArray(speeds.size + 1) { 100f * c[d][it] / max(1, n) } }, 100f * calm / max(1, n), n, (sum / max(1, n)).toFloat())
    }
}

/**
 * The daily records of long-term stations near the user, from ACIS, the service the Regional Climate Centers run for NOAA's stations. One is fetched only when
 * the user asks for it. It is kept in a file beside the database, not in it: it can always be fetched again, so it is not in backups. ACIS is told the station's number, nothing else.
 */
object Nearby {
    private const val HOST = "https://data.rcc-acis.org"
    private var host = HOST
    private var dir: File? = null
    private val one = Mutex()
    /** The stations near the user, nearest first, with the one chosen for averages in front if it is another, then those the user added. */
    var sites by mutableStateOf(emptyList<Pair<String, String>>())
        private set
    var records by mutableStateOf(emptyMap<String, Past>())
        private set
    var busy by mutableStateOf<String?>(null)
        private set
    /** What went wrong, and at which station. */
    var said by mutableStateOf<Pair<String, String>?>(null)
        private set

    private const val ADDED = "nearby_added"
    /** The stations the user has added to the row, wherever they are. */
    var added by mutableStateOf(emptyList<String>())
        private set
    fun add(db: Sql, s: Climate.Site) { if (sites.any { it.first == s.id }) return; added = added + s.id; Settings.set(db, ADDED, added.joinToString(",")); sites = sites + (s.id to s.name) }
    /** Takes an added station away with its stored record, which can be fetched again. */
    fun remove(db: Sql, id: String) { if (busy == id || id !in added) return; added = added - id; Settings.set(db, ADDED, added.joinToString(",")); sites = sites.filter { it.first != id }; records = records - id; file(id).delete() }

    private fun file(id: String) = File(dir, id.filter { it.isLetterOrDigit() } + ".csv.gz")

    suspend fun load(db: Db) = withContext(Dispatchers.IO) { one.withLock {
        host = db.sql.query("SELECT v FROM meta WHERE k = 'nearby_server'") { if (it.next()) it.getString(0) else HOST }          // set only by tests
        dir = File(db.folder, "nearby")
        val names = Climate.sites().associate { it.id to it.name }; val near = Climate.near(db.sql); val own = Climate.normals?.id
        added = Settings.get(db.sql, ADDED).orEmpty().split(',').filter { it in names }
        val ids = ((if (own == null || own in near) near else listOf(own) + near) + added).distinct()
        records = ids.filter { file(it).isFile }.mapNotNull { id -> records[id]?.let { id to it } ?: try { id to Past.read(id, lines(id)) } catch (e: Exception) { file(id).delete(); null } }.toMap()          // a damaged file is fetched again
        sites = ids.mapNotNull { id -> names[id]?.let { id to it } }
    } }
    private fun lines(id: String) = GZIPInputStream(file(id).inputStream()).use { it.bufferedReader().readLines() }

    /** The whole record the first time; later only its last two months, where days may have been added or corrected. */
    suspend fun fetch(id: String, now: LocalDate = LocalDate.now()) = withContext(Dispatchers.IO) { one.withLock {
        busy = id; said = null
        try {
            val had = if (id in records) lines(id) else emptyList()
            val from = had.lastOrNull()?.let { LocalDate.parse(it.take(10)).minusDays(60).toString() }
            val got = ask(id, from ?: "por", if (from == null) "por" else now.toString())
            val all = if (from == null) got else had.filter { it.length < 11 || it[4] != '-' || it.take(10) < from } + got.drop(1).filter { it.take(10) >= from }
            val p = Past.read(id, all)
            dir!!.mkdirs(); val part = File(dir, "part"); GZIPOutputStream(part.outputStream()).bufferedWriter().use { w -> all.forEach { w.write(it); w.write("\n") } }
            file(id).delete(); if (!part.renameTo(file(id))) throw IOException("the record could not be stored")
            records = records + (id to p)
        } catch (e: Exception) { said = id to when (e.real()) { is java.net.UnknownHostException, is java.net.ConnectException -> "No connection"; is java.net.SocketTimeoutException -> "ACIS took too long"; else -> "Not fetched: ${e.why}" }; if (id in records) file(id).setLastModified(System.currentTimeMillis()) }          // next try tomorrow
        finally { busy = null }
    } }
    /** A stored record is brought up to date at most once a day, and only when it is looked at. */
    suspend fun freshen(id: String) { if (id in records && System.currentTimeMillis() - file(id).lastModified() > 20 * 3600_000L) fetch(id) }

    private fun ask(id: String, from: String, to: String): List<String> {
        val c = URI("$host/StnData").toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 60_000; c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("User-Agent", "weather-app"); c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write("""{"sid":"$id","sdate":"$from","edate":"$to","elems":["maxt","mint","pcpn","snow"],"output":"csv"}""".toByteArray()) }
        if (c.responseCode != 200) { c.disconnect(); throw IOException("ACIS answered with ${c.responseCode}") }
        val all = c.inputStream.use { it.bufferedReader().readLines() }
        if (all.isEmpty() || all[0].startsWith("error")) throw IOException("ACIS has no record for this station")
        return all
    }
}
