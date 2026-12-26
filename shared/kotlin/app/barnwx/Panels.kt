package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.*

/** The device's time zone, read on each use so a change applies without restarting. */
val zone: ZoneId get() = ZoneId.systemDefault()
private val hour = DateTimeFormatter.ofPattern("h a")
fun hourName(t: Long) = Instant.ofEpochSecond(t).atZone(zone).format(hour)
private val clock = DateTimeFormatter.ofPattern("h:mm a")
fun clockTime(t: Long): String = Instant.ofEpochSecond(t).atZone(zone).format(clock)
fun num(v: Float, dec: Int): String = if (v.isNaN()) "-" else "%.${dec}f".format(java.util.Locale.US, v).let { if (it.toFloat() == 0f) it.removePrefix("-") else it }
fun compass(d: Float): String = if (d.isNaN()) "-" else listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")[(d / 22.5f).roundToInt() % 16]

class Look(val page: Color, val card: Color, val ink: Color, val soft: Color, val grid: Color, val s1: Color, val s2: Color, val s3: Color, val mute: Color)
private val lightLook = Look(Color(0xFFF3F3F3), Color.White, Color(0xFF191919), Color(0xFF666666), Color(0xFFE3E3E3), Color(0xFF257DE0), Color(0xFFF47230), Color(0xFF00B894), Color(0xFFC9CDD1))
private val darkLook = Look(Color.Black, Color(0xFF191919), Color(0xFFEFEFEF), Color(0xFF9C9C9C), Color(0xFF333333), Color(0xFF338CED), Color(0xFFE76624), Color(0xFF00A888), Color(0xFF55595D))
// OLED: every surface truly black, so those pixels are off; cards are told apart by their outline
private val oledLook = Look(Color.Black, Color.Black, Color(0xFFD6D6D6), Color(0xFF8E8E8E), Color(0xFF2A2A2A), Color(0xFF338CED), Color(0xFFE76624), Color(0xFF00A888), Color(0xFF44484B))

/** The theme setting and its choices; "auto" follows the device. */
val themes = listOf("auto" to followName, "light" to "Light gray", "dark" to "Dark", "oled" to "OLED black")
var themeChoice by mutableStateOf("auto")
@Composable fun isDark(): Boolean = themeChoice == "dark" || themeChoice == "oled" || (themeChoice == "auto" && isSystemInDarkTheme())
@Composable fun look(): Look = when { !isDark() -> lightLook; themeChoice == "oled" -> oledLook; else -> darkLook }

enum class Mark { LINE, BAR, DOT }
/** [need] is the sensor it comes from. */
class Series(val label: String, val color: (Look) -> Color, val mark: Mark = Mark.LINE, val need: Field, val get: (Readings) -> FloatArray)

/** One chart; the charts themselves are in Sensors.kt. [words] names the values 0, 1, 2 of a sensor that reports a state. [from] and [to] fix the scale's ends; [least] is the smallest top or span, so a flat line does not fill the panel with noise. */
class Panel(val id: String, val title: String, val unit: String, val dec: Int, val series: List<Series>, val tiles: List<String>, val from: Float?, val to: Float?, val least: Float,
            val direction: Boolean, val hideWhenEmpty: Boolean, val words: List<String>?, val note: (Readings) -> String?,
            /** The usual range on a date, drawn behind the lines. */
            val band: ((LocalDate) -> Pair<Float, Float>)? = null) {
    val indoor get() = series.all { Places.indoors(it.need) }
    fun text(v: Float) = if (direction) compass(v) else if (words != null) words.getOrNull(v.roundToInt0()) ?: num(v, 0) else num(v, dec)
    private fun Float.roundToInt0() = if (isNaN()) -1 else roundToInt()
}

fun slotColor(slot: Int): (Look) -> Color = { when (slot) { 1 -> it.s1; 2 -> it.s2; 3 -> it.s3; else -> it.mute } }

fun Panel.empty(r: Readings) = series.all { q -> val v = q.get(r); var i = 0; while (i < v.size && v[i].isNaN()) i++; i == v.size }

