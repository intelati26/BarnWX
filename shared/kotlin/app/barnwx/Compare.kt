package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlin.math.*

/** A stretch of time with the mean difference over it and the station's mean wind, NaN without an anemometer. */
class Block(val from: Long, val to: Long, val mean: Float, val wind: Float)
/** One local day of the difference: mean, spread, and its ends with their times. */
class GapDay(val date: LocalDate, val mean: Float, val sd: Float, val lo: Float, val loT: Long, val hi: Float, val hiT: Long)

/** The station against the area over a few days, after plotter.py of StationComparisonScripts: the difference is station minus area, so below 0 the station is colder (or drier). */
class Against(val r: Readings, val mine: FloatArray, val area: FloatArray, /** Where URMA gives way to RTMA. */ val until: Long? = null,
              /** The area with the guess after it, and where that begins. The guess is drawn, but counts in no difference. */ val full: FloatArray = area, val guessed: Long? = null) {
    val gap = FloatArray(r.size) { mine[it] - area[it] }          // NaN wherever either is

    /** The mean of the difference from 90 minutes before each reading to 90 after. */
    val smooth: FloatArray = run {
        var a = 0; var b = 0; var s = 0.0; var n = 0
        FloatArray(r.size) { i ->
            while (b < r.size && r.t[b] <= r.t[i] + 5400) { if (!gap[b].isNaN()) { s += gap[b]; n++ }; b++ }
            while (r.t[a] < r.t[i] - 5400) { if (!gap[a].isNaN()) { s -= gap[a]; n-- }; a++ }
            if (gap[i].isNaN() || n == 0) Float.NaN else (s / n).toFloat()
        }
    }

    private val step = usualStep(r.t).coerceAtLeast(60)
    /** Means over [hours] of the local clock, from midnight. Those with less than a third of their readings are left out. */
    fun blocks(hours: Int): List<Block> = r.t.indices.groupBy { val z = java.time.Instant.ofEpochSecond(r.t[it]).atZone(zone); z.toLocalDate().atTime(z.hour / hours * hours, 0) }.toSortedMap().mapNotNull { (at, q) ->
        val g = q.filter { !gap[it].isNaN() }; if (g.size < hours * 1200 / step) return@mapNotNull null
        val w = r.get(Field.WIND).let { v -> q.map { v[it] }.filter { !it.isNaN() } }
        Block(at.atZone(zone).toEpochSecond(), at.plusHours(hours.toLong()).atZone(zone).toEpochSecond(), g.map { gap[it] }.average().toFloat(), if (w.isEmpty()) Float.NaN else w.average().toFloat())
    }

    val days: List<GapDay> = r.t.indices.filter { !gap[it].isNaN() }.groupBy { Daily.dayOf(r.t[it], zone) }.toSortedMap().filter { it.value.size >= 24 }.map { (d, q) ->
        val m = q.map { gap[it] }.average(); val lo = q.minBy { gap[it] }; val hi = q.maxBy { gap[it] }
        GapDay(d, m.toFloat(), sqrt(q.sumOf { (gap[it] - m).pow(2) } / (q.size - 1)).toFloat(), gap[lo], r.t[lo], gap[hi], r.t[hi])
    }
    val mean = gap.filter { !it.isNaN() }.let { if (it.isEmpty()) Float.NaN else it.average().toFloat() }
}

private fun signed(v: Float, dec: Int = 1) = if (v.isNaN()) "-" else (if (v >= 0.05f) "+" else "") + Show.GAP(v, dec)
private val shortDay = DateTimeFormatter.ofPattern("d MMM")

