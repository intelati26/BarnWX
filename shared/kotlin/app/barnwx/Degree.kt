package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.max

/** Heating, cooling and growing degree days: the front cards, and the page behind each. */
val degreeKinds = listOf(Value.HEAT, Value.COOL, Value.GROW)
/** "65°", or "18.3°". */
private fun base(f: Float) = "${Show.TEMP.n(f, 1).removeSuffix(".0")}\u00B0"
private val Value.key get() = "degree$ordinal"
fun degreeOf(key: String) = degreeKinds.firstOrNull { it.key == key }
val Value.about get() = when (this) {
    Value.HEAT -> "How far each day's middle temperature, halfway from low to high, was below ${base(65f)}, added up. More means more heating."
    Value.COOL -> "How far each day's middle temperature, halfway from low to high, was above ${base(65f)}, added up. More means more cooling."
    else -> "How far each day's middle temperature was above ${base(50f)}, added up. Highs and lows count as at least ${base(50f)} and at most ${base(86f)}, the usual way for corn."
}

/** One day's degree days from its high and low; NaN if either is. */
fun degrees(v: Value, hi: Float, lo: Float): Float = when (v) {
    Value.HEAT -> max(0f, 65 - (hi + lo) / 2)
    Value.COOL -> max(0f, (hi + lo) / 2 - 65)
    else -> (hi.coerceIn(50f, 86f) + lo.coerceIn(50f, 86f)) / 2 - 50
}
/** NaN for a day that is not whole or may have missed its real high or low. */
fun Day.degrees(v: Value) = if (!whole || lowOpen || highOpen) Float.NaN else degrees(v, tmax, tmin)
fun Day.degreeText(): String? = degreeKinds.map { it to degrees(it) }.filter { it.second >= 0.05f }.takeIf { it.isNotEmpty() }?.joinToString { "${it.first.label.lowercase()} ${Show.DAYS.n(it.second, 1)}" }

/** A total over some days: how many were due and how many of them counted. */
class Total(val sum: Float, val days: Int, val due: Int) { val good get() = days >= due * 0.9f && days > 0 }
fun total(p: Past, daily: FloatArray, from: LocalDate, to: LocalDate): Total {
    var s = 0.0; var n = 0
    for (i in max(0, p.index(from))..minOf(p.size - 1, p.index(to))) if (!daily[i].isNaN()) { s += daily[i]; n++ }
    return Total(s.toFloat(), n, (to.toEpochDay() - from.toEpochDay()).toInt() + 1)
}
/** What 1991-2020 had from [from] to [to] on average; NaN with fewer than 20 good years. */
fun usualTotal(p: Past, daily: FloatArray, from: LocalDate, to: LocalDate): Float {
    val sums = (1991..2020).map { to.year - it }.map { total(p, daily, from.minusYears(it.toLong()), to.minusYears(it.toLong())) }.filter { it.good }
    return if (sums.size < 20) Float.NaN else sums.map { it.sum }.average().toFloat()
}

/** The periods of the page, each ending with the last finished day, [end]. */
fun degreePeriods(v: Value, end: LocalDate): List<Pair<String, LocalDate>> = listOfNotNull("7 days" to end.minusDays(6), end.format(DateTimeFormatter.ofPattern("MMMM")) to end.withDayOfMonth(1),
    if (v == Value.HEAT) "Since July 1" to LocalDate.of(if (end.monthValue >= 7) end.year else end.year - 1, 7, 1) else null, "${end.year}" to end.withDayOfYear(1), "365 days" to end.minusDays(364))

private const val SHOWN = 30
/** The newest day, if it is still going on. */
private fun Home.today(): Day? = days.firstOrNull()?.takeIf { it.end > System.currentTimeMillis() / 1000 }
private fun Home.finished(): LocalDate = days.first().date.let { if (today() != null) it.minusDays(1) else it }
/** The last days up to [end], oldest first. */
private fun recent(h: Home, v: Value, end: LocalDate): FloatArray { val by = h.days.take(SHOWN + 5).associateBy { it.date }; return FloatArray(SHOWN) { by[end.minusDays(SHOWN - 1L - it)]?.degrees(v) ?: Float.NaN } }
private val dayMonth = DateTimeFormatter.ofPattern("d MMM")

fun degreeTiles(h: Home): List<Tile> {
    val d = h.days.firstOrNull() ?: return emptyList(); val note = if (h.today() != null) "today so far" else "on ${d.date.format(dayMonth)}"
    return degreeKinds.map { v -> Tile(v.key, v.label, Show.DAYS.n(degrees(v, d.tmax, d.tmin)), note, recent(h, v, h.finished()), 5f, "Degree days, $SHOWN d", bars = true) { Show.DAYS.n(it) } }
}

