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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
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
/** Hours are the clock's: where that is 30 or 45 minutes off, so are they. This many seconds are added before a time is cut into hours. */
private val past: Int get() = Math.floorMod(zone.rules.getOffset(java.time.Instant.now()).totalSeconds, 3600)
/** The number of the clock hour that [t] is in, and when an hour begins; [HOURS] is the same number in SQL. */
internal fun hourAt(t: Long): Long = Math.floorDiv(t + past, 3600L)
internal fun hourStart(hour: Long): Long = hour * 3600 - past
internal val HOURS: String get() = "(t + $past) / 3600"
private val hour = DateTimeFormatter.ofPattern("h a"); private val clock = DateTimeFormatter.ofPattern("h:mm a"); private val clock24 = DateTimeFormatter.ofPattern("HH:mm")
/** A full hour: "3 PM" or "15:00". */
fun hourName(t: Long): String = Instant.ofEpochSecond(t).atZone(zone).format(if (Units.day24) clock24 else hour)
fun hourOf(h: Int): String = java.time.LocalTime.of(h, 0).format(if (Units.day24) clock24 else hour)
/** "3:05 PM" or "15:05". */
fun clockTime(t: Long): String = Instant.ofEpochSecond(t).atZone(zone).format(if (Units.day24) clock24 else clock)
/** Rounded from the number as it is written, halves up: 6.35 is kept as 6.3499999, and still is 6.4. */
fun num(v: Float, dec: Int): String = if (v.isNaN()) "-" else (if (v.isInfinite()) "$v" else java.math.BigDecimal(v.toString()).setScale(dec, java.math.RoundingMode.HALF_UP).toPlainString()).let { if (it.toFloat() == 0f) it.removePrefix("-") else it }
fun compass(d: Float): String = if (d.isNaN()) "-" else listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")[(d / 22.5f).roundToInt() % 16]

class Look(val page: Color, val card: Color, val ink: Color, val soft: Color, val grid: Color, val s1: Color, val s2: Color, val s3: Color, val mute: Color)
// light: the blue is also the color of links, so it keeps 4.5 to 1 on the page; the lines keep 3 to 1 on a card
internal val lightLook = Look(Color(0xFFF3F3F3), Color.White, Color(0xFF191919), Color(0xFF666666), Color(0xFFE3E3E3), Color(0xFF1D6ECA), Color(0xFFF25D11), Color(0xFF00A080), Color(0xFFC9CDD1))
private val darkLook = Look(Color.Black, Color(0xFF191919), Color(0xFFEFEFEF), Color(0xFF9C9C9C), Color(0xFF333333), Color(0xFF338CED), Color(0xFFE76624), Color(0xFF00A888), Color(0xFF55595D))
// OLED: every surface truly black, so those pixels are off; cards are told apart by their outline
private val oledLook = Look(Color.Black, Color.Black, Color(0xFFD6D6D6), Color(0xFF8E8E8E), Color(0xFF2A2A2A), Color(0xFF338CED), Color(0xFFE76624), Color(0xFF00A888), Color(0xFF44484B))

/** What is usual, behind the lines of a graph: [far] reaches the records, and [usual] is what most days keep to, drawn over it or alone. Veils, so that the grid shows through; strong enough to see on every theme. */
private val Look.dark get() = ink.red > 0.5f
val Look.far get() = if (dark) Color.White.copy(alpha = 0.15f) else Color.Black.copy(alpha = 0.08f)
val Look.usual get() = if (dark) Color.White.copy(alpha = 0.21f) else Color.Black.copy(alpha = 0.15f)
/** The same as they come out on a card, for the legend. */
val Look.farKey get() = far.compositeOver(card); val Look.usualKey get() = usual.compositeOver(farKey)

/** The theme setting and its choices; "auto" follows the device. */
val themes = listOf("auto" to followName, "light" to "Light gray", "dark" to "Dark", "oled" to "OLED black")
var themeChoice by mutableStateOf("auto")
@Composable fun isDark(): Boolean = themeChoice == "dark" || themeChoice == "oled" || (themeChoice == "auto" && isSystemInDarkTheme())
@Composable fun look(): Look = when { !isDark() -> lightLook; themeChoice == "oled" -> oledLook; else -> darkLook }

