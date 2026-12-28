package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as Names3
import java.util.Locale
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What the hours of the station's own record say, after charts of IEM's Autoplot (154, 169, 79, 20 and 93). A clock hour counts once, as the mean of its readings,
 * so stations that report every 5 minutes, half hour or hour are counted alike.
 */
object Hours {
    private fun local(t: Long) = Instant.ofEpochSecond(t).atZone(zone)

    /** Mean temperature by month and hour of the day; NaN where there are fewer than 5 such hours. */
    fun daily(db: Sql): Array<FloatArray> {
        val sum = Array(12) { DoubleArray(24) }; val n = Array(12) { IntArray(24) }
        db.query("SELECT MIN(t), AVG(temp) FROM obs WHERE temp IS NOT NULL GROUP BY t / 3600") { r -> while (r.next()) { val z = local(r.getLong(0)); sum[z.monthValue - 1][z.hour] += r.getFloat(1) / Field.TEMP.scale.toDouble(); n[z.monthValue - 1][z.hour]++ } }
        return Array(12) { m -> FloatArray(24) { h -> if (n[m][h] < 5) Float.NaN else (sum[m][h] / n[m][h]).toFloat() } }
    }

    /** A rise or fall: from [from] to [to], which was read at [t]. */
    class Change(val t: Long, val from: Float, val to: Float) { val by get() = to - from }
    /** The largest rise and the largest fall ending in each day, between two readings [hours] apart (10 minutes more or less), the largest first and no two about the same event. */
    class Changes(val rises: List<Change>, val falls: List<Change>) { fun of(month: Int?) = if (month == null) this else Changes(rises.filter { local(it.t).monthValue == month }, falls.filter { local(it.t).monthValue == month }) }
    fun changes(db: Sql, hours: Int): Changes {
        val back = hours * 3600L; val up = HashMap<LocalDate, Change>(); val down = HashMap<LocalDate, Change>()
        val t = ArrayDeque<Long>(); val v = ArrayDeque<Float>(); var day = LocalDate.MIN; var until = Long.MIN_VALUE
        db.query("SELECT t, temp FROM obs WHERE temp IS NOT NULL ORDER BY t") { r -> while (r.next()) {
            val now = r.getLong(0); val x = r.getInt(1) / Field.TEMP.scale; t += now; v += x
            while (t.size > 1 && abs(t[1] - (now - back)) <= abs(t[0] - (now - back))) { t.removeFirst(); v.removeFirst() }
            if (abs(t[0] - (now - back)) > 600) continue
            if (now >= until) { day = Daily.dayOf(now, zone); until = day.plusDays(1).atStartOfDay(zone).toEpochSecond() }
            val c = Change(now, v[0], x); if (c.by > 0 && c.by > (up[day]?.by ?: 0f)) up[day] = c; if (c.by < 0 && c.by < (down[day]?.by ?: 0f)) down[day] = c } }
        fun apart(all: Collection<Change>): List<Change> { val out = ArrayList<Change>(); val taken = java.util.TreeSet<Long>()
            for (c in all.sortedByDescending { abs(it.by) }) { val a = taken.floor(c.t); val b = taken.ceiling(c.t); if ((a == null || c.t - a >= back) && (b == null || b - c.t >= back)) { out += c; taken += c.t } }; return out }
        return Changes(apart(up.values), apart(down.values))
    }