/** Bars from zero for one value a day, the highest written beside them. */
@Composable
fun DayBars(v: FloatArray, least: Float, modifier: Modifier, say: (Float) -> String) {
    val c = look(); val m = rememberTextMeasurer(); val style = TextStyle(fontSize = 9.sp, color = c.soft)
    val top = v.filter { !it.isNaN() }.maxOrNull() ?: 0f; val most = max(top, least)
    Canvas(modifier) {
        val a = m.measure(say(top), style); val z = m.measure("0", style); val gap = 4.dp.toPx(); val left = max(a.size.width, z.size.width) + gap
        val line = a.size.height.toFloat(); val y0 = line / 2; val h = size.height - line; val w = (size.width - left) / v.size
        fun y(x: Float) = y0 + h * (1 - x / most)
        (if (top >= 0.5f && y(0f) - y(top) >= line * 0.9f) listOf(top to a, 0f to z) else listOf(0f to z)).forEach { (x, t) -> drawLine(c.grid, Offset(left, y(x)), Offset(size.width, y(x)), 1.dp.toPx()); drawText(t, topLeft = Offset(left - gap - t.size.width, y(x) - line / 2)) }
        v.forEachIndexed { i, x -> if (x > 0) drawRect(c.s1, Offset(left + i * w + w * 0.12f, y(x)), Size(w * 0.76f, y(0f) - y(x))) }
    }
}

/** The page behind a card. */
fun LazyGridScope.degreePage(h: Home, v: Value) {
    if (h.days.isEmpty()) return
    item(key = "totals") { Card { Totals(h, v) } }
    item(key = "daily") { Card { Daily(h, v) } }
    item(key = "pace") { val mine = remember(h) { Past.mine(h.days) }; val near = nearRecord(h)
        Pacing(near ?: mine, mine, Ask(v, Way.TOTAL, true, 0f), near == null, near?.let { "Orange, the average and the gray: ${it.place}." }) }
}

/** The nearest long-term station whose record is stored, if any. */
@Composable
private fun nearRecord(h: Home): Past? { LaunchedEffect(h) { Nearby.load(h.db); Nearby.sites.firstOrNull { it.first in Nearby.records }?.let { Nearby.freshen(it.first) } }; return Nearby.sites.firstNotNullOfOrNull { Nearby.records[it.first] } }

private val Past.place get() = Nearby.sites.firstOrNull { it.first == id }?.second ?: name

private class Row3(val name: String, val now: Total, val before: Total, val usual: Float)

@Composable
private fun Totals(h: Home, v: Value) {
    val near = nearRecord(h); val end = h.finished(); val today = h.today()
    Head("${v.label} degree days", "base " + base(if (v == Value.GROW) 50f else 65f))
    Small(v.about)
    val rows = figured(h, v, near) {
        val p = Past.mine(h.days); val a = p.of(v); val n = near?.of(v)
        degreePeriods(v, end).map { (name, from) -> Row3(name, total(p, a, from, end), total(p, a, from.minusYears(1), end.minusYears(1)), if (n == null) Float.NaN else usualTotal(near, n, from, end)) } }
    val usual = rows?.any { !it.usual.isNaN() } == true
    fun line(vararg s: String): Array<String> = s.take(if (usual) 4 else 3).toTypedArray()
    fun one(d: LocalDate) = h.days.firstOrNull { it.date == d }?.degrees(v)?.takeIf { !it.isNaN() }?.let { Show.DAYS.n(it, 1) } ?: "-"
    Cells(*line("", "Now", "A year earlier", "1991\u20132020"), head = true)
    if (today != null) Cells(*line("Today so far", Show.DAYS.n(degrees(v, today.tmax, today.tmin), 1), one(today.date.minusYears(1)), ""))
    Cells(*line(end.format(dayMonth), one(end), one(end.minusYears(1)), ""))
    rows?.forEach { r ->
        fun t(x: Total) = if (!x.good) "-" else "%,.0f".format(java.util.Locale.US, x.sum)
        Cells(*line(r.name, t(r.now), t(r.before), if (r.usual.isNaN()) "-" else "%,.0f".format(java.util.Locale.US, r.usual))) }
    if (rows != null) {
        val gone = rows.maxOf { maxOf(if (it.now.good) it.now.due - it.now.days else 0, if (it.before.good) it.before.due - it.before.days else 0) }
        Small("Totals run through ${end.format(dayMonth)}." + (if (gone > 0) " A total can be up to $gone ${if (gone == 1) "day" else "days"} short, where too few readings are stored." else "") + if (rows.any { !it.now.good || !it.before.good }) " A dash: more than a tenth of the days are missing." else "")
        Small(if (usual) "1991\u20132020: the average for the same dates at ${near!!.place}." else "Download a nearby station under Days, Explore to see the 1991\u20132020 average here.")
    }
}

@Composable
private fun Daily(h: Home, v: Value) {
    val c = look(); val end = h.finished(); val at = remember(v) { mutableStateOf<Int?>(null) }
    val a = remember(h, v) { recent(h, v, end) }; val i = at.value ?: (SHOWN - 1); fun on(k: Int) = end.minusDays(SHOWN - 1L - k)
    Head("Each day, last $SHOWN days")
    if (a.none { it > 0 }) { Small("None on any of them."); return }
    Marks { Tag(c.s1, on(i).format(dayMonth), if (a[i].isNaN()) "too few readings" else "${Show.DAYS.n(a[i], 1)} degree days") }
    Frame(SHOWN, a.toList() + 5f, (0 until SHOWN step 7).map { it to on(it).format(dayMonth) }, at, "", true, 170, Show.DAYS) { x, y, w ->
        a.forEachIndexed { k, f -> if (f > 0) drawRect(c.s1, Offset(x(k) - w * 0.38f, y(f)), Size(w * 0.76f, y(0f) - y(f))) } }
}
