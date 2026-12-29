package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

private const val SLOTS = 366
/** Where a date falls in the year, 0 to 365; the same date has the same place every year. */
internal fun slot(d: LocalDate) = LocalDate.of(2020, d.monthValue, d.dayOfMonth).dayOfYear - 1
private val short = DateTimeFormatter.ofPattern("d MMM")
private val Left = 30.dp

/** The scale of the year graphs: tens around the station's own days and the [normal] range behind them, which a new station's days do not fill. */
internal fun yearRange(days: List<Day>, normal: List<Float>): Pair<Float, Float> { val lo = floor(minOf(days.minOf { it.tmin }, normal.minOrNull() ?: 200f) / 10) * 10; return lo to maxOf(ceil(maxOf(days.maxOf { it.tmax }, normal.maxOrNull() ?: -200f) / 10) * 10, lo + 10) }
/** Every stored year on one page: a line per day, rain added up, then years and seasons in numbers. */
@Composable
fun Years(h: Home, open: (Int) -> Unit) {
    val c = look(); val n = Climate.normals
    val years = remember(h) { h.days.groupBy { it.date.year }.toSortedMap(reverseOrder()).toList() }
    val index = remember(h) { h.days.withIndex().associate { it.value.date to it.index } }
    // one scale for all, so that years can be compared by eye
    val range = remember(h, n) { yearRange(h.days, if (n == null) emptyList() else (0 until SLOTS).map { LocalDate.of(2020, 1, 1).plusDays(it.toLong()) }.flatMap { listOf(n.low(it), n.high(it)) }) }
    val seasons = remember(h) { h.days.groupBy { season(it.date) }.toList().sortedByDescending { it.first } }
    PageList {
        if (n != null) item { CloseChoice(h.db) }
        items(years, key = { it.first }) { (year, days) ->
            Card {
                Totals("$year", days, if (LocalDate.of(year, 1, 1).isLeapYear) 366 else 365, h.days[0].date)
                var at by remember { mutableStateOf<Day?>(null) }          // the day a mouse points at
                Text(at?.let { d -> "${d.date.format(short)}: ${d.low()} to ${d.high()}" + (n?.off(d)?.let { ", ${Show.GAP.off(it)} against the average" } ?: "") } ?: "Each day's low to high, ${Show.TEMP.short}", color = if (at == null) c.soft else c.ink, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                YearGraph(days, n, range, { at = it }) { d -> index[d]?.let(open) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (n != null) { Key(c.s2, "above average"); Key(c.s1, "below"); Key(c.soft, "within ${closeText(Climate.close)}"); Key(c.usualKey, "average range") } else Key(c.s1, "one day")
                }
            }
        }
        if (h.days.any { !it.rain.isNaN() }) item(key = "rain") { Card { RainGraph(years) } }
        item(key = "seasons") { Text("Seasons", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 10.dp, top = 10.dp)) }
        items(seasons, key = { "s${it.first}" }) { (s, days) ->
            val from = YearMonth.of(s / 4, 1).plusMonths(s % 4 * 3L - 1)          // the first of its three months
            Card { Totals(seasonName(s), days, ChronoUnit.DAYS.between(from.atDay(1), from.plusMonths(3).atDay(1)).toInt(), h.days[0].date) }
        }
    }
}

/** Seasons are whole months, December to February and so on. December belongs to the winter of the next year. */
fun season(d: LocalDate): Int = d.plusMonths(1).let { it.year * 4 + (it.monthValue - 1) / 3 }
private fun seasonName(s: Int): String = (s / 4).let { y -> when (s % 4) { 0 -> "Winter ${y - 1}\u2013${"%02d".format(java.util.Locale.US, y % 100)}, Dec to Feb"; 1 -> "Spring $y, Mar to May"; 2 -> "Summer $y, Jun to Aug"; else -> "Fall $y, Sep to Nov" } }

@Composable
private fun Key(color: Color, text: String) = Sifting(color) { Row(verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(8.dp)) { drawRect(color) }
    Text(" $text   ", color = look().soft, fontSize = 11.sp)
} }