    /** The dew point by where the wind comes from, 16 directions: what a tenth, half and nine tenths of the readings stay under, and the share of readings in percent. Rarer than one in 200: NaN. */
    class Moist(val low: FloatArray, val mid: FloatArray, val high: FloatArray, val share: FloatArray, val n: Int, val calm: Float)
    fun moist(db: Sql, months: Set<Int>, hours: IntRange?): Moist {
        val c = Array(16) { IntArray(400) }; val still = ArrayList<Int>(); var quarter = Long.MIN_VALUE; var ok = false          // a bin for each half degree from -100 °F
        db.query("SELECT t, wind, dir, dew FROM obs WHERE wind IS NOT NULL AND dew IS NOT NULL") { r -> while (r.next()) {
            val t = r.getLong(0); if (t / 900 != quarter) { quarter = t / 900; val z = local(t); ok = (months.isEmpty() || z.monthValue in months) && (hours == null || z.hour in hours) }
            if (!ok) continue
            val k = ((r.getInt(3) / Field.DEW.scale + 100) * 2).roundToInt(); if (k !in 0 until 400) continue
            if (r.getInt(1) / Field.WIND.scale <= Study.CALM) still += k else if (!r.isNull(2)) c[(r.getInt(2) / Field.DIR.scale / 22.5f).roundToInt() % 16][k]++ } }
        val n = c.sumOf { it.sum() }; val sums = IntArray(16) { c[it].sum() }
        fun at(d: Int, part: Float): Float { if (sums[d] < 20 || sums[d] * 200L < n) return Float.NaN; var left = part * sums[d]; for (k in 0 until 400) { left -= c[d][k]; if (left < 0) return k / 2f - 100 }; return Float.NaN }
        return Moist(FloatArray(16) { at(it, 0.1f) }, FloatArray(16) { at(it, 0.5f) }, FloatArray(16) { at(it, 0.9f) }, FloatArray(16) { 100f * sums[it] / max(1, n) }, n, if (still.isEmpty()) Float.NaN else still.sorted()[still.size / 2] / 2f - 100)
    }

    /** Hours with rain of 0.01 inch or more: how many in a usual month of each name (NaN with under 10 days of readings), and the share of each hour of the day, in percent. */
    class Wet(val month: FloatArray, val day: FloatArray, val wet: Int, val all: Int)
    fun wet(db: Sql, off: List<ClosedRange<LocalDate>>): Wet {
        val m = IntArray(12); val mWet = IntArray(12); val d = IntArray(24); val dWet = IntArray(24)
        var hour = Long.MIN_VALUE; var rain = 0f; var prev = Float.NaN; var at = 0L; var use = true; var day: LocalDate? = null
        fun close() { if (hour == Long.MIN_VALUE || !use) return; val z = local(hour * 3600); m[z.monthValue - 1]++; d[z.hour]++; if (rain >= 0.0095f) { mWet[z.monthValue - 1]++; dWet[z.hour]++ } }
        db.query("SELECT t, rday FROM obs WHERE rday IS NOT NULL ORDER BY t") { r -> while (r.next()) {
            val t = r.getLong(0); val x = r.getInt(1) / Field.RDAY.scale
            if (t / 3600 != hour) { close(); hour = t / 3600; rain = 0f; val z = local(t).toLocalDate(); if (z != day) { day = z; use = off.none { z in it } } }
            if (!prev.isNaN()) { val by = if (x < prev || Daily.restarted(at, t, zone)) x else x - prev; if (t - at <= 7200) rain += by }          // after an outage nobody knows which hours it fell in
            prev = x; at = t } }
        close()
        return Wet(FloatArray(12) { if (m[it] < 240) Float.NaN else mWet[it] * LocalDate.of(2027, it + 1, 1).lengthOfMonth() * 24f / m[it] }, FloatArray(24) { if (d[it] < 10) Float.NaN else 100f * dWet[it] / d[it] }, mWet.sum(), m.sum())
    }

