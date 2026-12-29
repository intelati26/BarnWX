package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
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
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.*

/** What the charts of hours can be about. [step] and [start] are for a limit: the step as shown, the start as stored. */
enum class Air(val label: String, val show: Show, private val unit: String, val dec: Int, val start: Float, val need: Field, vararg val more: Field) {
    TEMP("Temperature", Show.TEMP, "", 1, 90f, Field.TEMP), DEW("Dew point", Show.TEMP, "", 1, 65f, Field.DEW), RH("Humidity", Show.PLAIN, "%", 0, 80f, Field.RH),
    FEELS("Feels like", Show.TEMP, "", 1, 95f, Field.TEMP, Field.RH, Field.WIND), /** Vapor pressure. */ MOIST("Moisture", Show.PLAIN, " hPa", 1, 20f, Field.DEW), /** Vapor pressure deficit. */ DRY("Dryness", Show.PLAIN, " hPa", 1, 20f, Field.TEMP, Field.RH),
    WIND("Wind", Show.WIND, "", 1, 10f, Field.WIND), PRES("Pressure", Show.PRESS, "", 0, 1020f, Field.PRES), SUN("Sun", Show.PLAIN, " W/m\u00B2", 0, 500f, Field.SOLAR);
    fun say(v: Float, d: Int = dec) = if (v.isNaN()) "-" else show(v, d) + unit
    /** A difference between two of it. */
    val gap get() = if (show == Show.TEMP) Show.GAP else show
    fun off(v: Float) = if (v.isNaN()) "-" else gap.off(v, dec) + unit
    val step get() = when (this) { TEMP, DEW, FEELS, MOIST, DRY, WIND -> 1f; RH -> 5f; PRES -> if (Units.mercury) 0.05f else 1f; SUN -> 50f }
    /** The round number of the unit shown that is nearest to [v], moved by [by] steps. */
    fun round(v: Float, by: Int = 0): Float = show.back(((show.to(v) / step).roundToInt() + by) * step)
    /** Behind the numbers of an axis, where there is little room. */
    val mark get() = if (show == Show.TEMP) "\u00B0" else if (this == RH) "%" else ""
    val about get() = when (this) { MOIST -> " Moisture is the vapor pressure: how much water the air holds, whatever its temperature."; DRY -> " Dryness is the vapor pressure deficit: how much more water the air could take up. It is what dries leaves and laundry."; else -> "" }
    fun from(a: Float, b: Float, c: Float): Float = when (this) {
        FEELS -> feelsLike(a, b, if (c.isNaN()) 0f else c); MOIST -> steam(a); DRY -> if (b.isNaN()) Float.NaN else steam(a) * (1 - min(100f, b) / 100); else -> a }
    companion object { /** The pressure of water vapor at a dew point, or of saturated air at a temperature; °F to hPa. */ fun steam(f: Float): Float { val c = (f - 32) / 1.8f; return 6.112f * exp(17.67f * c / (c + 243.5f)) } }
}

/** One value for each clock hour that has any: the mean of its readings, so stations that report every 5 minutes or every hour count alike. */
class Hourly(val hour: LongArray, val v: FloatArray) {
    private val when_ = Array(hour.size) { Instant.ofEpochSecond(hourStart(hour[it])).atZone(zone) }
    val month = IntArray(hour.size) { when_[it].monthValue - 1 }; val clock = IntArray(hour.size) { when_[it].hour }
    fun date(i: Int): LocalDate = when_[i].toLocalDate()

    enum class How(val label: String) { AVG("Average"), TOP("Highest"), BOTTOM("Lowest"), PAST("Past a limit") }
    private fun meets(x: Float, above: Boolean, limit: Float) = if (above) x >= limit - 1e-3f else x <= limit + 1e-3f
    /** By month and hour of the day; for [How.PAST] the share of hours at [limit] or beyond, in percent. NaN where there are fewer than 5 such hours. */
    fun grid(how: How, above: Boolean = true, limit: Float = 0f): Array<FloatArray> {
        val s = Array(12) { DoubleArray(24) }; val n = Array(12) { IntArray(24) }; val top = Array(12) { FloatArray(24) { Float.NaN } }
        for (i in v.indices) { val m = month[i]; val h = clock[i]; val x = v[i]; n[m][h]++; if (how == How.PAST) { if (meets(x, above, limit)) s[m][h] += 100.0 } else s[m][h] += x.toDouble()
            if (top[m][h].isNaN() || (if (how == How.BOTTOM) x < top[m][h] else x > top[m][h])) top[m][h] = x }
        return Array(12) { m -> FloatArray(24) { h -> if (n[m][h] < 5) Float.NaN else if (how == How.TOP || how == How.BOTTOM) top[m][h] else (s[m][h] / n[m][h]).toFloat() } }
    }

