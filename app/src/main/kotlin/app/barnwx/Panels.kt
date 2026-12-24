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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.*

/** The phone's time zone, read on each use so a change applies without restarting. */
val zone: ZoneId get() = ZoneId.systemDefault()
private val hour = DateTimeFormatter.ofPattern("h a")
private fun hourName(t: Long) = Instant.ofEpochSecond(t).atZone(zone).format(hour)
private val clock = DateTimeFormatter.ofPattern("h:mm a")
fun clockTime(t: Long): String = Instant.ofEpochSecond(t).atZone(zone).format(clock)
fun num(v: Float, dec: Int): String = if (v.isNaN()) "-" else "%.${dec}f".format(v).let { if (it.toFloat() == 0f) it.removePrefix("-") else it }
fun compass(d: Float): String = if (d.isNaN()) "-" else listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")[(d / 22.5f).roundToInt() % 16]

class Look(val page: Color, val card: Color, val ink: Color, val soft: Color, val grid: Color, val s1: Color, val s2: Color, val s3: Color, val mute: Color)
private val lightLook = Look(Color(0xFFF3F3F3), Color.White, Color(0xFF191919), Color(0xFF666666), Color(0xFFE3E3E3), Color(0xFF257DE0), Color(0xFFF47230), Color(0xFF00B894), Color(0xFFC9CDD1))
private val darkLook = Look(Color.Black, Color(0xFF191919), Color(0xFFEFEFEF), Color(0xFF9C9C9C), Color(0xFF333333), Color(0xFF338CED), Color(0xFFE76624), Color(0xFF00A888), Color(0xFF55595D))
// OLED: every surface truly black, so those pixels are off; cards are told apart by their outline
private val oledLook = Look(Color.Black, Color.Black, Color(0xFFD6D6D6), Color(0xFF8E8E8E), Color(0xFF2A2A2A), Color(0xFF338CED), Color(0xFFE76624), Color(0xFF00A888), Color(0xFF44484B))

/** The theme setting and its choices; "auto" follows the phone. */
val themes = listOf("auto" to "Follow phone", "light" to "Light gray", "dark" to "Dark", "oled" to "OLED black")
var themeChoice by mutableStateOf("auto")
@Composable fun isDark(): Boolean = themeChoice == "dark" || themeChoice == "oled" || (themeChoice == "auto" && isSystemInDarkTheme())
@Composable fun look(): Look = when { !isDark() -> lightLook; themeChoice == "oled" -> oledLook; else -> darkLook }

enum class Mark { LINE, BAR, DOT }
class Series(val label: String, val color: (Look) -> Color, val mark: Mark = Mark.LINE, val get: (Readings) -> FloatArray)

/** One chart. [from] and [to] fix the scale's ends; [least] is the smallest top or span, so a flat line does not fill the panel with noise. */
class Panel(val title: String, val unit: String, val dec: Int, val series: List<Series>, val from: Float? = null, val to: Float? = null, val least: Float = 1f,
            val direction: Boolean = false, val hideWhenEmpty: Boolean = false, val note: (Readings) -> String? = { null })

private fun s(label: String, slot: Int, f: Field, mark: Mark = Mark.LINE) = Series(label, slotColor(slot), mark) { it[f] }
private fun slotColor(slot: Int): (Look) -> Color = { when (slot) { 1 -> it.s1; 2 -> it.s2; 3 -> it.s3; else -> it.mute } }