    /** Hours at [limit] or beyond, the days they fell on, and the longest run of them without a break. */
    class Past(val limit: Float, val hours: Int, val days: Int, val run: Int)
    /** How many hours felt like each step of 5 °F or 2.5 °C; [from] and [step] in the unit shown. */
    class Feel(val from: Float, val step: Float, val hours: IntArray, val hot: List<Past>, val cold: List<Past>, val n: Int)
    fun feel(db: Sql, months: Set<Int>, hours: IntRange?): Feel {
        val low = if (Units.celsius) -75f else -100f; val step = if (Units.celsius) 2.5f else 5f; val c = IntArray(60); var n = 0
        val hot = (if (Units.celsius) listOf(27, 32, 35, 38, 41, 46) else listOf(80, 90, 95, 100, 105, 115)).map { Units.ofDegree(it) }; val cold = (if (Units.celsius) listOf(0, -5, -10, -20, -30, -40) else listOf(32, 20, 10, 0, -10, -25)).map { Units.ofDegree(it) }
        class Count { var got = 0; val days = HashSet<LocalDate>(); var run = 0; var best = 0; var last = 0L; fun add(h: Long, d: LocalDate) { got++; days += d; run = if (h == last + 1) run + 1 else 1; last = h; best = max(best, run) } }
        val a = hot.map { Count() }; val b = cold.map { Count() }
        db.query("SELECT t / 3600, AVG(temp), AVG(rh), AVG(wind) FROM obs WHERE temp IS NOT NULL GROUP BY t / 3600 ORDER BY t / 3600") { r -> while (r.next()) {
            val h = r.getLong(0); val z = local(h * 3600); if (months.isNotEmpty() && z.monthValue !in months || hours != null && z.hour !in hours) continue
            val f = feelsLike(r.getFloat(1) / Field.TEMP.scale, if (r.isNull(2)) Float.NaN else r.getFloat(2) / Field.RH.scale, if (r.isNull(3)) 0f else r.getFloat(3) / Field.WIND.scale)
            n++; val k = floor((Show.TEMP.to(f) - low) / step).toInt(); if (k in 0 until 60) c[k]++
            hot.forEachIndexed { i, l -> if (f >= l) a[i].add(h, z.toLocalDate()) }; cold.forEachIndexed { i, l -> if (f <= l) b[i].add(h, z.toLocalDate()) } } }
        fun made(l: List<Float>, x: List<Count>) = l.zip(x).filter { it.second.got > 0 }.map { (q, w) -> Past(q, w.got, w.days.size, w.best) }
        val on = c.indices.filter { c[it] > 0 }; if (on.isEmpty()) return Feel(0f, step, IntArray(0), emptyList(), emptyList(), 0)
        return Feel(low + on.first() * step, step, c.copyOfRange(on.first(), on.last() + 1), made(hot, a), made(cold, b), n)
    }
}

private fun oclock(h: Int) = if (h == 0) "12 AM" else if (h < 12) "$h AM" else if (h == 12) "12 PM" else "${h - 12} PM"
private fun monthName(m: Int, how: Names3 = Names3.FULL) = java.time.Month.of(m + 1).getDisplayName(how, Locale.US)
private val twelve = (0 until 12).map { it to monthName(it, Names3.SHORT) }
private val quarters = (0 until 24 step 3).map { it to oclock(it) }
private fun count(n: Int) = "%,d".format(Locale.US, n)