    /** Each week of the year, 52 of them: the lowest hour, what a tenth, half and nine tenths stay under, the highest; and the mean of the newest year's weeks. */
    class Weeks(val low: FloatArray, val p10: FloatArray, val mid: FloatArray, val p90: FloatArray, val high: FloatArray, val now: FloatArray, val year: Int)
    fun weeks(): Weeks {
        val all = Array(52) { ArrayList<Float>() }; val year = if (v.isEmpty()) 0 else when_.last().year; val s = DoubleArray(52); val n = IntArray(52)
        for (i in v.indices) { val z = when_[i]; val k = min(51, slot(z.monthValue * 100 + z.dayOfMonth, false) / 7); all[k] += v[i]; if (z.year == year) { s[k] += v[i].toDouble(); n[k]++ } }
        val a = all.map { it.toFloatArray().also { q -> q.sort() } }; fun q(x: Float) = FloatArray(52) { if (a[it].size < 48) Float.NaN else quantile(a[it], x) }
        return Weeks(q(0f), q(0.1f), q(0.5f), q(0.9f), q(1f), FloatArray(52) { if (n[it] < 24) Float.NaN else (s[it] / n[it]).toFloat() }, year)
    }

    /** A run of hours past a limit; an hour without readings ends it. */
    class Run(val from: LocalDate, val month: Int, val clock: Int, val hours: Int)
    fun runs(above: Boolean, limit: Float): List<Run> {
        val out = ArrayList<Run>(); var from = -1
        for (i in 0..v.size) { val ok = i < v.size && meets(v[i], above, limit); val on = from >= 0 && ok && hour[i] == hour[i - 1] + 1
            if (!on) { if (from >= 0) out += Run(date(from), month[from], clock[from], i - from); from = if (ok) i else -1 } }
        return out.sortedByDescending { it.hours }
    }

    companion object {
        fun of(db: Sql, what: Air): Hourly {
            val f = listOf(what.need) + what.more; val h = ArrayList<Long>(); val v = ArrayList<Float>()
            db.query("SELECT $HOURS, ${f.joinToString { "AVG(${it.col})" }} FROM obs WHERE ${what.need.col} IS NOT NULL GROUP BY $HOURS ORDER BY $HOURS") { r -> while (r.next()) {
                fun g(i: Int) = if (i >= f.size || r.isNull(i + 1)) Float.NaN else r.getFloat(i + 1) / f[i].scale
                val x = what.from(g(0), g(1), g(2)); if (!x.isNaN()) { h += r.getLong(0); v += x } } }
            return Hourly(h.toLongArray(), v.toFloatArray())
        }
    }
}