/** The Area page: the graphs, a row per day, the averages of everything stored, and the way to fetch more. */
@Composable
fun Compare(h: Home, open: (Int) -> Unit) {
    val c = look(); val index = remember(h) { h.days.withIndex().associate { it.value.date to it.index } }
    var span by rememberSaveable { mutableIntStateOf(2) }
    var dew by rememberSaveable { mutableStateOf(false) }
    var back by rememberSaveable { mutableStateOf(0) }            // how many days before today the graph ends
    val today = Daily.dayOf(h.last, zone); val first = h.days.minOf { it.date }
    val end = today.minusDays(back.toLong()); val start = end.minusDays(span - 1L)
    // the newest stretch ends with the last reading; earlier ones are whole days
    val t1 = if (back == 0) h.last + 1 else end.plusDays(1).atStartOfDay(zone).toEpochSecond(); val t0 = if (back == 0) h.last - span * 86400L else start.atStartOfDay(zone).toEpochSecond()
    val key = listOf(t0, t1, dew, Area.quick, Area.guess, Area.hours.first.size)
    if (back == 0) LaunchedEffect(h, Area.hours.first.size) { Area.newest(h.db.sql) }
    val cursor = remember(span, back, dew) { mutableStateOf<Long?>(null) }
    val data by produceState<Pair<Any, Against>?>(null, key) {
        value = withContext(Dispatchers.IO) {
            val r = h.db.readings(t0, t1, "area, $span days", listOf(Field.TEMP, Field.DEW, Field.WIND, Field.SOLAR))
            key to Against(r, r.get(if (dew) Field.DEW else Field.TEMP), Area.line(r.t, dew), Area.until?.takeIf { it < t1 }, Area.line(r.t, dew, true), Area.guessed?.takeIf { it < t1 && !dew })
        }
    }
    Page {
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                listOf(2, 7, 30).forEach { n -> Pick("$n days", span == n) { span = n } }
                Spacer(Modifier.weight(1f))
                Pick("Temp", !dew) { dew = false }; Pick("Dew point", dew) { dew = true }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Step("\u2039", start > first) { back += span }
                Text(if (back == 0) "Last $span days" else "${start.format(shortDay)} to ${end.format(DateTimeFormatter.ofPattern("d MMM yyyy"))}", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Step("\u203A", back > 0) { back = maxOf(0, back - span) }
            }
            val a = data?.takeIf { it.first == key }?.second
            when {
                a == null -> Text("Reading stored data", color = c.soft, fontSize = 13.sp, modifier = Modifier.height(420.dp))
                a.r.size == 0 -> Text("No readings on these days", color = c.soft, fontSize = 13.sp)
                else -> Graphs(a, span, dew, t0, t1, cursor)
            }
            if (a != null && a.r.size > 0 && !dew) CheckButton(h, a, t0, t1, back == 0)
        }
        val a = data?.takeIf { it.first == key }?.second
        if (a != null && a.days.isNotEmpty()) Card {
            Text("Day by day, station minus area", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            a.days.reversed().forEach { d -> Row(Modifier.fillMaxWidth().clickable { index[d.date]?.let(open) }.padding(vertical = 5.dp)) {
                Text(d.date.format(DateTimeFormatter.ofPattern("EEE d MMM")), color = c.soft, fontSize = 13.sp, modifier = Modifier.weight(1.1f))
                Text(signed(d.mean), color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(0.7f))
                Text("${signed(d.lo)} ${clockTime(d.loT)}", color = c.s1, fontSize = 12.sp, modifier = Modifier.weight(1.4f))
                Text("${signed(d.hi)} ${clockTime(d.hiT)}", color = c.s2, fontSize = 12.sp, modifier = Modifier.weight(1.4f)) } }
            Text("The average, then the lowest and highest difference and when", color = c.soft, fontSize = 11.sp)
        }
        Card { AreaCard(h) { d -> index[d]?.let(open) } }
        Card { AreaBack(h.db.sql, YearMonth.from(start)) }
    }
}