/** Temperature by month across and hour down. */
@Composable
internal fun HourOfDay(h: Home) {
    val c = look(); val r = figured(h) { Hours.daily(h.db.sql) }; if (r == null) { Card { Wait() }; return }
    val all = r.flatMap { it.toList() }.filter { !it.isNaN() }; if (all.isEmpty()) return None("Not enough readings yet"); val lo = all.min(); val hi = all.max()
    var at by remember(r) { mutableStateOf<Pair<Int, Int>?>(null) }; val now = Daily.dayOf(h.last, zone).monthValue - 1
    val m = at?.first ?: now; val spot = at ?: (m to (r[m].indices.filter { !r[m][it].isNaN() }.maxByOrNull { r[m][it] } ?: 0)); val dark = isDark()
    fun shade(v: Float) = Color.hsl(225f * (1f - ((v - lo) / max(1f, hi - lo)).coerceIn(0f, 1f)), 0.7f, if (dark) 0.42f else 0.62f)
    val ms = rememberTextMeasurer()
    Card {
        Head("${monthName(spot.first)}, ${oclock(spot.second)}", if (r[spot.first][spot.second].isNaN()) "no readings yet" else "average ${Show.TEMP(r[spot.first][spot.second], 1)}")
        Canvas(Modifier.fillMaxWidth().padding(top = 8.dp).height(380.dp).pointerInput(r) { detectTapGestures { o -> val left = 40.dp.toPx(); val a = floor((o.x - left) / ((size.width - left) / 12)).toInt(); val b = floor(o.y / ((size.height - 18.dp.toPx()) / 24)).toInt(); at = if (a in 0..11 && b in 0..23) a to b else null } }) {
            val style = TextStyle(fontSize = 10.sp, color = c.soft); val left = 40.dp.toPx(); val w = (size.width - left) / 12; val hh = (size.height - 18.dp.toPx()) / 24; val gap = 1.dp.toPx()
            for (a in 0 until 12) for (b in 0 until 24) drawRect(if (r[a][b].isNaN()) c.grid.copy(alpha = 0.35f) else shade(r[a][b]), Offset(left + a * w, b * hh), Size(w - gap, hh - gap))
            quarters.forEach { (b, s) -> val t = ms.measure(s, style); drawText(t, topLeft = Offset(left - 5.dp.toPx() - t.size.width, b * hh + (hh - t.size.height) / 2)) }
            twelve.forEach { (a, s) -> val t = ms.measure(s, style); drawText(t, topLeft = Offset(left + a * w + (w - t.size.width) / 2, size.height - t.size.height)) }
            drawRect(c.ink, Offset(left + spot.first * w - gap, spot.second * hh - gap), Size(w + gap, hh + gap), style = Stroke(1.5.dp.toPx()))
        }
        Small("From blue, ${Show.TEMP(lo)}, to red, ${Show.TEMP(hi)}. Each square is the average of that hour over every such month stored. Tap one to read it.")
    }
    val v = r[m]; if (v.any { !it.isNaN() }) Card {
        val on = v.indices.filter { !v[it].isNaN() }; val top = on.maxBy { v[it] }; val low = on.minBy { v[it] }; val mark = remember(m) { mutableStateOf<Int?>(null) }
        Head("A usual day in ${monthName(m)}", mark.value?.let { "${oclock(it)}: ${if (v[it].isNaN()) "-" else Show.TEMP(v[it], 1)}" } ?: "")
        Frame(24, v.toList(), quarters, mark, "\u00B0", tall = 170, show = Show.TEMP) { x, y, _ -> curve(v, c.s1, 2f, x, y) }
        Small("Coldest around ${oclock(low)}, ${Show.TEMP(v[low], 1)}; warmest around ${oclock(top)}, ${Show.TEMP(v[top], 1)}.")
    }
}

private val gaps = listOf(1, 3, 6, 12, 24); private val date = DateTimeFormatter.ofPattern("d MMM yyyy")