enum class Mark { LINE, BAR, DOT }
/** [need] is the sensor it comes from. An [extra] one is not named where it has no values. From [loose] on it is a guess, drawn as dots. The newest value of a [noted] one is in the note beside the title, so the legend only writes one for a picked time. */
class Series(val label: String, val color: (Look) -> Color, val mark: Mark = Mark.LINE, val need: Field, val extra: Boolean = false, val loose: Long? = null, val noted: Boolean = false, val get: (Readings) -> FloatArray)

/** One chart; the charts themselves are in Sensors.kt. [show] is what its values are, [unit] what is written beside the title. [words] names the values 0, 1, 2 of a sensor that reports a state. [from] and [to] fix the scale's ends; [least] is the smallest top or span, so a flat line does not fill the panel with noise. */
class Panel(val id: String, val title: String, val show: Show, val unit: String, val dec: Int, val series: List<Series>, val tiles: List<String>, val from: Float?, val to: Float?, val least: Float,
            val direction: Boolean, val hideWhenEmpty: Boolean, val words: List<String>?, val note: (Readings) -> String?,
            /** The usual range on a date, drawn behind the lines. */
            val band: ((LocalDate) -> Pair<Float, Float>)? = null,
            /** Lines across, each where something worse begins. */
            val limits: List<Limit> = emptyList()) {
    /** The [limits] that are on a graph of this [scale]. It is never made taller for them: clean air would be a flat line at its foot. */
    fun reached(scale: Scale) = limits.filter { it.at > scale.lo && it.at <= scale.hi }
    /** The same with only the series of these names. */
    fun only(names: List<String>) = if (series.all { it.label in names }) this else Panel(id, title, show, unit, dec, series.filter { it.label in names }, tiles, from, to, least, direction, hideWhenEmpty, words, note, band, limits)
    fun name(l: Limit) = "${l.name} ${show.n(l.at, l.dec).removeSuffix(".0")}"
    val indoor get() = series.all { Places.indoors(it.need) }
    fun text(v: Float) = if (direction) compass(v) else if (words != null) words.getOrNull(v.roundToInt0()) ?: num(v, 0) else show.n(v, dec)
    private fun Float.roundToInt0() = if (isNaN()) -1 else roundToInt()
}

/** Where values begin to be called something: [name] is that with "over", "from" or the like, and is written before the number [at], which is as stored. Only limits somebody official has published belong here. */
class Limit(val at: Float, val name: String, val tone: Tone, val dec: Int = 0)
/** Water freezes at this, °F. */
val freezing = listOf(Limit(32f, "Freezing at", Tone.COLD))
/** What it feels like, °F: where the National Weather Service's wind chill chart begins to warn of frostbite, and the steps of its heat index, which is for the shade. Its advisories are not here: each office sets its own. */
val feelsLimits = listOf(Limit(-19f, "Frostbite in 30 min at", Tone.COLD), Limit(80f, "Caution from", Tone.NOTE), Limit(90f, "Extreme caution from", Tone.WARN), Limit(103f, "Danger from", Tone.BAD), Limit(125f, "Extreme danger from", Tone.WORST))
/** Whether it feels cold or hot enough in [r] for a graph of its own: from the frostbite line down or the second heat step up. Other days it would only repeat the line on the temperature graph; the first step, 80, is any summer day. */
fun feelsCounts(r: Readings) = r.frostbite != null || r.feels10.any { it <= -19f || it >= 90f }
/** The graphs of [all] that say something about [r]. The picker offers the rest as well. */
fun telling(all: List<Panel>, r: Readings) = all.filter { it.id != "feels" || feelsCounts(r) }
/** The steps of the UV index, by the World Health Organization and EPA. */
val uvLimits = listOf(Limit(3f, "Moderate from", Tone.NOTE), Limit(6f, "High from", Tone.WARN), Limit(8f, "Very high from", Tone.BAD), Limit(11f, "Extreme from", Tone.WORST))
/** A gust of 50 knots makes a thunderstorm a severe one (National Weather Service), mph. */
val gustLimits = listOf(Limit(58f, "Severe from", Tone.BAD))
/** Lightning can strike 10 miles from its storm (National Weather Service). */
val strikeLimits = listOf(Limit(10f, "Can strike here within", Tone.BAD))
/** EPA's advice against mold indoors, percent. */
val dampLimits = listOf(Limit(60f, "Mold risk over", Tone.NOTE))
/** Carbon dioxide indoors, ppm. 1000: Health Canada's limit for the mean of a day, and where the German Environment Agency says to air the room; 2000: what that agency calls unacceptable; 5000: the US limit for a working day. */
val carbonLimits = listOf(Limit(1000f, "Caution over", Tone.NOTE), Limit(2000f, "Unacceptable over", Tone.WARN), Limit(5000f, "Workplace limit", Tone.BAD))
/** The steps of the US air quality index as micrograms per cubic meter, in the words of the front card (Conditions.kt). For PM2.5 they are EPA's since May 2024; before, "moderate" began over 12 and the last step was 150.4.
 *  EPA means them for the mean of 24 hours, so a short peak over one is not yet a day like that. */