/** The wind by month, by hour of the day (row 12 is the whole year) and by temperature. */
class Windy(val month: FloatArray, /** The commonest of 8 directions, -1 without one. */ val dir: IntArray, val gust: FloatArray, val day: Array<FloatArray>, val from: Float, val step: Float, val some: FloatArray, val much: FloatArray, val hours: IntArray) {
    companion object {
        /** Two speeds worth asking about, mph: round ones in the unit shown. */
        val speeds get() = Units.speeds.let { listOf(it[1], it[2]) }.map { Show.WIND.back(it.toFloat()) }
        fun of(db: Sql): Windy {
            val s = Array(13) { DoubleArray(24) }; val n = Array(13) { IntArray(24) }; val gust = FloatArray(12) { Float.NaN }; val d = Array(12) { IntArray(8) }
            val low = if (Units.celsius) -75f else -100f; val step = if (Units.celsius) 2.5f else 5f; val all = IntArray(60); val a = IntArray(60); val b = IntArray(60); val (one, two) = speeds
            db.query("SELECT $HOURS, AVG(wind), MAX(gust), AVG(temp) FROM obs WHERE wind IS NOT NULL GROUP BY $HOURS") { r -> while (r.next()) {
                val z = Instant.ofEpochSecond(hourStart(r.getLong(0))).atZone(zone); val w = r.getFloat(1) / Field.WIND.scale; val m = z.monthValue - 1
                for (k in intArrayOf(m, 12)) { s[k][z.hour] += w.toDouble(); n[k][z.hour]++ }
                if (!r.isNull(2)) { val g = r.getFloat(2) / Field.GUST.scale; if (gust[m].isNaN() || g > gust[m]) gust[m] = g }
                if (!r.isNull(3)) { val k = floor((Show.TEMP.to(r.getFloat(3) / Field.TEMP.scale) - low) / step).toInt(); if (k in 0 until 60) { all[k]++; if (w >= one) a[k]++; if (w >= two) b[k]++ } } } }
            var quarter = Long.MIN_VALUE; var m = 0
            db.query("SELECT t, dir FROM obs WHERE dir IS NOT NULL AND wind > ${Study.CALM * Field.WIND.scale}") { r -> while (r.next()) { val t = r.getLong(0); if (t / 900 != quarter) { quarter = t / 900; m = Instant.ofEpochSecond(t).atZone(zone).monthValue - 1 }; d[m][(r.getInt(1) / Field.DIR.scale / 45).roundToInt() % 8]++ } }
            // a temperature with under 20 hours says nothing; the stretch between the first and the last that has them
            val on = all.indices.filter { all[it] >= 20 }; val i0 = on.firstOrNull() ?: 0; val size = if (on.isEmpty()) 0 else on.last() - i0 + 1
            fun share(c: IntArray) = FloatArray(size) { if (all[i0 + it] < 20) Float.NaN else 100f * c[i0 + it] / all[i0 + it] }
            return Windy(FloatArray(12) { if (n[it].sum() < 240) Float.NaN else (s[it].sum() / n[it].sum()).toFloat() }, IntArray(12) { k -> if (d[k].sum() == 0) -1 else d[k].indices.maxBy { d[k][it] } }, gust,
                Array(13) { k -> FloatArray(24) { if (n[k][it] < 5) Float.NaN else (s[k][it] / n[k][it]).toFloat() } }, low + i0 * step, step, share(a), share(b), IntArray(size) { all[i0 + it] })
        }
    }
}

/** A field of colored squares, [cols] across and [rows] down; a tap picks one, [spot] is outlined. */
@Composable
internal fun Heat(cols: Int, rows: Int, across: List<Pair<Int, String>>, down: List<Pair<Int, String>>, at: MutableState<Pair<Int, Int>?>, spot: Pair<Int, Int>?, tall: Int, color: (Int, Int) -> Color?) {
    val c = look(); val ms = rememberTextMeasurer()
    Canvas(Modifier.fillMaxWidth().padding(top = 8.dp).height(tall.dp).pointerInput(cols, rows) { detectTapGestures { o -> val left = 40.dp.toPx(); val a = floor((o.x - left) / ((size.width - left) / cols)).toInt(); val b = floor(o.y / ((size.height - 18.dp.toPx()) / rows)).toInt(); at.value = if (a in 0 until cols && b in 0 until rows) a to b else null } }) {
        val style = TextStyle(fontSize = 10.sp, color = c.soft); val left = 40.dp.toPx(); val w = (size.width - left) / cols; val h = (size.height - 18.dp.toPx()) / rows; val gap = if (min(w, h) > 5.dp.toPx()) 1.dp.toPx() else 0f; val none = c.grid.copy(alpha = 0.35f)
        for (a in 0 until cols) for (b in 0 until rows) drawRect(color(a, b) ?: none, Offset(left + a * w, b * h), Size(w - 1.dp.toPx(), h - gap))
        down.forEach { (b, s) -> val t = ms.measure(s, style); drawText(t, topLeft = Offset(left - 5.dp.toPx() - t.size.width, (b * h + (h - t.size.height) / 2).coerceIn(0f, size.height - t.size.height))) }
        var free = left - 20.dp.toPx(); across.forEach { (a, s) -> val t = ms.measure(s, style); val p = (left + a * w + (w - t.size.width) / 2).coerceAtMost(size.width - t.size.width); if (p >= free) { drawText(t, topLeft = Offset(p, size.height - t.size.height)); free = p + t.size.width + 4.dp.toPx() } }
        spot?.let { (a, b) -> drawRect(c.ink, Offset(left + a * w - 1.dp.toPx(), b * h - 1.dp.toPx()), Size(w + 1.dp.toPx(), h + 1.dp.toPx()), style = Stroke(1.5.dp.toPx())) }
    }
    PictureLine()
}
/** From blue, the least, to red, the most. */
@Composable internal fun warmth(lo: Float, hi: Float): (Float) -> Color { val dark = isDark(); return { v -> Color.hsl(225f * (1f - ((v - lo) / max(1e-3f, hi - lo)).coerceIn(0f, 1f)), 0.7f, if (dark) 0.42f else 0.62f) } }