/** The largest rises and falls of temperature over a number of hours. */
@Composable
internal fun RiseAndFall(h: Home, go: (LocalDate) -> Unit) {
    val c = look(); var hours by remember { mutableIntStateOf(6) }; val at = remember { mutableStateOf<Int?>(null) }
    Card { Scroller { gaps.forEach { n -> Choice(if (n == 1) "1 hour" else "$n hours", n == hours) { hours = n } } } }
    val r = figured(h, hours) { Hours.changes(h.db.sql, hours) }; if (r == null) { Card { Wait() }; return }
    if (r.rises.isEmpty() && r.falls.isEmpty()) return None("No two readings that far apart yet")
    val m = at.value; val span = if (hours == 1) "1 hour" else "$hours hours"
    val up = remember(r) { (1..12).map { r.of(it).rises.firstOrNull()?.by ?: Float.NaN } }; val down = remember(r) { (1..12).map { r.of(it).falls.firstOrNull()?.by ?: Float.NaN } }
    Card {
        Head("Largest change in $span", if (m == null) "by month" else monthName(m))
        if (m != null) Marks { Tag(c.s2, "Rise", if (up[m].isNaN()) "-" else Show.GAP.off(up[m], 1)); Tag(c.s1, "Fall", if (down[m].isNaN()) "-" else Show.GAP.off(down[m], 1)) } else Marks { Tag(c.s2, "Rise"); Tag(c.s1, "Fall") }
        Frame(12, listOf(0f) + up + down, twelve, at, "\u00B0", show = Show.GAP) { x, y, w ->
            for (k in 0 until 12) { if (!up[k].isNaN()) drawRect(c.s2, Offset(x(k) - w * 0.3f, y(up[k])), Size(w * 0.6f, y(0f) - y(up[k]))); if (!down[k].isNaN()) drawRect(c.s1, Offset(x(k) - w * 0.3f, y(0f)), Size(w * 0.6f, y(down[k]) - y(0f))) }
            drawLine(c.ink, Offset(x(0) - w / 2, y(0f)), Offset(size.width, y(0f)), 1.dp.toPx()) }
        Small("Tap a month for its own list below." + if (m != null) " The list is of ${monthName(m)} now." else "")
    }
    val some = r.of(m?.plus(1)); for ((title, list) in listOf("Rises" to some.rises, "Falls" to some.falls)) if (list.isNotEmpty()) Card {
        Head(title, "in $span" + if (m == null) "" else ", ${monthName(m)}")
        list.take(5).forEach { q -> val d = Daily.dayOf(q.t, zone); Cells(Show.GAP.off(q.by, 1), "${Show.TEMP.n(q.from)} to ${Show.TEMP(q.to)}", d.format(date)) { go(d) } }
        Small("The day is the one it ended on. Tap one to open that day.")
    }
}

/** Dew point by wind direction. */
@Composable
internal fun MoistWind(h: Home, months: Set<Int>, hours: IntRange?) {
    val c = look(); val r = figured(h, months, hours) { Hours.moist(h.db.sql, months, hours) }; if (r == null) { Wait(); return }
    val on = (0 until 16).filter { !r.mid[it].isNaN() }; if (on.isEmpty()) { Small("Not enough wind readings then"); return }
    val at = remember(r) { mutableStateOf<Int?>(null) }; val wet = on.maxBy { r.mid[it] }; val dry = on.minBy { r.mid[it] }; val i = at.value ?: wet; val names = (0 until 16).map { compass(it * 22.5f) }
    Head((if (at.value == null) "Most humid from the " else "From the ") + names[i], "${num(r.share[i], 1)}% of the wind")
    Marks { Tag(c.s3, "Dew point, middle", if (r.mid[i].isNaN()) "too rare" else Show.TEMP(r.mid[i])); if (!r.mid[i].isNaN()) Tag(c.mute, "Most of the time", "${Show.TEMP.n(r.low[i])} to ${Show.TEMP(r.high[i])}") }
    Frame(16, r.low.toList() + r.high.toList(), (0 until 16 step 2).map { it to names[it] }, at, "\u00B0", show = Show.TEMP) { x, y, w -> for (k in on) {
        drawRoundRect(c.mute, Offset(x(k) - w * 0.3f, y(r.high[k])), Size(w * 0.6f, max(1f, y(r.low[k]) - y(r.high[k]))), androidx.compose.ui.geometry.CornerRadius(3.dp.toPx())); drawRect(c.s3, Offset(x(k) - w * 0.4f, y(r.mid[k]) - 1.5.dp.toPx()), Size(w * 0.8f, 3.dp.toPx())) } }
    Small("Driest from the ${names[dry]}, ${Show.TEMP(r.mid[dry])}. The green line is the middle dew point of ${count(r.n)} readings with wind; the gray bar leaves out the driest and the most humid tenth." + if (r.calm.isNaN()) "" else " In calm air the middle is ${Show.TEMP(r.calm)}.")
}