val panels = listOf(
    Panel("Temperature", "\u00B0F", 1, listOf(s("Temperature", 1, Field.TEMP), Series("Feels like", slotColor(2)) { it.feels10 }, s("Dew point", 3, Field.DEW)), least = 5f),
    Panel("Humidity", "%", 0, listOf(s("Outdoor", 1, Field.RH), s("Porch", 2, Field.RH1), s("Indoor", 3, Field.RHIN)), from = 0f, to = 100f),
    Panel("Wind", "mph", 1, listOf(s("Gust", 0, Field.GUST, Mark.BAR), s("Speed", 1, Field.WIND)), from = 0f, least = 10f),
    Panel("Wind direction", "", 0, listOf(s("10-minute mean", 1, Field.DIR10, Mark.DOT)), from = 0f, to = 360f, direction = true) { r -> r.last(Field.DIR).takeIf { !it.isNaN() }?.let { "last ${compass(it)} (${it.toInt()}\u00B0)" } },
    Panel("Pressure, sea level", "hPa", 1, listOf(s("Relative", 1, Field.PRES)), least = 4f) { r -> r.last(Field.PABS).takeIf { !it.isNaN() }?.let { "absolute ${num(it, 1)} hPa" } },
    Panel("Rain", "in", 2, listOf(s("Rate per hour", 0, Field.RRATE, Mark.BAR), Series("Total", slotColor(1)) { it.rainTotal }), from = 0f, least = 0.2f) { r -> "event ${num(r.last(Field.REVENT), 2)} in" },
    Panel("Solar radiation", "W/m\u00B2", 0, listOf(s("Solar", 1, Field.SOLAR)), from = 0f, least = 100f),
    Panel("UV index", "", 0, listOf(s("UV", 1, Field.UV)), from = 0f, least = 4f),
    Panel("Lightning strikes", "", 0, listOf(Series("Per reading", slotColor(1), Mark.BAR) { it.strikes }), from = 0f, least = 5f) { r ->
        val n = r.strikes.fold(0f) { a, x -> if (x.isNaN()) a else a + x }; if (n == 0f) "none" else "${n.toInt()} in all" },
    Panel("Strike distance", "mi", 1, listOf(Series("Last strike", slotColor(1), Mark.DOT) { it.strikeDist }), from = 0f, to = 25f, hideWhenEmpty = true),
    Panel("Porch temperature", "\u00B0F", 1, listOf(s("Temperature", 1, Field.T1), s("Feels like", 2, Field.FEELS1), s("Dew point", 3, Field.DEW1)), least = 5f),
    Panel("Indoor temperature", "\u00B0F", 1, listOf(s("Temperature", 1, Field.TIN), s("Feels like", 2, Field.FEELSIN), s("Dew point", 3, Field.DEWIN)), least = 5f),
    Panel("Fine particles, PM2.5", "\u00B5g/m\u00B3", 1, listOf(s("Outdoor", 1, Field.PM25), s("Indoor", 2, Field.PM25IN)), from = 0f, least = 10f) { r -> r.last(Field.AQI).takeIf { !it.isNaN() }?.let { "AQI ${it.toInt()}, 24 h mean ${num(r.last(Field.PM25D), 1)}" } },
    Panel("Indoor PM10", "\u00B5g/m\u00B3", 1, listOf(s("PM10", 1, Field.PM10IN)), from = 0f, least = 10f),
    Panel("Indoor CO\u2082", "ppm", 0, listOf(s("CO\u2082", 1, Field.CO2)), least = 200f),
)

fun Panel.empty(r: Readings) = series.all { q -> val v = q.get(r); var i = 0; while (i < v.size && v[i].isNaN()) i++; i == v.size }