/** A stretch of days in numbers. A stretch that is not complete says how many of its days there are. */
@Composable
private fun Totals(name: String, days: List<Day>, of: Int, last: LocalDate) {
    val c = look(); val n = Climate.normals
    val lines = remember(days, n, Climate.close) { buildList {
        val mean = (days.sumOf { it.tmean.toDouble() * it.n } / days.sumOf { it.n }).toFloat()
        val b = n?.balance(days)?.takeIf { !it.mean.isNaN() }
        add("Average ${Show.TEMP(mean, 1)}" + (b?.let { ", ${Show.GAP.off(it.mean, 1)} against the 1991\u20132020 average" } ?: ""))
        if (b != null) add("Days: ${b.text}")
        val rain = if (days.any { !it.rain.isNaN() }) "Rain ${rainSum(days)}${Show.RAIN.unit} on ${rainDays(days)}" else null
        val strikes = days.sumOf { if (it.strikes.isNaN()) 0 else it.strikes.toInt() }.takeIf { it > 0 }?.let { "\u26A1${"%,d".format(Locale.US, it)}" }
        listOfNotNull(rain, strikes).takeIf { it.isNotEmpty() }?.let { add(it.joinToString(" \u00B7 ")) }
        add("Hottest ${days.maxBy { it.tmax }.date.format(short)} \u00B7 coldest ${days.minBy { it.tmin }.date.format(short)}")
        if (days.size < of) add("${days.size} of $of days" + if (days.any { it.date == last }) " so far" else " recorded")
    } }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        Text(days.maxBy { it.tmax }.high(), color = c.s2, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text("  ${days.minBy { it.tmin }.low()}", color = c.s1, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
    lines.forEachIndexed { i, t -> Text(t, color = if (i == 0) c.ink else c.soft, fontSize = 12.sp) }
}

/** Month lines and letters, value lines and their labels; returns the height left for the graph. */
private fun DrawScope.frame(m: TextMeasurer, style: TextStyle, grid: Color, marks: List<Float>, y: (Float, Float) -> Float, say: (Float) -> String): Float {
    val left = Left.toPx(); val step = (size.width - left) / SLOTS; val thin = 1.dp.toPx(); val line = m.measure("0", style).size.height
    val h = size.height - line * 1.2f
    marks.forEach { v -> val t = m.measure(say(v), style); val at = y(v, h)
        drawLine(grid, Offset(left, at), Offset(size.width, at), thin); drawText(t, topLeft = Offset(left - t.size.width - 4.dp.toPx(), (at - line / 2f).coerceAtLeast(0f))) }
    for (month in 1..12) {
        val a = left + slot(LocalDate.of(2020, month, 1)) * step; val b = if (month == 12) size.width else left + slot(LocalDate.of(2020, month + 1, 1)) * step
        drawLine(grid, Offset(a, 0f), Offset(a, h), thin)
        val t = m.measure(java.time.Month.of(month).getDisplayName(java.time.format.TextStyle.NARROW, Locale.getDefault()), style)
        drawText(t, topLeft = Offset((a + b - t.size.width) / 2, size.height - line))
    }
    return h
}

@Composable
private fun ColumnScope.YearGraph(days: List<Day>, n: Normals?, range: Pair<Float, Float>, point: (Day?) -> Unit, open: (LocalDate) -> Unit) {
    val c = look(); val m = rememberTextMeasurer(); val style = TextStyle(fontSize = 10.sp, color = c.soft)
    var width by remember { mutableIntStateOf(1) }; val left0 = with(LocalDensity.current) { Left.toPx() }
    fun near(x: Float, within: Int): Day? { val s = ((x - left0) / (width - left0) * SLOTS).toInt(); return days.minByOrNull { abs(slot(it.date) - s) }?.takeIf { abs(slot(it.date) - s) <= within } }
    val shot = LocalShot.current; val sift = remember(shot) { shot?.sift ?: Sift() }; val times = tallness("year"); val tall = times.floatValue          // one for all years: they are compared by eye
    Canvas(Modifier.fillMaxWidth().height(170.dp * tall).onSizeChanged { width = it.width }.pointed(days) { x -> point(x?.let { near(it, 1) }) }
        .pointerInput(days) { detectTapGestures { at -> near(at.x, 5)?.let { open(it.date) } } }) {          // a day is narrower than a finger
        val (bottom, top) = range; val fine = if (tall >= 2f) 2 else 1; val marks = (-10 * fine..10 * fine).map { if (Units.celsius) Show.TEMP.back(it * 10f / fine) else it * 20f / fine }.filter { it in bottom..top }; val y = { v: Float, h: Float -> (h * (top - v) / (top - bottom)) }
        val h = frame(m, style, c.grid, marks, y) { Show.TEMP.n(it) }
        val left = Left.toPx(); val step = (size.width - left) / SLOTS; val x = { s: Int -> left + (s + 0.5f) * step }
        with(Sifted(this, sift, c, null) { it }) { if (n != null) {
            val band = Path(); val all = (0 until SLOTS).map { LocalDate.of(2020, 1, 1).plusDays(it.toLong()) }
            all.forEachIndexed { i, d -> if (i == 0) band.moveTo(x(0), y(n.high(d), h)) else band.lineTo(x(i), y(n.high(d), h)) }
            all.indices.reversed().forEach { band.lineTo(x(it), y(n.low(all[it]), h)) }; band.close()
            drawPath(band, c.usual)
        }
        for (d in days) {
            val v = n?.off(d); val color = if (n == null) c.s1 else if (v == null || abs(v) <= Climate.close) c.soft else if (v > 0) c.s2 else c.s1
            val a = y(d.tmax, h); val b = y(d.tmin, h)
            drawLine(color, Offset(x(slot(d.date)), a), Offset(x(slot(d.date)), maxOf(b, a + 1f)), (step * 0.75f).coerceAtLeast(1f))
        } }
    }
    Grip(times, 170.dp)
}

/** Rain added up from the start of each year; the newest two years in color, earlier ones gray. */
@Composable
private fun ColumnScope.RainGraph(years: List<Pair<Int, List<Day>>>) {
    val c = look(); val m = rememberTextMeasurer(); val style = TextStyle(fontSize = 10.sp, color = c.soft)
    val lines = remember(years) { years.map { (y, days) -> var sum = 0f; y to days.filter { !it.rain.isNaN() }.sortedBy { it.day }.map { sum += it.rain; slot(it.date) to sum } }.filter { it.second.isNotEmpty() } }
    val color = { i: Int -> when (i) { 0 -> c.s1; 1 -> c.s2; else -> c.mute } }
    Text("Rain through the year, ${Show.RAIN.word}", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    val hide = hidden("year rain"); val shown = lines.filter { "${it.first}" !in hide }.ifEmpty { lines }; val shot = LocalShot.current; SideEffect { shot?.name = "Rain through the year" }
    val today = lines[0].second.last().first; val date = LocalDate.of(2020, 1, 1).plusDays(today.toLong()).format(short)
    lines.forEachIndexed { i, (year, line) ->
        val days = years.first { it.first == year }.second; val first = days.last().date
        Legend(hide, "$year", lines.map { "${it.first}" }) { Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(8.dp)) { drawRect(color(i)) }
            Text(" $year: ${Show.RAIN.n(line.lastOrNull { it.first <= today }?.second ?: 0f, 2)} by $date" + (if (line.last().second - (line.lastOrNull { it.first <= today }?.second ?: 0f) > 0.004f) ", ${Show.RAIN.n(line.last().second, 2)} in all" else "") +
                (if (first.dayOfYear > 1) ", from ${first.format(short)}" else ""), color = c.soft, fontSize = 12.sp)
        } }
    }
    val times = tallness("year rain"); val marks = marksFor(times.floatValue); val scale = remember(shown, marks) { fitted(0f, maxOf(1f, shown.maxOf { it.second.last().second }), Show.RAIN, true, marks) }
    Canvas(Modifier.fillMaxWidth().padding(top = 6.dp).height(150.dp * times.floatValue)) {
        val y = { v: Float, h: Float -> h * (1 - v / scale.hi) }
        val h = frame(m, style, c.grid, scale.marks, y, scale::say)
        val left = Left.toPx(); val step = (size.width - left) / SLOTS
        lines.indices.reversed().forEach { i -> if (lines[i] !in shown) return@forEach
            val p = Path(); lines[i].second.forEachIndexed { k, (s, v) -> val x = left + (s + 0.5f) * step; if (k == 0) p.moveTo(x, y(v, h)) else p.lineTo(x, y(v, h)) }
            drawPath(p, color(i), style = Stroke(2.dp.toPx()))
        }
    }
    Grip(times, 150.dp)
}