val dustLimits = steps(9f, 35.4f, 55.4f, 125.4f)
val coarseLimits = steps(54f, 154f, 254f, 354f)
private fun steps(vararg over: Float) = listOf("Moderate" to Tone.NOTE, "Sensitive" to Tone.WARN, "Unhealthy" to Tone.BAD, "Very bad" to Tone.WORST).mapIndexed { i, (word, tone) -> Limit(over[i], "$word over", tone, 1) }

fun slotColor(slot: Int): (Look) -> Color = { when (slot) { 1 -> it.s1; 2 -> it.s2; 3 -> it.s3; else -> it.mute } }

fun Panel.empty(r: Readings) = series.all { q -> val v = q.get(r); var i = 0; while (i < v.size && v[i].isNaN()) i++; i == v.size }

/** One titled chart. [cursor] is the time picked on any panel, shared by all of them. */
@Composable
fun PanelView(whole: Panel, r: Readings, cursor: MutableState<Long?>, modifier: Modifier = Modifier) {
    val c = look(); val hide = hidden(whole.id); val names = whole.series.map { it.label }; val shot = LocalShot.current; SideEffect { shot?.name = whole.title }
    val left = names.filter { it !in hide }.ifEmpty { names }; val p = remember(whole, left) { whole.only(left) }
    Column(modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {          // a note that does not fit beside the title goes under it
            Row(Modifier.align(Alignment.Bottom).padding(end = 10.dp), verticalAlignment = Alignment.Bottom) {
                Text(p.title, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f, false))
                if (p.unit.isNotEmpty()) Text("  ${p.unit}", color = c.soft, fontSize = 12.sp)
            }
            remember(p, r) { p.note(r) }?.let { Text(it, color = c.soft, fontSize = 12.sp, modifier = Modifier.align(Alignment.Bottom)) }
        }
        if (whole.empty(r)) { Text("No readings from this sensor", color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp)); return@Column }
        val vals = remember(p, r) { p.series.map { it.get(r) } }
        val band = remember(p, r) { p.band?.let { usual(r, it) } }; val times = tallness(p.id); val tall = times.floatValue; val close = tall > 1f; val marks = marksFor(tall); val scale = remember(p, r, close, marks) { if (close) p.close(vals, marks) else scaleFor(p, vals, band) }; val near = p.reached(scale); val limits = near.filter { it.name !in hide }.map { it to it.tone.ink() }; val all = remember(whole, r) { whole.series.map { it.get(r) } }
        val at = cursor.value
        val i = if (at == null || at < r.from || at > r.to) -1 else nearest(r.t, at)
        FlowRow(Modifier.padding(top = 2.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            whole.series.forEachIndexed { k, q ->
                if (q.extra && all[k].all { it.isNaN() }) return@forEachIndexed
                val v = if (i >= 0) all[k][i] else if (q.label == "Gust" && usualStep(r.t) >= Airport.STEP) all[k].lastOrNull() ?: Float.NaN else all[k].lastOrNull { !it.isNaN() } ?: Float.NaN          // an airport names a gust only when there is one
                Legend(hide, q.label, names) { Row(verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.size(8.dp)) { drawCircle(q.color(c)) }
                    Text(" ${q.label} ", color = c.soft, fontSize = 12.sp)
                    if (!q.noted || i >= 0) Text(p.text(v), color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                } }
            }
            near.forEach { l -> val col = l.tone.ink(); Legend(hide, l.name, names + near.map { it.name }) { Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(14.dp, 8.dp)) { limitLine(col, 0f, size.width, size.height / 2) }
                Text(" " + p.name(l), color = c.soft, fontSize = 12.sp) } } }
        }
        Plot(p, r, vals, band, scale, limits, i, c, USUAL * tall) { cursor.value = it }
        if (shot?.taking == true) Text(stretchOf(r.from, r.to), color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        Grip(times, USUAL)
    }
}