/** The readings this station has that a chart can be about. */
private fun Home.airs() = Air.entries.filter { a -> (listOf(a.need) + if (a == Air.FEELS || a == Air.DRY) listOf(Field.RH) else emptyList()).all { it in seen } }
@Composable private fun AirChoice(h: Home, on: Air, among: (Air) -> Boolean = { true }, pick: (Air) -> Unit) = Scroller { h.airs().filter(among).forEach { a -> Choice(a.label, a == on) { pick(a) } } }
@Composable private fun Edge(a: Air, above: Boolean, limit: Float, set: (Boolean, Float) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Choice(if (above) "at least" else "at most", true) { set(!above, limit) }
    Hold("\u2212", "A step lower") { set(above, a.round(limit, -1)) }; Text(a.say(limit, 0), color = look().ink, fontSize = 17.sp, fontWeight = FontWeight.Medium); Hold("+", "A step higher") { set(above, a.round(limit, 1)) }
}
private fun edgeText(a: Air, above: Boolean, limit: Float) = "${a.say(limit, 0)} or ${if (above) "more" else "less"}"

/** Any reading by month across and hour down. */
@Composable
internal fun HourOfDay(h: Home) {
    val c = look(); var a by remember { mutableStateOf(Air.TEMP) }; var how by remember { mutableStateOf(Hourly.How.AVG) }; var above by remember { mutableStateOf(true) }; var limit by remember(a, Units.celsius) { mutableFloatStateOf(a.round(a.start)) }
    Card { AirChoice(h, a) { a = it }; Scroller { Hourly.How.entries.forEach { Choice(it.label, it == how) { how = it } } }; if (how == Hourly.How.PAST) Edge(a, above, limit) { u, l -> above = u; limit = l } }
    val s = figured(h, a) { Hourly.of(h.db.sql, a) }; if (s == null) { Card { Wait() }; return }
    val past = how == Hourly.How.PAST; val r = remember(s, how, above, limit) { s.grid(how, above, limit) }
    val all = r.flatMap { it.toList() }.filter { !it.isNaN() }; if (all.isEmpty()) return None("Not enough readings yet"); val lo = if (past) 0f else all.min(); val hi = if (past) max(1f, all.max()) else all.max()
    fun say(v: Float) = if (v.isNaN()) "no readings yet" else if (past) num(v, 0) + "%" else a.say(v)
    val at = remember(s) { mutableStateOf<Pair<Int, Int>?>(null) }; val now = Daily.dayOf(h.last, zone).monthValue - 1; val m = at.value?.first ?: now
    val spot = at.value ?: (m to (r[m].indices.filter { !r[m][it].isNaN() }.maxByOrNull { r[m][it] } ?: 0)); val shade = warmth(lo, hi)
    Card {
        Head("${monthName(spot.first)}, ${hourOf(spot.second)}", (if (past || r[spot.first][spot.second].isNaN()) "" else how.label.lowercase() + " ") + say(r[spot.first][spot.second]))
        Heat(12, 24, twelve, quarters, at, spot, 380) { x, y -> r[x][y].let { if (it.isNaN()) null else if (past) c.s1.copy(alpha = 0.06f + 0.94f * it / hi) else shade(it) } }
        Small(if (past) "How many hours in a hundred had ${edgeText(a, above, limit)}: the stronger the blue, the more, up to ${num(hi, 0)}%." + a.about
            else "From blue, ${a.say(lo)}, to red, ${a.say(hi)}. Each square is the ${when (how) { Hourly.How.AVG -> "average"; Hourly.How.TOP -> "highest"; else -> "lowest" }} of that hour over every such month stored${if (how == Hourly.How.AVG) "" else ", each hour taken as its average"}. Tap one to read it." + a.about)
    }
    val v = r[m]; if (v.any { !it.isNaN() }) Card {
        val on = v.indices.filter { !v[it].isNaN() }; val top = on.maxBy { v[it] }; val low = on.minBy { v[it] }; val mark = remember(m, a) { mutableStateOf<Int?>(null) }
        Head(if (how == Hourly.How.AVG) "A usual day in ${monthName(m)}" else "${how.label} in ${monthName(m)}", mark.value?.let { "${hourOf(it)}: ${say(v[it])}" } ?: "")
        Frame(24, v.toList(), quarters, mark, if (past) "%" else a.mark, past, tall = 170, show = if (past) Show.PLAIN else a.show) { x, y, _ -> curve(v, c.s1, 2f, x, y) }
        if (v[top] > v[low]) Small("Least around ${hourOf(low)}, ${say(v[low])}; most around ${hourOf(top)}, ${say(v[top])}.")
    }
}