/** Hours of rain by month and by the time of day. */
@Composable
internal fun WetHours(h: Home) {
    val c = look(); val off = Gauge.spans; val r = figured(h, off) { Hours.wet(h.db.sql, off) }; if (r == null) { Card { Wait() }; return }
    if (r.month.all { it.isNaN() }) return None("Not enough readings of the rain gauge yet"); val at = remember { mutableStateOf<Int?>(null) }; val hour = remember { mutableStateOf<Int?>(null) }
    fun bars(v: FloatArray, m: MutableState<Int?>, names: List<Pair<Int, String>>, unit: String): @Composable () -> Unit = { Frame(v.size, listOf(0f) + v.toList(), names, m, unit, true, 180) { x, y, w -> v.forEachIndexed { k, q -> if (q > 0) drawRect(c.s1, Offset(x(k) - w * 0.35f, y(q)), Size(w * 0.7f, y(0f) - y(q))) } } }
    Card {
        val m = at.value; val best = r.month.indices.filter { !r.month[it].isNaN() }.maxBy { r.month[it] }
        Head("Hours with rain in a month", if (m == null) "" else "${monthName(m)}: " + if (r.month[m].isNaN()) "too few readings" else "${num(r.month[m], 0)} hours")
        bars(r.month, at, twelve, "")()
        Small("Most in ${monthName(best)}, about ${num(r.month[best], 0)} hours. An hour counts with ${Show.RAIN(0.01f, 2)} or more. In all, ${count(r.wet)} of ${count(r.all)} hours had rain, ${num(100f * r.wet / max(1, r.all), 1)}%.")
    }
    if (r.day.any { it > 0 }) Card {
        val k = hour.value; val best = r.day.indices.filter { !r.day[it].isNaN() }.maxBy { r.day[it] }
        Head("By the time of day", if (k == null) "" else "${oclock(k)}: ${if (r.day[k].isNaN()) "-" else num(r.day[k], 1) + "%"}")
        bars(r.day, hour, quarters, "%")(); Small("How often it rains in each hour of the day, all months together. Most often in the hour from ${oclock(best)}.")
    }
}

/** Hours by what they felt like, and how many passed each step of heat and cold. */
@Composable
internal fun FeltHours(h: Home, months: Set<Int>, hours: IntRange?) {
    val c = look(); val r = figured(h, months, hours, Units.celsius) { Hours.feel(h.db.sql, months, hours) }; if (r == null) { Card { Wait() }; return }
    if (r.n == 0) return None("No readings then"); val at = remember(r) { mutableStateOf<Int?>(null) }; val best = r.hours.indices.maxBy { r.hours[it] }; val i = at.value ?: best
    fun edge(k: Int) = num(r.from + k * r.step, 1).removeSuffix(".0")
    Card {
        Head((if (at.value == null) "Most often " else "Felt like ") + "${edge(i)} to ${edge(i + 1)}\u00B0", "${count(r.hours[i])} hours, ${num(100f * r.hours[i] / r.n, 1)}%")
        val every = r.step * if (r.hours.size > 16) 4 else 2
        Frame(r.hours.size, listOf(0f) + r.hours.map { it.toFloat() }, r.hours.indices.filter { (r.from + it * r.step).mod(every) == 0f }.map { it to edge(it) + "\u00B0" }, at, "", true) { x, y, w -> r.hours.forEachIndexed { k, q -> if (q > 0) drawRect(c.s1, Offset(x(k) - w * 0.45f, y(q.toFloat())), Size(max(1f, w * 0.9f), y(0f) - y(q.toFloat()))) } }
        Small("${count(r.n)} hours. Each is judged by its average temperature, humidity and wind: the heat index from ${Show.TEMP(80f)} up, wind chill from ${Show.TEMP(50f)} down, else the temperature.")
    }
    for ((title, list, word) in listOf(Triple("Heat index", r.hot, "or more"), Triple("Wind chill", r.cold, "or less"))) if (list.isNotEmpty()) Card {
        Head(title); Cells("", "Hours", "Days", "Longest", head = true)
        list.forEach { Cells("${Show.TEMP(it.limit)} $word", count(it.hours), count(it.days), "${it.run} h") }
        Small("Longest: the most such hours in a row, without a gap in the readings.")
    }
}