fun nearest(t: LongArray, at: Long): Int {
    if (t.isEmpty()) return -1
    val j = t.binarySearch(at).let { if (it >= 0) it else -it - 1 }
    if (j <= 0) return 0
    if (j >= t.size) return t.size - 1
    return if (at - t[j - 1] <= t[j] - at) j - 1 else j
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.limitLine(col: Color, a: Float, b: Float, y: Float) =
    drawLine(col, Offset(a, y), Offset(b, y), 1.5.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 2.dp.toPx())))

/** The scale a graph of [vals] is drawn on. */
internal fun scaleFor(p: Panel, vals: List<FloatArray>, band: List<Triple<Long, Float, Float>>? = null): Scale {
    if (p.direction) return Scale(listOf(0f, 90f, 180f, 270f, 360f))
    if (p.words != null) return Scale(p.words.indices.map { it.toFloat() })
    if (p.from != null && p.to != null) return if (p.to == 100f) Scale(listOf(0f, 50f, 100f)) else fitted(p.from, p.to, p.show, true)
    return scaleOf(vals + listOfNotNull(band?.flatMap { listOf(it.second, it.third) }?.toFloatArray()), p.least, p.from, p.show) ?: Scale(listOf(0f, 1f))
}

/** The scale of a graph that is stretched: around the values alone, so that small changes show. Bars still begin at zero, and directions and states keep theirs. */
internal fun Panel.close(vals: List<FloatArray>, marks: Int): Scale = if (direction || words != null) scaleFor(this, vals)
    else if (series.any { it.mark == Mark.BAR }) scaleOf(vals, least, from, show, marks) ?: scaleFor(this, vals)
    else closeScale(vals, if (from != null && to != null) (to - from) / 20 else least / 4, from, to, show, marks) ?: scaleFor(this, vals)
/** How tall a graph is until it is stretched. */
private val USUAL = 128.dp