/** Round-number ticks covering [lo, hi]: about three steps. */
private fun ticks(lo: Float, hi: Float): List<Float> {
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
            p.note(r)?.let { Text(it, color = c.soft, fontSize = 12.sp) }
        }
        if (p.empty(r)) { Text("No readings from this sensor", color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp)); return@Column }
        val vals = remember(p, r) { p.series.map { it.get(r) } }
        val at = cursor.value
        val i = if (at == null) -1 else nearest(r.t, at)
        Row(Modifier.padding(top = 2.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            p.series.forEachIndexed { k, q ->
                val v = if (i >= 0) vals[k][i] else vals[k].lastOrNull { !it.isNaN() } ?: Float.NaN
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.size(8.dp)) { drawCircle(q.color(c)) }
                    Text(" ${q.label} ", color = c.soft, fontSize = 12.sp)
                    Text(if (p.direction) compass(v) else num(v, p.dec), color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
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
private fun Plot(p: Panel, r: Readings, vals: List<FloatArray>, at: Int, c: Look, pick: (Long) -> Unit) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = 11.sp, color = c.soft)
    val yt = remember(p, r) {
        if (p.direction) return@remember listOf(0f, 90f, 180f, 270f, 360f)
        if (p.from != null && p.to != null) return@remember if (p.to == 100f) listOf(0f, 50f, 100f) else listOf(0f, 10f, 20f, p.to)
        var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
        for (a in vals) for (v in a) if (!v.isNaN()) { if (v < lo) lo = v; if (v > hi) hi = v }
        if (p.from != null) lo = p.from
        if (hi - lo < p.least) { if (p.from == null) { val m = (hi + lo) / 2; lo = m - p.least / 2; hi = m + p.least / 2 } else hi = lo + p.least }
        ticks(lo, hi)
    }
    val hours = remember(r.from, r.to) {        // clean local hours, every 6
        var z = Instant.ofEpochSecond(r.from).atZone(zone).toLocalDate().atStartOfDay()
        generateSequence { z.also { z = z.plusHours(6) }.atZone(zone).toEpochSecond() }.takeWhile { it <= r.to }.filter { it >= r.from }
            .map { it to hourName(it) }.toList()
    }
    val left = 40.dp
    Canvas(
        Modifier.fillMaxWidth().height(128.dp)
            .pointerInput(r) { val l = left.toPx(); detectTapGestures { pick(timeAt(r, it.x, l, size.width.toFloat())) } }
            .pointerInput(r) { val l = left.toPx(); detectHorizontalDragGestures { e, _ -> e.consume(); pick(timeAt(r, e.position.x, l, size.width.toFloat())) } }
    ) {
        val l = left.toPx(); val w = size.width - l; val top = 6.dp.toPx(); val h = size.height - top - 18.dp.toPx()
        val lo = yt.first(); val hi = yt.last(); val span = (r.to - r.from).toFloat()
        fun x(t: Long) = l + w * (t - r.from) / span
        fun y(v: Float) = top + h * (1 - (v - lo) / (hi - lo))
        val dec = if (yt.any { abs(it - it.roundToInt()) > 0.01f }) (if (yt.any { abs(it * 10 - (it * 10).roundToInt()) > 0.01f }) 2 else 1) else 0
        yt.forEach { v ->
            drawLine(c.grid, Offset(l, y(v)), Offset(size.width, y(v)), 1.dp.toPx())
            val m = measurer.measure(if (p.direction) compass(v % 360f) else num(v, dec), style)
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
                Mark.BAR -> { val bw = max(1f, w * 300f / span * 0.7f)
                    for (i in v.indices) if (v[i] > lo) drawRect(col, Offset(x(r.t[i]) - bw / 2, y(v[i])), Size(bw, y(lo) - y(v[i]))) }
                Mark.DOT -> for (i in v.indices) if (!v[i].isNaN()) drawCircle(col, (if (p.direction) 1.5.dp else 4.dp).toPx(), Offset(x(r.t[i]), y(v[i])))
                Mark.LINE -> drawPath(linePath(r.t, v, ::x, ::y), col, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
            }
        }
        if (at >= 0) {
            drawLine(c.ink, Offset(x(r.t[at]), top), Offset(x(r.t[at]), top + h), 1.dp.toPx())
            p.series.indices.reversed().forEach { k -> val q = p.series[k]; val v = vals[k][at]
                if (!v.isNaN() && q.mark != Mark.BAR) { drawCircle(c.card, 6.dp.toPx(), Offset(x(r.t[at]), y(v))); drawCircle(q.color(c), 4.dp.toPx(), Offset(x(r.t[at]), y(v))) } }
        }
    }
}

private fun timeAt(r: Readings, x: Float, left: Float, width: Float): Long = r.from + ((r.to - r.from) * ((x - left) / (width - left)).coerceIn(0f, 1f)).toLong()

/** A line that breaks where readings are missing for more than 20 minutes. */
fun linePath(t: LongArray, v: FloatArray, x: (Long) -> Float, y: (Float) -> Float) = Path().also { p ->
    var prev = 0L
    for (i in v.indices) {
        if (v[i].isNaN()) continue
        if (prev == 0L || t[i] - prev > 1200) p.moveTo(x(t[i]), y(v[i])) else p.lineTo(x(t[i]), y(v[i]))
        prev = t[i]
    }
}

@Composable
fun Batteries(r: Readings) {
    val c = look()
    fun state(f: Field) = r.last(f).let { if (it.isNaN()) "-" else if (it >= 1f) "OK" else "low" }
    Column {
        Text("Batteries", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Text("Outdoor ${state(Field.BOUT)} \u00B7 indoor ${state(Field.BIN)} \u00B7 porch ${state(Field.B1)} \u00B7 PM2.5 ${state(Field.B25)} \u00B7 CO\u2082 ${state(Field.BCO2)}", color = c.soft, fontSize = 13.sp)
        r.last(Field.BLIGHT).takeIf { !it.isNaN() }?.let { Text("Lightning sensor reports ${it.toInt()} (some units report 0 when the battery is fine)", color = c.soft, fontSize = 12.sp) }
    }
}