/** What is usual for a reading in each week of the year. */
@Composable
internal fun Seasons(h: Home) {
    val c = look(); var a by remember { mutableStateOf(if (Field.RH in h.seen) Air.RH else Air.TEMP) }
    Card { AirChoice(h, a) { a = it } }
    val r = figured(h, a) { Hourly.of(h.db.sql, a).weeks() }; if (r == null) { Card { Wait() }; return }
    val on = r.mid.indices.filter { !r.mid[it].isNaN() }; if (on.size < 4) return None("Not enough weeks of this yet")
    val at = remember(a) { mutableStateOf<Int?>(null) }; val i = at.value ?: r.now.indexOfLast { !it.isNaN() }.coerceAtLeast(on.first()); val day = slotDate(i * 7, false)
    Card {
        Head("${a.label} through the year", "week of ${day.format(DateTimeFormatter.ofPattern("d MMM"))}")
        Marks { Tag(c.s2, "${r.year}", a.say(r.now[i])); Tag(c.ink, "Middle", a.say(r.mid[i])); if (!r.mid[i].isNaN()) { Tag(c.usualKey, "8 of 10 hours", "${a.say(r.p10[i], 0)} to ${a.say(r.p90[i], 0)}"); Tag(c.farKey, "All", "${a.say(r.low[i], 0)} to ${a.say(r.high[i], 0)}") } }
        Frame(52, r.low.toList() + r.high.toList() + r.now.toList(), twelve.map { (m, s) -> min(51, slot((m + 1) * 100 + 15, false) / 7) to s }, at, a.mark, a.show == Show.PLAIN || a == Air.WIND, 260, a.show) { x, y, _ ->
            band(r.low, r.high, c.far, x, y); band(r.p10, r.p90, c.usual, x, y); curve(r.mid, c.ink, 1.5f, x, y); curve(r.now, c.s2, 2.5f, x, y) }
        val best = on.maxBy { r.mid[it] }; val least = on.minBy { r.mid[it] }; fun w(k: Int) = slotDate(k * 7, false).format(DateTimeFormatter.ofPattern("d MMM"))
        Small("The middle is highest in the week of ${w(best)}, ${a.say(r.mid[best])}, and lowest in the week of ${w(least)}, ${a.say(r.mid[least])}. ${r.year} is each week's average." + a.about)
    }
}

/** The longest runs of hours past a limit. */
@Composable
internal fun LongRuns(h: Home, go: (LocalDate) -> Unit) {
    val c = look(); var a by remember { mutableStateOf(Air.TEMP) }; var above by remember { mutableStateOf(true) }; var limit by remember(a, Units.celsius) { mutableFloatStateOf(a.round(a.start)) }
    Card { AirChoice(h, a, { it != Air.SUN }) { a = it }; Edge(a, above, limit) { u, l -> above = u; limit = l } }
    val s = figured(h, a) { Hourly.of(h.db.sql, a) }; if (s == null) { Card { Wait() }; return }
    val all = remember(s, above, limit) { s.runs(above, limit) }; if (all.isEmpty()) return None("It has never been ${edgeText(a, above, limit)} for an hour")
    val at = remember(s, above, limit) { mutableStateOf<Int?>(null) }; val m = at.value; val best = remember(all) { FloatArray(12) { k -> all.firstOrNull { it.month == k }?.hours?.toFloat() ?: 0f } }
    fun len(n: Int) = if (n == 1) "1 hour" else if (n < 48) "$n hours" else "${count(n)} hours, ${num(n / 24f, 1)} days"
    Card {
        Head("Longest run by month", if (m == null) edgeText(a, above, limit) else "${monthName(m)}: ${if (best[m] == 0f) "none" else len(best[m].toInt())}")
        Frame(12, listOf(0f) + best.toList(), twelve, at, "", true, 180) { x, y, w -> best.forEachIndexed { k, q -> if (q > 0) drawRect(c.s1, Offset(x(k) - w * 0.35f, y(q)), Size(w * 0.7f, y(0f) - y(q))) } }
        Small("In hours, by the month they began in. ${count(all.sumOf { it.hours })} hours in all, in ${count(all.size)} ${if (all.size == 1) "run" else "runs"}.")
    }
    Card {
        Head("Longest of all", if (m == null) "" else "begun in ${monthName(m)}")
        all.filter { m == null || it.month == m }.take(8).let { l -> if (l.isEmpty()) Small("None."); l.forEach { Line("From ${hourOf(it.clock)}", len(it.hours), it.from, go) } }
        Small("Each hour is judged by its average. An hour without readings ends a run." + a.about)
    }
}

