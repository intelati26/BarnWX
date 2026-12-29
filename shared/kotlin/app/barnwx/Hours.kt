package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import java.time.format.TextStyle as Names3
import java.util.Locale
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What the hours of the station's own record say, after charts of IEM's Autoplot (169, 35, 79, 20, 146 and 93; Air.kt has more). A clock hour counts once, as the mean of its readings,
 * so stations that report every 5 minutes, half hour or hour are counted alike.
 */
object Hours {
    private fun local(t: Long) = Instant.ofEpochSecond(t).atZone(zone)

    /** A rise or fall: from [from] to [to], which was read at [t]. */
    class Change(val t: Long, val from: Float, val to: Float) { val by get() = to - from }
    /** The largest rise and the largest fall ending in each day, between two readings [hours] apart (10 minutes more or less), the largest first and no two about the same event. */
    class Changes(val rises: List<Change>, val falls: List<Change>, /** Every change, one for each clock hour, sorted. */ val all: FloatArray) { fun of(month: Int?) = if (month == null) this else Changes(rises.filter { local(it.t).monthValue == month }, falls.filter { local(it.t).monthValue == month }, all) }
    fun changes(db: Sql, hours: Int, of: Sense = Sense.all(setOf(Field.TEMP))[0]): Changes {
        val back = hours * 3600L; val up = HashMap<LocalDate, Change>(); val down = HashMap<LocalDate, Change>()
        val t = ArrayDeque<Long>(); val v = ArrayDeque<Float>(); var day = LocalDate.MIN; var until = Long.MIN_VALUE; val every = ArrayList<Float>(); var hour = Long.MIN_VALUE
        of.each(db, Long.MIN_VALUE) { now, x -> if (x.isNaN()) return@each; t += now; v += x
            while (t.size > 1 && abs(t[1] - (now - back)) <= abs(t[0] - (now - back))) { t.removeFirst(); v.removeFirst() }
            if (abs(t[0] - (now - back)) > 600) return@each
            if (now >= until) { day = Daily.dayOf(now, zone); until = day.plusDays(1).atStartOfDay(zone).toEpochSecond() }
            val c = Change(now, v[0], x); if (hourAt(now) != hour) { hour = hourAt(now); every += c.by }; if (c.by > 0 && c.by > (up[day]?.by ?: 0f)) up[day] = c; if (c.by < 0 && c.by < (down[day]?.by ?: 0f)) down[day] = c }
        fun apart(all: Collection<Change>): List<Change> { val out = ArrayList<Change>(); val taken = java.util.TreeSet<Long>()
            for (c in all.sortedByDescending { abs(it.by) }) { val a = taken.floor(c.t); val b = taken.ceiling(c.t); if ((a == null || c.t - a >= back) && (b == null || b - c.t >= back)) { out += c; taken += c.t } }; return out }
        return Changes(apart(up.values), apart(down.values), every.toFloatArray().also { it.sort() })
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
    class Wet(val month: FloatArray, val day: FloatArray, val wet: Int, val all: Int, /** The same share for each step of temperature, from [from] in the unit shown. */ val temp: FloatArray, val from: Float, val step: Float)
    fun wet(db: Sql, off: List<ClosedRange<LocalDate>>): Wet {
        val m = IntArray(12); val mWet = IntArray(12); val d = IntArray(24); val dWet = IntArray(24)
        var hour = Long.MIN_VALUE; var rain = 0f; val counter = Daily.Counter(zone); var at = Long.MIN_VALUE / 2; var use = true; var day: LocalDate? = null; var warm = 0.0; var warms = 0
        val low = if (Units.celsius) -75f else -100f; val step = if (Units.celsius) 2.5f else 5f; val w = IntArray(60); val wWet = IntArray(60)
        fun close() { if (hour == Long.MIN_VALUE || !use) return; val z = local(hourStart(hour)); m[z.monthValue - 1]++; d[z.hour]++; val k = if (warms == 0) -1 else floor((Show.TEMP.to((warm / warms).toFloat()) - low) / step).toInt(); if (k in 0 until 60) w[k]++; if (rain >= 0.0095f) { mWet[z.monthValue - 1]++; dWet[z.hour]++; if (k in 0 until 60) wWet[k]++ } }
        db.query("SELECT t, rday, temp FROM obs WHERE rday IS NOT NULL ORDER BY t") { r -> while (r.next()) {
            val t = r.getLong(0); val x = r.getInt(1) / Field.RDAY.scale
            val up = counter.next(x.toDouble(), t).toFloat(); val by = if (t - at > 7200) 0f else up; val now = hourAt(t)          // after an outage nobody knows which hours it fell in
            val ends = t == hourStart(now) && hour == now - 1; if (ends) rain += by          // what fell up to 5:00 is the 4 o'clock hour's
            if (now != hour) { close(); hour = now; rain = 0f; warm = 0.0; warms = 0; val z = local(t).toLocalDate(); if (z != day) { day = z; use = off.none { z in it } } }
            if (!ends) rain += by
            if (!r.isNull(2)) { warm += r.getInt(2) / Field.TEMP.scale.toDouble(); warms++ }; at = t } }
        close(); val on = w.indices.filter { w[it] >= 20 }; val i0 = on.firstOrNull() ?: 0
        return Wet(FloatArray(12) { if (m[it] < 240) Float.NaN else mWet[it] * LocalDate.of(2027, it + 1, 1).lengthOfMonth() * 24f / m[it] }, FloatArray(24) { if (d[it] < 10) Float.NaN else 100f * dWet[it] / d[it] }, mWet.sum(), m.sum(), FloatArray(if (on.isEmpty()) 0 else on.last() - i0 + 1) { if (w[i0 + it] < 20) Float.NaN else 100f * wWet[i0 + it] / w[i0 + it] }, low + i0 * step, step)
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
        db.query("SELECT $HOURS, AVG(temp), AVG(rh), AVG(wind) FROM obs WHERE temp IS NOT NULL GROUP BY $HOURS ORDER BY $HOURS") { r -> while (r.next()) {
            val h = r.getLong(0); val z = local(hourStart(h)); if (months.isNotEmpty() && z.monthValue !in months || hours != null && z.hour !in hours) continue
            val f = feelsLike(r.getFloat(1) / Field.TEMP.scale, if (r.isNull(2)) Float.NaN else r.getFloat(2) / Field.RH.scale, if (r.isNull(3)) 0f else r.getFloat(3) / Field.WIND.scale)
            n++; val k = floor((Show.TEMP.to(f) - low) / step).toInt(); if (k in 0 until 60) c[k]++
            hot.forEachIndexed { i, l -> if (f >= l) a[i].add(h, z.toLocalDate()) }; cold.forEachIndexed { i, l -> if (f <= l) b[i].add(h, z.toLocalDate()) } } }
        fun made(l: List<Float>, x: List<Count>) = l.zip(x).filter { it.second.got > 0 }.map { (q, w) -> Past(q, w.got, w.days.size, w.best) }
        val on = c.indices.filter { c[it] > 0 }; if (on.isEmpty()) return Feel(0f, step, IntArray(0), emptyList(), emptyList(), 0)
        return Feel(low + on.first() * step, step, c.copyOfRange(on.first(), on.last() + 1), made(hot, a), made(cold, b), n)
    }
}

internal fun monthName(m: Int, how: Names3 = Names3.FULL) = java.time.Month.of(m + 1).getDisplayName(how, Locale.US)
internal val twelve = (0 until 12).map { it to monthName(it, Names3.SHORT) }
internal val quarters get() = (0 until 24 step 3).map { it to hourOf(it) }
internal fun count(n: Int) = "%,d".format(Locale.US, n)

private val gaps = listOf(1, 3, 6, 12, 24); internal val wholeDate = DateTimeFormatter.ofPattern("d MMM yyyy")

/** The largest rises and falls of a reading over a number of hours, and how common each size of change is. */
@Composable
internal fun RiseAndFall(h: Home, go: (LocalDate) -> Unit) {
    val c = look(); var hours by remember { mutableIntStateOf(6) }; val all = remember(h, Units.celsius) { Sense.all(h.seen).filter { it.moves } }; var key by remember { mutableStateOf("temp") }; val a = all.firstOrNull { it.key == key } ?: all.firstOrNull() ?: return None("No sensor for this"); var adding by remember { mutableStateOf(false) }; val at = remember { mutableStateOf<Int?>(null) }
    Card { Scroller { all.forEach { Choice(it.name, it.key == a.key) { key = it.key } } }; Scroller { gaps.forEach { n -> Choice(if (n == 1) "1 hour" else "$n hours", n == hours) { hours = n } } } }
    val r = figured(h, hours, a.key) { Hours.changes(h.db.sql, hours, a) }; if (r == null) { Card { Wait() }; return }
    if (r.rises.isEmpty() && r.falls.isEmpty()) return None("No two readings that far apart yet")
    val m = at.value; val span = if (hours == 1) "1 hour" else "$hours hours"
    val up = remember(r) { (1..12).map { r.of(it).rises.firstOrNull()?.by ?: Float.NaN } }; val down = remember(r) { (1..12).map { r.of(it).falls.firstOrNull()?.by ?: Float.NaN } }
    Card {
        Head("Largest change in $span", if (m == null) "by month" else monthName(m))
        if (m != null) Marks { Tag(c.s2, "Rise", a.off(up[m])); Tag(c.s1, "Fall", a.off(down[m])) } else Marks { Tag(c.s2, "Rise"); Tag(c.s1, "Fall") }
        Frame(12, listOf(0f) + up + down, twelve, at, a.mark, show = a.gap) { x, y, w ->
            for (k in 0 until 12) { if (!up[k].isNaN()) drawRect(c.s2, Offset(x(k) - w * 0.3f, y(up[k])), Size(w * 0.6f, y(0f) - y(up[k]))); if (!down[k].isNaN()) drawRect(c.s1, Offset(x(k) - w * 0.3f, y(0f)), Size(w * 0.6f, y(down[k]) - y(0f))) }
            drawLine(c.ink, Offset(x(0) - w / 2, y(0f)), Offset(size.width, y(0f)), 1.dp.toPx()) }
        Small("Tap a month for its own list below." + if (m != null) " The lists are of ${monthName(m)} now." else "")
    }
    if (r.all.size >= 100) Card {
        val step = if (a.show == Show.TEMP) (if (Units.celsius) 1f else 2f) else if (a.show == Show.PRESS && Units.mercury) 0.03f else a.step
        fun bin(v: Float) = (a.gap.to(v) / step).roundToInt()
        val lo = bin(quantile(r.all, 0.001f)); val n = bin(quantile(r.all, 0.999f)) - lo + 1; val zero = -lo
        val share = remember(r, step) { FloatArray(n).also { s -> r.all.forEach { val k = bin(it) - lo; if (k in 0 until n) s[k] += 100f / r.all.size } } }; val mark = remember(r) { mutableStateOf<Int?>(null) }; val i = (mark.value ?: zero).coerceIn(0, n - 1)
        fun e(k: Int) = off((k + lo) * step, if (step < 1) 2 else 0) + a.mark
        Head("How common each change is", "about ${e(i)}: ${num(share[i], 1)}%")
        Frame(n, listOf(0f) + share.toList(), (0 until n).filter { (it + lo) % max(1, n / 8) == 0 }.map { it to off((it + lo) * step, if (step < 1) 2 else 0) + a.mark }, mark, "%", true, 180) { x, y, w -> share.forEachIndexed { k, q -> if (q > 0) drawRect(if (k > zero) c.s2 else if (k < zero) c.s1 else c.mute, Offset(x(k) - w * 0.45f, y(q)), Size(max(1f, w * 0.9f), y(0f) - y(q))) } }
        Small("Eight times in ten the change over $span is between ${a.off(quantile(r.all, 0.1f))} and ${a.off(quantile(r.all, 0.9f))}. The rarest 1 in 1,000 at each end are left off.")
    }
    Card {
        if (adding) WatchEdit(h.db, all, Watch.Rule(0, a.key, Sense.Kind.CHANGE, a.round(abs(r.falls.getOrNull(min(9, r.falls.size - 1))?.by ?: a.gap.back(a.step * 10)), 0, true), hours), h.last) { adding = false }
        else Text("Alert me when it changes like this", color = c.s1, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.fillMaxWidth().clickable { adding = true }.padding(vertical = 6.dp))
        val n = Watch.rules.count { it.sense == a.key && it.kind >= Sense.Kind.RISE }; if (n > 0 && !adding) Small("${if (n == 1) "1 alert" else "$n alerts"} of this kind. They are listed in Settings.")
    }
    val some = r.of(m?.plus(1)); for ((title, list) in listOf("Rises" to some.rises, "Falls" to some.falls)) if (list.isNotEmpty()) Card {
        Head(title, "in $span" + if (m == null) "" else ", ${monthName(m)}")
        list.take(5).forEach { q -> val d = Daily.dayOf(q.t, zone); Cells(a.off(q.by), "${a.show.n(q.from, a.dec)} to ${a.say(q.to)}", d.format(wholeDate)) { go(d) } }
        Small("The day is the one it ended on. Tap one to open that day.")
    }
}

/** Dew point by wind direction, on a compass: how long a wedge is says how often the wind comes from there, its color how humid it is then. */
@Composable
internal fun MoistWind(h: Home, months: Set<Int>, hours: IntRange?) {
    val c = look(); val r = figured(h, months, hours) { Hours.moist(h.db.sql, months, hours) }; if (r == null) { Wait(); return }
    val on = (0 until 16).filter { !r.mid[it].isNaN() }; if (on.isEmpty()) { Small("Not enough wind readings then"); return }
    var at by remember(r) { mutableStateOf<Int?>(null) }; val wet = on.maxBy { r.mid[it] }; val dry = on.minBy { r.mid[it] }; val i = at ?: wet; val names = (0 until 16).map { compass(it * 22.5f) }; val ms = rememberTextMeasurer()
    val lo = r.mid[dry]; val hi = r.mid[wet]; fun shade(p: Float) = if (p < 0.5f) lerp(c.s2, c.mute, p * 2) else lerp(c.mute, c.s1, p * 2 - 1)
    fun of(v: Float) = shade(if (hi - lo < 0.5f) 0.5f else (v - lo) / (hi - lo))
    Head((if (at == null) "Most humid from the " else "From the ") + names[i], "${num(r.share[i], 1)}% of the wind")
    Marks { Tag(if (r.mid[i].isNaN()) c.grid else of(r.mid[i]), "Usual dew point", if (r.mid[i].isNaN()) "too rare" else Show.TEMP(r.mid[i]), true); if (!r.mid[i].isNaN()) Text("mostly ${Show.TEMP.n(r.low[i])} to ${Show.TEMP(r.high[i])}", color = c.soft, fontSize = 12.sp) }
    val rings = fitted(0f, r.share.max(), true)
    Canvas(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(330.dp).pointerInput(r) { detectTapGestures { o -> at = direction(o, size.width, size.height) } }) {
        val mid = Offset(size.width / 2, size.height / 2); val hole = 24.dp.toPx(); val far = size.minDimension / 2 - 32.dp.toPx(); val px = (far - hole) / rings.hi; val style = TextStyle(fontSize = 10.sp, color = c.soft)
        for (t in rings.marks.drop(1)) drawCircle(c.grid, hole + t * px, mid, style = Stroke(1.dp.toPx()))
        for (d in 0 until 16) { val to = hole + r.share[d] * px; if (r.share[d] > 0) petal(mid, hole, to, d, if (r.mid[d].isNaN()) c.grid else of(r.mid[d]))
            if (d == i) drawArc(c.ink, d * 22.5f - 90 - 9.5f, 19f, false, Offset(mid.x - to - 3.dp.toPx(), mid.y - to - 3.dp.toPx()), Size(2 * to + 6.dp.toPx(), 2 * to + 6.dp.toPx()), style = Stroke(2.dp.toPx())) }
        for (d in 0 until 16 step 2) { val a = ms.measure(names[d], style.copy(color = c.ink)); val b = ms.measure(if (r.mid[d].isNaN()) "-" else Show.TEMP(r.mid[d]), style.copy(color = c.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)); val q = Math.toRadians(d * 22.5); val e = far + 16.dp.toPx(); val x = mid.x + (sin(q) * e).toFloat(); val y = mid.y - (cos(q) * e).toFloat()
            drawText(a, topLeft = Offset(x - a.size.width / 2, y - a.size.height)); drawText(b, topLeft = Offset(x - b.size.width / 2, y - 2.dp.toPx())) }
        for (t in rings.marks.drop(1)) { val s = ms.measure(num(t, 0) + "%", style); val a = Math.toRadians(11.25); val q = hole + t * px; drawText(s, topLeft = Offset(mid.x + (sin(a) * q).toFloat() - s.size.width / 2, mid.y - (cos(a) * q).toFloat() - s.size.height / 2)) }
        if (!r.calm.isNaN()) listOf("calm", Show.TEMP(r.calm)).forEachIndexed { k, s -> val t = ms.measure(s, style.copy(color = c.ink)); drawText(t, topLeft = Offset(mid.x - t.size.width / 2, mid.y + (k - 1) * t.size.height)) }
    }
    PictureLine()
    Row(verticalAlignment = Alignment.CenterVertically) { Text("Driest ${Show.TEMP(lo)}  ", color = c.soft, fontSize = 12.sp); Canvas(Modifier.weight(1f).height(8.dp)) { drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(c.s2, c.mute, c.s1))) }; Text("  ${Show.TEMP(hi)} Most humid", color = c.soft, fontSize = 12.sp) }
    Small("Each wedge points to where the wind comes from. Its length is how often, its color the usual dew point then, also written around the edge${if (r.calm.isNaN()) "" else "; in the middle, that of calm air"}. Driest from the ${names[dry]}. ${count(r.n)} readings with wind. Tap a wedge to read it.")
}
/** Which of 16 directions a tap on a compass of this size is in. */
internal fun direction(o: Offset, width: Int, height: Int) = (((Math.toDegrees(atan2((o.x - width / 2f).toDouble(), (height / 2f - o.y).toDouble())) + 360) % 360) / 22.5).roundToInt() % 16
/** A wedge of a compass from one distance to another. */
internal fun DrawScope.petal(mid: Offset, from: Float, to: Float, d: Int, color: Color) { val p = Path().apply { arcTo(Rect(mid, to), d * 22.5f - 90 - 9.5f, 19f, true); arcTo(Rect(mid, from), d * 22.5f - 90 + 9.5f, -19f, false); close() }; drawPath(p, color) }