/** Hands the shown days to other apps as a picture, a check of the station in the manner of plotter.py. */
@Composable
private fun CheckButton(h: Home, a: Against, t0: Long, t1: Long, live: Boolean) {
    val c = look(); val scope = rememberCoroutineScope(); val give = rememberGive(); var said by remember(t0) { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.TextButton({ busy = true; scope.launch {
            said = try { val from = maxOf(t0, h.days.minOf { it.start }); val r = withContext(Dispatchers.IO) { h.db.readings(t0, t1, "check", listOf(Field.TEMP, Field.WIND, Field.SOLAR, Field.RDAY)) }
                val end = if (live) System.currentTimeMillis() / 1000 else t1 - 1; val svg = Area.check(h.db, r, from, end, live) { said = it }.let { k -> withContext(Dispatchers.Default) { k.svg() } }
                give("barnwx-check-" + java.time.Instant.ofEpochSecond(end).atOffset(java.time.ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm")) + ".svg", svg.toByteArray()); ""
            } catch (e: Exception) { "Stopped: ${e.real().why}" } finally { busy = false } } }, enabled = !busy) { Text("Share station check (SVG)") }
        Text(said, color = c.soft, fontSize = 12.sp)
    }
    Text("In that picture the difference is model minus station, as in plotter.py: above 0 your station reads colder. Times are UTC.", color = c.soft, fontSize = 11.sp)
}

@Composable
private fun Pick(text: String, on: Boolean, go: () -> Unit) = Text(text, color = if (on) look().ink else look().soft, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, fontSize = 13.sp, maxLines = 1, modifier = Modifier.clickable(onClick = go).padding(horizontal = 6.dp, vertical = 10.dp))
@Composable
private fun Step(text: String, on: Boolean, go: () -> Unit) = Text(text, color = if (on) look().ink else look().grid, fontSize = 26.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.width(56.dp).clickable(on, onClick = go).padding(vertical = 2.dp))

@Composable
private fun Key(col: Color, text: String, value: String = "") = Sifting(col) { Row(verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(12.dp, 3.dp)) { drawRect(col) }; Text(" $text ", color = look().soft, fontSize = 12.sp); if (value.isNotEmpty()) Text(value, color = look().ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
} }

@Composable
private fun Graphs(a: Against, span: Int, dew: Boolean, t0: Long, t1: Long, cursor: MutableState<Long?>) {
    val c = look(); val r = a.r; val i = cursor.value?.let { nearest(r.t, it) } ?: -1
    val none = a.area.all { it.isNaN() }
    val blocks = remember(a) { a.blocks(if (span > 7) 24 else 6) }; val labels = remember(a) { if (span <= 2) a.blocks(6) else if (span <= 7) a.blocks(24) else emptyList() }
    val nights = remember(a) { if (span > 7) emptyList() else dark(r) }          // thirty of them would only be stripes
    fun at(v: FloatArray) = (if (i >= 0) v[i] else Float.NaN).let { if (it.isNaN()) "" else Show.TEMP(it, 1) }
    Text(if (i >= 0) java.time.Instant.ofEpochSecond(r.t[i]).atZone(zone).format(DateTimeFormatter.ofPattern("EEE d MMM, ")) + clockTime(r.t[i]) + r.get(Field.WIND)[i].let { if (it.isNaN()) "" else ", wind ${Show.WIND(it)}" }
        else if (none) "The area's hours are not stored for these days; fetch them at the bottom of this page" else "Tap or point at a graph to read it", color = c.soft, fontSize = 12.sp)
    FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { Key(c.s1, "Your station", at(a.mine)); Key(c.s2, "Area (URMA)", at(a.full)) }
    Chart(r, 200.dp, t0, t1, nights, cursor, listOf(a.mine, a.full), 5f, Show.TEMP) { m, style, x, y, _ ->
        val cut = a.until?.let { u -> r.t.binarySearch(u).let { if (it >= 0) it else -it - 1 } } ?: r.size
        line(r, FloatArray(r.size) { if (it <= cut) a.area[it] else Float.NaN }, c.s2, 2.dp, x, y)
        drawPath(linePath(r.t, FloatArray(r.size) { if (it >= cut) a.area[it] else Float.NaN }, x, y), c.s2, style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
        a.guessed?.let { g -> val k = r.t.binarySearch(g).let { if (it >= 0) it else maxOf(0, -it - 2) }          // dots
            drawPath(linePath(r.t, FloatArray(r.size) { if (it >= k) a.full[it] else Float.NaN }, x, y), c.s2, style = Stroke(2.5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 5.dp.toPx())))) }
        line(r, a.mine, c.s1, 2.dp, x, y)
        // each day's high and low
        if (span <= 7) r.t.indices.filter { !a.mine[it].isNaN() }.groupBy { Daily.dayOf(r.t[it], zone) }.values.forEach { q -> for (hi in listOf(true, false)) {
            val k = if (hi) q.maxBy { a.mine[it] } else q.minBy { a.mine[it] }; if (k - q.first() < 3 || q.last() - k < 3) continue; val p = Offset(x(r.t[k]), y(a.mine[k])); drawCircle(c.s1, 3.dp.toPx(), p)
            val t = m.measure(Show.TEMP(a.mine[k]), style.copy(color = c.ink)); drawText(t, topLeft = Offset((p.x - t.size.width / 2).coerceAtMost(size.width - t.size.width).coerceAtLeast(40.dp.toPx()), if (hi) maxOf(0f, p.y - t.size.height - 3.dp.toPx()) else minOf(p.y + 3.dp.toPx(), size.height - 18.dp.toPx() - t.size.height))) } }
        if (i >= 0) for ((v, col) in listOf(a.full to c.s2, a.mine to c.s1)) if (!v[i].isNaN()) drawCircle(col, 4.dp.toPx(), Offset(x(r.t[i]), y(v[i])))
    }
    if (none) return
    a.until?.let { Text("Dashed since ${clockTime(it)}: RTMA, NOAA's quicker estimate. URMA replaces it about 7 hours later; it is not stored.", color = c.soft, fontSize = 11.sp) }
    a.guessed?.let { val v = a.full.lastOrNull { x -> !x.isNaN() }; if (v != null) Text("Dotted since ${clockTime(it)}: a guess, ${Show.TEMP(v)} now. That hour, changed as NOAA's HRRR model expects up to the next full hour; mostly within ${Show.GAP(3f)}. The differences below leave it out.", color = c.soft, fontSize = 11.sp) }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Station minus area", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f)); Text("average ${signed(a.mean)}", color = c.soft, fontSize = 12.sp) }
    FlowRow(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        if (span <= 7) Key(c.mute, "Each reading", if (i >= 0) signed(a.gap[i]) else ""); Key(c.s3, "3-hour average", if (i >= 0) signed(a.smooth[i]) else ""); Key(c.ink, if (span > 7) "Day" else "6 hours") }
    Chart(r, 190.dp, t0, t1, nights, cursor, listOf(if (span <= 7) a.gap else a.smooth, floatArrayOf(0f)), 4f, Show.GAP, if (labels.isEmpty()) 0.dp else 32.dp) { m, style, x, y, foot ->
        drawLine(c.soft, Offset(40.dp.toPx(), y(0f)), Offset(size.width, y(0f)), 1.5.dp.toPx())
        if (span <= 7) line(r, a.gap, c.mute, 1.dp, x, y); line(r, a.smooth, c.s3, 2.dp, x, y)
        blocks.forEach { b -> drawLine(c.ink, Offset(x(maxOf(b.from, t0)), y(b.mean)), Offset(x(minOf(b.to, t1)), y(b.mean)), 2.5.dp.toPx()) }
        // under the graph, where they cover nothing: the mean of each block and the station's wind in it
        var free = 40.dp.toPx()
        labels.forEach { b -> val mid = (x(maxOf(b.from, t0)) + x(minOf(b.to, t1))) / 2; val wide = maxOf(m.measure(signed(-10f), style.copy(fontWeight = FontWeight.Bold)).size.width, if (span <= 2) m.measure(Show.WIND(10f), style).size.width else 0) + 4.dp.toPx(); if (mid - wide / 2 < free) return@forEach; free = mid + wide / 2
            listOf(m.measure(signed(b.mean), style.copy(color = if (abs(b.mean) < 0.05f) c.ink else if (b.mean < 0) c.s1 else c.s2, fontWeight = FontWeight.Bold)), m.measure(if (b.wind.isNaN()) "" else if (span <= 2) Show.WIND(b.wind) else Show.WIND.n(b.wind, 1), style)).forEachIndexed { k, t ->
                drawText(t, topLeft = Offset((mid - t.size.width / 2).coerceAtMost(size.width - t.size.width).coerceAtLeast(40.dp.toPx()), foot + k * 14.dp.toPx())) } }
        if (i >= 0 && !a.smooth[i].isNaN()) drawCircle(c.s3, 4.dp.toPx(), Offset(x(r.t[i]), y(a.smooth[i])))
    }
    Text("Below 0 your station is ${if (dew) "drier" else "colder"} than the area." + (if (labels.isEmpty()) "" else if (span <= 2) " Under the graph: each 6 hours' average and your wind." else " Under the graph: each day's average and your wind in ${Show.WIND.short}.") + if (nights.isEmpty()) "" else " Gray is night.", color = c.soft, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
}

/** The stretches without sun, by the station's own light sensor; none if it has none. An hour of gray sky at noon is not a night. */
private fun dark(r: Readings): List<Pair<Long, Long>> {
    val s = r.get(Field.SOLAR); val out = ArrayList<Pair<Long, Long>>(); var from = 0L; var last = 0L
    for (i in s.indices) if (!s[i].isNaN()) { if (s[i] < 1f) { if (from == 0L) from = r.t[i]; last = r.t[i] } else if (from != 0L) { out += from to last; from = 0L } }
    if (from != 0L) out += from to last
    return out.filter { it.second - it.first > 3600 }
}

private fun DrawScope.line(r: Readings, v: FloatArray, col: Color, w: Dp, x: (Long) -> Float, y: (Float) -> Float) = drawPath(linePath(r.t, v, x, y), col, style = Stroke(w.toPx(), join = StrokeJoin.Round))

/** The frame both graphs share: scale, days, nights and the cursor. [draw] gets the ways to place a time and a value, and where the room of [under] begins. */
@Composable
private fun Chart(r: Readings, height: Dp, t0: Long, t1: Long, nights: List<Pair<Long, Long>>, cursor: MutableState<Long?>, values: List<FloatArray>, least: Float, show: Show, under: Dp = 0.dp,
                  draw: DrawScope.(TextMeasurer, TextStyle, (Long) -> Float, (Float) -> Float, Float) -> Unit) = Column {
    val times = tallness("area " + show.name); val close = times.floatValue > 1f; val marks = marksFor(times.floatValue); val c = look(); val m = rememberTextMeasurer(); val style = TextStyle(fontSize = 10.sp, color = c.soft)
    val shot = LocalShot.current; val sift = remember(shot) { shot?.sift ?: Sift() }; val reach = remember(values.toList()) { Reach() }; val part = if (sift.any) reach.of { !sift.out(it, c) } else null
    val scale = remember(values.toList(), close, marks, part) { scaleOf(part?.let { listOf(floatArrayOf(it.first, it.second)) } ?: values, if (close) least / 4 else least, show = show, marks = marks) ?: Scale(listOf(0f, least)) }; val names = remember(t0, t1) { axis(t0, t1) }
    val left = with(androidx.compose.ui.platform.LocalDensity.current) { Beside.toPx() }; var width by remember { mutableIntStateOf(1) }
    fun time(x: Float) = t0 + ((t1 - t0) * ((x - left) / (width - left)).coerceIn(0f, 1f)).toLong()
    Canvas(Modifier.fillMaxWidth().height(height * times.floatValue + under).pointed(r) { cursor.value = it?.let(::time) }.onSizeChanged { width = it.width }
        .pointerInput(r) { detectTapGestures { cursor.value = time(it.x) } }.pointerInput(r) { detectHorizontalDragGestures { e, _ -> e.consume(); cursor.value = time(e.position.x) } }) {
        val top = Above.toPx(); val h = size.height - top - Under.toPx() - under.toPx()
        val x = { t: Long -> left + (size.width - left) * (t - t0) / (t1 - t0) }; val y = { v: Float -> top + h * (1 - scale.up(v)) }
        nights.forEach { (a, b) -> drawRect(c.mute.copy(alpha = 0.18f), Offset(x(a), top), Size(x(b) - x(a), h)) }
        levels(m, style, c.grid, scale.marks, left, y) { scale.say(it) + "\u00B0" }; times(m, style, c.grid, names, left, top, top + h, x)
        draw(Sifted(this, sift, c, reach) { scale.lo + (scale.hi - scale.lo) * (1 - (it - top) / h) }, m, style, x, y, top + h + 19.dp.toPx()); reach.done()
        cursor.value?.let { val i = nearest(r.t, it); if (i >= 0) drawLine(c.ink, Offset(x(r.t[i]), top), Offset(x(r.t[i]), top + h), 1.dp.toPx()) }
    }
    Grip(times, height)
}