/** Round-number ticks covering [lo, hi]: about three steps. */
fun ticks(lo: Float, hi: Float): List<Float> {
    val raw = (hi - lo) / 3f
    val mag = 10f.pow(floor(log10(raw)))
    val step = listOf(1f, 2f, 5f, 10f).first { it * mag >= raw * 0.999f } * mag
    val k0 = floor(lo / step + 1e-3f).toInt(); val k1 = ceil(hi / step - 1e-3f).toInt()
    return (k0..k1).map { it * step }
}

/** One titled chart. [cursor] is the time picked on any panel, shared by all of them. */
@Composable
fun PanelView(p: Panel, r: Readings, cursor: MutableState<Long?>, modifier: Modifier = Modifier) {
    val c = look()
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(p.title, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (p.unit.isNotEmpty()) Text("  ${p.unit}", color = c.soft, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            remember(p, r) { p.note(r) }?.let { Text(it, color = c.soft, fontSize = 12.sp) }
        }
        if (p.empty(r)) { Text("No readings from this sensor", color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp)); return@Column }
        val vals = remember(p, r) { p.series.map { it.get(r) } }
        val at = cursor.value
        val i = if (at == null || at < r.from || at > r.to) -1 else nearest(r.t, at)
        FlowRow(Modifier.padding(top = 2.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            p.series.forEachIndexed { k, q ->
                val v = if (i >= 0) vals[k][i] else vals[k].lastOrNull { !it.isNaN() } ?: Float.NaN
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.size(8.dp)) { drawCircle(q.color(c)) }
                    Text(" ${q.label} ", color = c.soft, fontSize = 12.sp)
                    Text(p.text(v), color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        Plot(p, r, vals, i, c) { cursor.value = it }
    }
}

fun nearest(t: LongArray, at: Long): Int {
    if (t.isEmpty()) return -1
    val j = t.binarySearch(at).let { if (it >= 0) it else -it - 1 }
    if (j <= 0) return 0
    if (j >= t.size) return t.size - 1
    return if (at - t[j - 1] <= t[j] - at) j - 1 else j
}

@Composable
private fun Plot(p: Panel, r: Readings, vals: List<FloatArray>, at: Int, c: Look, pick: (Long?) -> Unit) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = 11.sp, color = c.soft)
    val band = remember(p, r) { p.band?.let { usual(r, it) } }
    val scale = remember(p, r) {
        if (p.direction) return@remember Scale(listOf(0f, 90f, 180f, 270f, 360f))
        if (p.words != null) return@remember Scale(p.words.indices.map { it.toFloat() })
        if (p.from != null && p.to != null) return@remember Scale(if (p.to == 100f) listOf(0f, 50f, 100f) else listOf(0f, 10f, 20f, p.to))
        var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
        for (a in vals) for (v in a) if (!v.isNaN()) { if (v < lo) lo = v; if (v > hi) hi = v }
        band?.forEach { (_, a, b) -> lo = min(lo, a); hi = max(hi, b) }
        if (p.from != null) lo = p.from
        if (hi - lo < p.least) { if (p.from == null) { val m = (hi + lo) / 2; lo = m - p.least / 2; hi = m + p.least / 2 } else hi = lo + p.least }
        fitted(lo, hi, p.from != null)
    }
    val hours = remember(r.from, r.to) { axis(r.from, r.to) }
    val left = 40.dp; val room = with(LocalDensity.current) { left.toPx() }; var width by remember { mutableIntStateOf(1) }
    Canvas(
        Modifier.fillMaxWidth().height(128.dp).pointed(r) { x -> pick(x?.let { timeAt(r, it, room, width.toFloat()) }) }.onSizeChanged { width = it.width }
            .pointerInput(r) { val l = left.toPx(); detectTapGestures { pick(timeAt(r, it.x, l, size.width.toFloat())) } }
            .pointerInput(r) { val l = left.toPx(); detectHorizontalDragGestures { e, _ -> e.consume(); pick(timeAt(r, e.position.x, l, size.width.toFloat())) } }
    ) {
        val l = left.toPx(); val w = size.width - l; val top = 6.dp.toPx(); val h = size.height - top - 18.dp.toPx()
        val yt = scale.marks; val lo = scale.lo; val hi = scale.hi; val span = (r.to - r.from).toFloat()
        fun x(t: Long) = l + w * (t - r.from) / span
        fun y(v: Float) = top + h * (1 - (v - lo) / (hi - lo))
        val dec = if (yt.any { abs(it - it.roundToInt()) > 0.01f }) (if (yt.any { abs(it * 10 - (it * 10).roundToInt()) > 0.01f }) 2 else 1) else 0
        band?.let { all -> val path = Path(); all.forEachIndexed { i, (t, _, b) -> if (i == 0) path.moveTo(x(t), y(b)) else path.lineTo(x(t), y(b)) }; all.asReversed().forEach { (t, a, _) -> path.lineTo(x(t), y(a)) }; path.close(); drawPath(path, c.mute.copy(alpha = 0.35f)) }
        yt.forEach { v ->
            drawLine(c.grid, Offset(l, y(v)), Offset(size.width, y(v)), 1.dp.toPx())
            val m = measurer.measure(if (p.direction) compass(v % 360f) else if (p.words != null) p.text(v) else num(v, dec), style)
            drawText(m, topLeft = Offset(l - 6.dp.toPx() - m.size.width, y(v) - m.size.height / 2f))
        }
        hours.forEach { (t, name) ->
            drawLine(c.grid, Offset(x(t), top), Offset(x(t), top + h), 1.dp.toPx())
            val m = measurer.measure(name, style)
            drawText(m, topLeft = Offset((x(t) - m.size.width / 2f).coerceIn(l, size.width - m.size.width), top + h + 3.dp.toPx()))
        }
        // the first series named is the main one, so lines are drawn last to first
        p.series.indices.sortedWith(compareBy({ p.series[it].mark != Mark.BAR }, { -it })).forEach { k ->
            val q = p.series[k]; val v = vals[k]; val col = q.color(c)
            when (q.mark) {
                Mark.BAR -> { val bw = max(1f, w * (if (r.raw == null) 300f else 3600f) / span * 0.7f); val top1 = if (v.size > 2 * w) highest(v, w.toInt()) { ((x(r.t[it]) - l)).toInt() } else null
                    for (i in v.indices) if (v[i] > lo && (top1 == null || top1[(x(r.t[i]) - l).toInt().coerceIn(0, top1.size - 1)] == i)) drawRect(col, Offset(x(r.t[i]) - bw / 2, y(v[i])), Size(bw, y(lo) - y(v[i]))) }
                Mark.DOT -> for (i in v.indices step (v.size / 2500 + 1).let { if (p.direction) it else 1 }) if (!v[i].isNaN()) drawCircle(col, (if (p.direction) 1.5.dp else 4.dp).toPx(), Offset(x(r.t[i]), y(v[i])))
                Mark.LINE -> drawPath(if (v.size > 3 * w) densePath(r.t, v, r.gap, ::x, ::y) else linePath(r.t, v, ::x, ::y, r.gap), col, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
            }
        }
        if (at >= 0) {
            drawLine(c.ink, Offset(x(r.t[at]), top), Offset(x(r.t[at]), top + h), 1.dp.toPx())
            p.series.indices.reversed().forEach { k -> val q = p.series[k]; val v = vals[k][at]
                if (!v.isNaN() && q.mark != Mark.BAR) { drawCircle(c.card, 6.dp.toPx(), Offset(x(r.t[at]), y(v))); drawCircle(q.color(c), 4.dp.toPx(), Offset(x(r.t[at]), y(v))) } }
        }
    }
}

/** The usual range over [r]: its time, low and high at both ends and at noon of the days between, no more than about 300 of them. */
private fun usual(r: Readings, of: (LocalDate) -> Pair<Float, Float>): List<Triple<Long, Float, Float>> {
    val a = Instant.ofEpochSecond(r.from).atZone(zone).toLocalDate(); val b = Instant.ofEpochSecond(r.to).atZone(zone).toLocalDate(); val step = (b.toEpochDay() - a.toEpochDay()) / 300 + 1
    val noons = generateSequence(a) { it.plusDays(step) }.takeWhile { it <= b }.map { it.atTime(12, 0).atZone(zone).toEpochSecond() to it }.filter { it.first > r.from && it.first < r.to }.toList()
    return (listOf(r.from to a) + noons + listOf(r.to to b)).map { (t, d) -> of(d).let { Triple(t, it.first, it.second) } }
}
private fun timeAt(r: Readings, x: Float, left: Float, width: Float): Long = r.from + ((r.to - r.from) * ((x - left) / (width - left)).coerceIn(0f, 1f)).toLong()

/** Of all values that fall on the same dot across, which is the highest: its number for each of [n] dots, or -1. */
private fun highest(v: FloatArray, n: Int, at: (Int) -> Int): IntArray { val out = IntArray(n + 1) { -1 }; for (i in v.indices) { if (v[i].isNaN()) continue; val k = at(i).coerceIn(0, n); if (out[k] < 0 || v[i] > v[out[k]]) out[k] = i }; return out }
/** The same line as [linePath] when there are several readings to each dot across: only the lowest and highest of each are drawn. */
private fun densePath(t: LongArray, v: FloatArray, gap: Long, x: (Long) -> Float, y: (Float) -> Float) = Path().also { p ->
    var prev = 0L; var at = -1; var lo = 0f; var hi = 0f; var new = true
    fun put() { if (at < 0) return; if (new) p.moveTo(at.toFloat(), y(lo)) else p.lineTo(at.toFloat(), y(lo)); p.lineTo(at.toFloat(), y(hi)); new = false }
    for (i in v.indices) { if (v[i].isNaN()) continue; val k = x(t[i]).toInt(); val broken = prev != 0L && t[i] - prev > gap
        if (k != at || broken) { put(); if (broken) new = true; at = k; lo = v[i]; hi = v[i] } else { lo = min(lo, v[i]); hi = max(hi, v[i]) }; prev = t[i] }
    put()
}

/** A line that breaks where readings are missing for more than [gap] seconds. */
fun linePath(t: LongArray, v: FloatArray, x: (Long) -> Float, y: (Float) -> Float, gap: Long = 1200) = Path().also { p ->
    var prev = 0L
    for (i in v.indices) {
        if (v[i].isNaN()) continue
        if (prev == 0L || t[i] - prev > gap) p.moveTo(x(t[i]), y(v[i])) else p.lineTo(x(t[i]), y(v[i]))
        prev = t[i]
    }
}

/** The latest of every value that has no graph, from outdoors or from indoors. */
@Composable
fun Others(r: Readings, seen: Set<Field>, indoor: Boolean = false) {
    val c = look(); val all = remember(r, seen, indoor) { others(r, seen, indoor) }
    Column {
        Text(if (indoor) "Other indoor readings" else "Other readings", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        if (all.isEmpty()) Text("None", color = c.soft, fontSize = 13.sp)
        all.forEach { (name, v) -> Row(Modifier.fillMaxWidth().padding(top = 3.dp)) { Text(name, color = c.soft, fontSize = 13.sp, modifier = Modifier.weight(1f)); Text(v, color = c.ink, fontSize = 13.sp) } }
    }
}

@Composable
fun Batteries(r: Readings, seen: Set<Field>) {
    val c = look(); val all = batteries(r, seen)
    Column {
        Text("Batteries", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Text(all.joinToString(" \u00B7 ") { (name, low) -> "$name ${if (low == null) "-" else if (low) "low" else "OK"}" }.replaceFirstChar(Char::uppercase).ifEmpty { "None reported" }, color = c.soft, fontSize = 13.sp)
    }
}