/** Hours of rain by month and by the time of day. */
@Composable
internal fun WetHours(h: Home) {
    val c = look(); val off = Gauge.spans; val r = figured(h, off, Units.celsius) { Hours.wet(h.db.sql, off) }; if (r == null) { Card { Wait() }; return }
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
        Head("By the time of day", if (k == null) "" else "${hourOf(k)}: ${if (r.day[k].isNaN()) "-" else num(r.day[k], 1) + "%"}")
        bars(r.day, hour, quarters, "%")(); Small("How often it rains in each hour of the day, all months together. Most often in the hour from ${hourOf(best)}.")
    }
    if (r.temp.size > 2 && r.temp.any { it > 0 }) Card {
        val mark = remember(r) { mutableStateOf<Int?>(null) }; val best = r.temp.indices.filter { !r.temp[it].isNaN() }.maxBy { r.temp[it] }; val k = mark.value ?: best; fun e(q: Int) = num(r.from + q * r.step, 1).removeSuffix(".0")
        val every = r.step * if (r.temp.size > 14) 4 else 2
        Head("By temperature", "${e(k)} to ${e(k + 1)}\u00B0: ${if (r.temp[k].isNaN()) "-" else num(r.temp[k], 1) + "%"}")
        bars(r.temp, mark, r.temp.indices.filter { (r.from + it * r.step).mod(every) == 0f }.map { it to e(it) + "\u00B0" }, "%")()
        Small("How often it rains in the hours of each temperature. Most often at ${e(best)} to ${e(best + 1)}\u00B0. Temperatures with under 20 hours are left out. In frost the gauge counts snow only as it melts.")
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