/** Wind by month, by the time of day and by temperature. */
@Composable
internal fun WindTimes(h: Home) {
    val c = look(); val r = figured(h, Units.celsius, Units.wind.now) { Windy.of(h.db.sql) }; if (r == null) { Card { Wait() }; return }
    if (r.month.all { it.isNaN() }) return None("Not enough wind readings yet")
    val at = remember { mutableStateOf<Int?>(null) }; val m = at.value; val on = r.month.indices.filter { !r.month[it].isNaN() }; val best = on.maxBy { r.month[it] }; val least = on.minBy { r.month[it] }; val i = m ?: best
    fun from(k: Int) = if (r.dir[k] < 0) "-" else compass(r.dir[k] * 45f)
    fun w(v: Float) = if (v.isNaN()) "-" else Show.WIND(v, 1)
    Card {
        Head((if (m == null) "Windiest in " else "") + monthName(i), if (r.dir[i] < 0) "" else "mostly from the ${from(i)}")
        Marks { Tag(c.s1, "Average", w(r.month[i])); Tag(c.mute, "Strongest gust", w(r.gust[i])) }
        Frame(12, listOf(0f) + r.month.toList(), twelve.map { (k, s) -> k to s }, at, "", true, 190, Show.WIND) { x, y, q -> for (k in on) drawRect(c.s1.copy(alpha = if (k == i) 1f else 0.6f), Offset(x(k) - q * 0.35f, y(r.month[k])), Size(q * 0.7f, y(0f) - y(r.month[k]))) }
        Row(Modifier.fillMaxWidth().padding(start = 40.dp)) { for (k in 0 until 12) Text(from(k), color = c.ink, fontSize = 10.sp, maxLines = 1, softWrap = false, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f)) }
        Small("Under each month: where its wind most often comes from. Calmest in ${monthName(least)}, ${w(r.month[least])}. Tap a month for its own day below.")
    }
    val d = r.day[m ?: 12]; if (d.any { !it.isNaN() }) Card {
        val ok = d.indices.filter { !d[it].isNaN() }; val top = ok.maxBy { d[it] }; val low = ok.minBy { d[it] }; val mark = remember { mutableStateOf<Int?>(null) }
        Head("By the time of day, ${if (m == null) "all year" else monthName(m)}", mark.value?.let { "${hourOf(it)}: ${w(d[it])}" } ?: "")
        Frame(24, listOf(0f) + d.toList(), quarters, mark, "", true, 170, Show.WIND) { x, y, _ -> curve(d, c.s1, 2f, x, y) }
        Small("Windiest in the hour from ${hourOf(top)}, ${w(d[top])}; calmest in the hour from ${hourOf(low)}, ${w(d[low])}.")
    }
    if (r.some.size > 2) Card {
        val mark = remember(r) { mutableStateOf<Int?>(null) }; val k = mark.value ?: r.some.indices.filter { !r.some[it].isNaN() }.maxBy { r.some[it] }; val (one, two) = Windy.speeds; fun p(v: Float) = if (v.isNaN()) "-" else num(v, 0) + "%"
        fun e(q: Int) = num(r.from + q * r.step, 1).removeSuffix(".0")
        Head("By temperature", "${e(k)} to ${e(k + 1)}\u00B0, ${count(r.hours[k])} hours"); Marks { Tag(c.s1, "${Show.WIND(one)} or more", p(r.some[k])); Tag(c.s2, "${Show.WIND(two)} or more", p(r.much[k])) }
        val every = r.step * if (r.some.size > 14) 4 else 2
        Frame(r.some.size, listOf(0f) + r.some.toList(), r.some.indices.filter { (r.from + it * r.step).mod(every) == 0f }.map { it to e(it) + "\u00B0" }, mark, "%", true, 190) { x, y, _ -> curve(r.some, c.s1, 2f, x, y); curve(r.much, c.s2, 2f, x, y) }
        Small("How many of the hours at each temperature were that windy on average. Temperatures with under 20 hours are left out.")
    }
}