@Composable
private fun Plot(p: Panel, r: Readings, vals: List<FloatArray>, band: List<Triple<Long, Float, Float>>?, scale: Scale, limits: List<Pair<Limit, Color>>, at: Int, c: Look, height: androidx.compose.ui.unit.Dp, pick: (Long?) -> Unit) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = 11.sp, color = c.soft)
    val hours = remember(r.from, r.to) { axis(r.from, r.to) }
    val left = Beside; val room = with(LocalDensity.current) { left.toPx() }; var width by remember { mutableIntStateOf(1) }
    Canvas(
        Modifier.fillMaxWidth().height(height).pointed(r) { x -> pick(x?.let { timeAt(r, it, room, width.toFloat()) }) }.onSizeChanged { width = it.width }
            .pointerInput(r) { val l = left.toPx(); detectTapGestures { pick(timeAt(r, it.x, l, size.width.toFloat())) } }
            .pointerInput(r) { val l = left.toPx(); detectHorizontalDragGestures { e, _ -> e.consume(); pick(timeAt(r, e.position.x, l, size.width.toFloat())) } }
    ) {
        val l = left.toPx(); val w = size.width - l; val top = Above.toPx(); val h = size.height - top - Under.toPx()
        val lo = scale.lo; val span = (r.to - r.from).toFloat()
        fun x(t: Long) = l + w * (t - r.from) / span
        fun y(v: Float) = top + h * (1 - scale.up(v))
        band?.let { all -> val path = Path(); all.forEachIndexed { i, (t, _, b) -> if (i == 0) path.moveTo(x(t), y(b)) else path.lineTo(x(t), y(b)) }; all.asReversed().forEach { (t, a, _) -> path.lineTo(x(t), y(a)) }; path.close(); clipRect(l, top, size.width, top + h) { drawPath(path, c.usual) } }
        levels(measurer, style, c.grid, scale.marks, l, ::y) { v -> if (p.direction) compass(v % 360f) else if (p.words != null) p.text(v) else scale.say(v) }
        times(measurer, style, c.grid, hours, l, top, top + h, ::x)
        limits.forEach { (q, col) -> limitLine(col, l, size.width, y(q.at)) }
        // the first series named is the main one, so lines are drawn last to first
        p.series.indices.sortedWith(compareBy({ p.series[it].mark != Mark.BAR }, { -it })).forEach { k ->
            val q = p.series[k]; val v = vals[k]; val col = q.color(c)
            when (q.mark) {
                Mark.BAR -> { val bw = max(1f, w * (if (r.raw == null) 300f else 3600f) / span * 0.7f); val top1 = if (v.size > 2 * w) highest(v, w.toInt()) { ((x(r.t[it]) - l)).toInt() } else null
                    for (i in v.indices) if (v[i] > lo && (top1 == null || top1[(x(r.t[i]) - l).toInt().coerceIn(0, top1.size - 1)] == i)) drawRect(col, Offset(x(r.t[i]) - bw / 2, y(v[i])), Size(bw, y(lo) - y(v[i]))) }
                Mark.DOT -> for (i in v.indices step (v.size / 2500 + 1).let { if (p.direction) it else 1 }) if (!v[i].isNaN()) drawCircle(col, (if (p.direction) 1.5.dp else 4.dp).toPx(), Offset(x(r.t[i]), y(v[i])))
                Mark.LINE -> if (q.loose != null && q.loose < r.to) { val from = r.t.indexOfFirst { it >= q.loose }.let { if (it < 0) v.size else it }
                    drawPath(linePath(r.t, FloatArray(v.size) { if (it <= from) v[it] else Float.NaN }, ::x, ::y, r.gap), col, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
                    drawPath(linePath(r.t, FloatArray(v.size) { if (it >= from) v[it] else Float.NaN }, ::x, ::y, r.gap), col, style = Stroke(2.5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(0.1f, 5.dp.toPx())))) }
                else drawPath(if (v.size > 3 * w) densePath(r.t, v, r.gap, ::x, ::y) else linePath(r.t, v, ::x, ::y, r.gap), col, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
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

/** The usual time between readings, in seconds: 300, or 1800 where Ambient keeps one every half hour. */
fun usualStep(t: LongArray): Long = if (t.size < 3) 300 else LongArray(t.size - 1) { t[it + 1] - t[it] }.also { it.sort() }[(t.size - 1) / 2]

/** A line that breaks where readings are missing for more than [gap] seconds, or twice the usual time between them if that is longer. A reading with a hole on both sides is a short dash. */
fun linePath(t: LongArray, v: FloatArray, x: (Long) -> Float, y: (Float) -> Float, gap: Long = 1200) = Path().also { p ->
    val most = maxOf(gap, usualStep(t) * 9 / 4); var prev = -1; var alone = false
    fun dash() { if (alone) p.lineTo(x(t[prev]) + 2f, y(v[prev])) }
    for (i in v.indices) {
        if (v[i].isNaN()) continue
        if (prev < 0 || t[i] - t[prev] > most) { dash(); p.moveTo(x(t[i]), y(v[i])); alone = true } else { p.lineTo(x(t[i]), y(v[i])); alone = false }
        prev = i
    }
    dash()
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
