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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as Names3
import java.util.Locale
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One date through the years, the months of a climate, and temperature against humidity: after daily_almanac.py, top5_daily_extremes.py, climate_normals.py and BarMatrix.py of StationComparisonScripts. */
object Almanac {
    /** A year's value. */
    class One(val year: Int, val v: Float)
    /** What every year had on this month and day, oldest first. */
    fun date(p: Past, value: Value, on: LocalDate): List<One> {
        val v = p.of(value); val md = on.monthValue * 100 + on.dayOfMonth
        return v.indices.filter { p.on[it] % 10000 == md && !v[it].isNaN() }.map { One(p.on[it] / 10000, v[it]) }
    }
    /** Every year's month up to this day: the average of a temperature, the sum of the others. A year with more than a tenth of the days missing is left out. */
    fun month(p: Past, value: Value, on: LocalDate): List<One> {
        val v = p.of(value); val sum = HashMap<Int, DoubleArray>()
        for (i in v.indices) { val md = p.on[i] % 10000; if (md / 100 != on.monthValue || md % 100 > on.dayOfMonth || v[i].isNaN()) continue; val s = sum.getOrPut(p.on[i] / 10000) { DoubleArray(2) }; s[0] += v[i].toDouble(); s[1]++ }
        return sum.toSortedMap().filter { it.value[1] >= on.dayOfMonth * 0.9 }.map { (y, s) -> One(y, (if (value.temp) s[0] / s[1] else s[0]).toFloat()) }
    }
    /** The last day before [i] at least as high ([up]) or as low; -1 if there is none. */
    fun since(v: FloatArray, i: Int, up: Boolean): Int { var j = i - 1; while (j >= 0 && (v[j].isNaN() || if (up) v[j] < v[i] else v[j] > v[i])) j--; return j }

    /** The usual month: average high and low, and the rain and snow of a whole month. */
    class Month(val high: Float, val low: Float, val rain: Float, val snow: Float, val days: Int)
    /** From 1991-2020 where the record has at least 20 of those years, else from all of it. */
    fun thirty(p: Past) = (0 until p.size).count { p.on[it] / 10000 in 1991..2020 && !p.hi[it].isNaN() } >= 20 * 365
    fun months(p: Past): List<Month> {
        val only = thirty(p); val s = Array(12) { DoubleArray(8) }
        for (i in 0 until p.size) { if (only && p.on[i] / 10000 !in 1991..2020) continue; val m = s[p.on[i] / 100 % 100 - 1]
            listOf(p.hi[i], p.lo[i], p.rain[i], p.snow[i]).forEachIndexed { k, x -> if (!x.isNaN()) { m[2 * k] += x.toDouble(); m[2 * k + 1]++ } } }
        return s.mapIndexed { k, m -> val long = if (k == 1) 28.25 else java.time.Month.of(k + 1).maxLength().toDouble()
            fun mean(j: Int, times: Double = 1.0) = if (m[2 * j + 1] < 15) Float.NaN else (m[2 * j] / m[2 * j + 1] * times).toFloat()
            Month(mean(0), mean(1), mean(2, long), mean(3, long), m[1].toInt()) }
    }

    /** How often each pair of temperature and humidity comes up, in steps of 5 °F or 2.5 °C and 10 percent; [from] and [step] in the unit shown. */
    class Damp(val from: Float, val step: Float, val share: Array<FloatArray>, val n: Int, val temp: Float, val rh: Float) { val warm = FloatArray(share.size) { share[it].sum() }; val wet = FloatArray(10) { k -> share.sumOf { it[k].toDouble() }.toFloat() } }
    fun damp(db: Sql, months: Set<Int>, hours: IntRange?): Damp {
        val c = Array(60) { IntArray(10) }; var n = 0; var a = 0.0; var b = 0.0; var quarter = Long.MIN_VALUE; var ok = false
        val low = if (Units.celsius) -75f else -100f; val step = if (Units.celsius) 2.5f else 5f
        db.query("SELECT t, ${Field.TEMP.col}, ${Field.RH.col} FROM obs WHERE ${Field.TEMP.col} IS NOT NULL AND ${Field.RH.col} IS NOT NULL") { r -> while (r.next()) {
            val t = r.getLong(0); if (t / 900 != quarter) { quarter = t / 900; val z = java.time.Instant.ofEpochSecond(t).atZone(zone); ok = (months.isEmpty() || z.monthValue in months) && (hours == null || z.hour in hours) }
            if (!ok) continue
            val x = r.getInt(1) / Field.TEMP.scale; val h = r.getInt(2) / Field.RH.scale; val k = floor((Show.TEMP.to(x) - low) / step).toInt(); if (k !in 0 until 60 || h !in 0f..100f) continue
            c[k][min(9, (h / 10).toInt())]++; n++; a += x; b += h } }
        val on = c.indices.filter { c[it].any { q -> q > 0 } }; if (on.isEmpty()) return Damp(0f, step, emptyArray(), 0, Float.NaN, Float.NaN)
        return Damp(low + on.first() * step, step, Array(on.last() - on.first() + 1) { k -> FloatArray(10) { 100f * c[on.first() + k][it] / n } }, n, (a / n).toFloat(), (b / n).toFloat())
    }
}

private val dayMonth = DateTimeFormatter.ofPattern("d MMMM"); private val full = DateTimeFormatter.ofPattern("d MMM yyyy")
private fun say(v: Float, a: Value, dec: Int = a.dec) = if (v.isNaN()) "-" else a.show(v, dec)

/** "Warmer than 83 of 92 years", in the words that fit the value. */
private fun rank(v: Float, others: List<Float>, a: Value): String {
    if (others.isEmpty()) return ""
    val less = others.count { it < v }; val more = others.count { it > v }; val n = others.size
    val (up, down) = if (a.temp) "Warmer" to "Colder" else if (a == Value.RAIN) "Wetter" to "Drier" else "More" to "Less"
    return if (less == n) "$up than all $n other years" else if (more == n) "$down than all $n other years" else if (less >= more) "$up than $less of $n other years" else "$down than $more of $n other years"
}

@Composable
internal fun ThisDate(p: Past, mine: Past, a: Value, own: Boolean, name: String) {
    val newest = maxOf(p.date(p.size - 1), mine.date(mine.size - 1)); var back by remember { mutableIntStateOf(0) }; val on = newest.minusDays(back.toLong()); val c = look()
    val at = remember(back, a) { mutableStateOf<Int?>(null) }
    val got = figured(p, mine, a, on) { listOf(Almanac.date(p, a, on), Almanac.month(p, a, on), Almanac.date(mine, a, on), Almanac.month(mine, a, on)) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        for ((s, d) in listOf("\u2039 Month" to 30, "\u2039 Day" to 1)) Text(s, color = c.ink, fontSize = 13.sp, modifier = Modifier.clickable { back += if (d == 1) 1 else (on.toEpochDay() - on.minusMonths(1).toEpochDay()).toInt() }.padding(8.dp))
        Text(on.format(DateTimeFormatter.ofPattern("d MMM yyyy")), color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
        for ((s, d) in listOf("Day \u203A" to 1, "Month \u203A" to 30)) Text(s, color = if (back > 0) c.ink else c.grid, fontSize = 13.sp, modifier = Modifier.clickable(back > 0) { back = max(0, back - if (d == 1) 1 else (on.plusMonths(1).toEpochDay() - on.toEpochDay()).toInt()) }.padding(8.dp))
    }
    if (got == null) { Wait(); return }; val (all, month, me, meMonth) = got
    val md = on.format(dayMonth); val now = all.lastOrNull { it.year == on.year }; val rest = all.filter { it.year != on.year }; val your = if (own) null else me.lastOrNull { it.year == on.year }
    if (all.isEmpty()) { None("No $md in this record has this"); return }
    val avg = rest.map { it.v }.average().toFloat(); val sd = if (rest.size < 10) Float.NaN else sqrt(rest.sumOf { (it.v - avg).toDouble().pow(2) } / (rest.size - 1)).toFloat()
    Card {
        Head("${a.label} on $md, every year", if (all.size == 1) "1 year" else "${all.size} years"); val first = all.first().year; val n = max(all.last().year, on.year) - first + 1; val by = all.associateBy { it.year }
        val y0 = at.value?.plus(first)
        Marks { if (y0 != null) Tag(c.s1, "$y0", say(by[y0]?.v ?: Float.NaN, a), true) else Tag(c.s2, "${on.year}", say(now?.v ?: Float.NaN, a), true); your?.let { Tag(c.s3, "Your station", say(it.v, a), true) }; if (rest.isNotEmpty()) Tag(c.ink, "Average", say(avg, a, if (a.temp) 1 else a.dec)) }
        Frame(n, all.map { it.v } + listOfNotNull(your?.v), (0 until n).filter { (first + it) % (if (n > 60) 20 else if (n > 20) 10 else if (n > 6) 5 else 1) == 0 }.map { it to "${first + it}" }, at, if (a.temp) "\u00B0" else "", !a.temp, 190, a.show) { x, y, w ->
            if (!sd.isNaN() && a.temp) drawRect(c.mute.copy(alpha = 0.35f), Offset(x(0) - w / 2, y(avg + sd)), Size(size.width - x(0) + w / 2, y(avg - sd) - y(avg + sd)))
            if (rest.isNotEmpty()) drawLine(c.ink, Offset(x(0) - w / 2, y(avg)), Offset(size.width, y(avg)), 1.5.dp.toPx())
            if (a.temp) rest.forEach { drawCircle(c.s1, 2.5.dp.toPx(), Offset(x(it.year - first), y(it.v))) } else rest.forEach { if (it.v > 0) drawRect(c.s1, Offset(x(it.year - first) - w * 0.4f, y(it.v)), Size(max(1f, w * 0.8f), y(0f) - y(it.v))) }
            now?.let { drawCircle(c.card, 6.dp.toPx(), Offset(x(it.year - first), y(it.v))); drawCircle(c.s2, 4.5.dp.toPx(), Offset(x(it.year - first), y(it.v))) }
            your?.let { drawCircle(c.card, 5.dp.toPx(), Offset(x(on.year - first), y(it.v))); drawCircle(c.s3, 3.5.dp.toPx(), Offset(x(on.year - first), y(it.v))) }
        }
        if (now != null && rest.size > 1) { val d = now.v - avg
            Text(rank(now.v, rest.map { it.v }, a) + ".", color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 4.dp))
            if (a.temp) Small("${Show.GAP(abs(d), 1)} ${if (d >= 0) "above" else "below"} the average." + if (sd.isNaN()) "" else " The gray band, ${Show.TEMP.n(avg - sd)} to ${Show.TEMP(avg + sd)}, holds about two years in three.")
            else if (a == Value.RAIN || a == Value.SNOW) Small("It ${if (a == Value.RAIN) "rained" else "snowed"} on this date in ${all.count { it.v > 0 }} of ${all.size} years.")
        } else if (now == null) Small("$name has no value for this day${if (own) "" else " yet"}.")
        since(p, a, on)?.let { Small(it + if (own) "." else " at $name.") }
    }
    Card {
        Head("Most and least on $md"); val low = all.sortedWith(compareBy({ it.v }, { -it.year })); val high = all.sortedWith(compareBy({ -it.v }, { -it.year }))
        val wet = !a.temp; Cells("", if (wet) "Most" else "Warmest", if (wet) "" else "Coldest", head = true); val top = if (wet) high.filter { it.v > 0 } else high
        if (top.isEmpty()) Small("None in any year.")
        for (i in 0 until min(5, top.size)) Cells("${i + 1}", "${say(top[i].v, a)}, ${top[i].year}", if (wet) "" else "${say(low[i].v, a)}, ${low[i].year}")
    }
    Card {
        val m = on.month.getDisplayName(Names3.FULL, Locale.US); val mNow = month.lastOrNull { it.year == on.year }; val r = month.filter { it.year != on.year }; val dec = if (a.temp) 1 else a.dec
        Head(if (on.dayOfMonth == 1) "$m 1" else "$m 1 to ${on.dayOfMonth}", if (a.temp) "average ${a.label.lowercase()}" else "total")
        Cells("${on.year}", say(mNow?.v ?: Float.NaN, a, dec)); if (!own) Cells("Your station", say(meMonth.lastOrNull { it.year == on.year }?.v ?: Float.NaN, a, dec))
        if (r.isNotEmpty()) { Cells("Average of ${r.size} other ${if (r.size == 1) "year" else "years"}", say(r.map { it.v }.average().toFloat(), a, dec)); val hi = r.maxBy { it.v }; val lo = r.minBy { it.v }
            Cells("Highest", "${say(hi.v, a, dec)}, ${hi.year}"); Cells("Lowest", "${say(lo.v, a, dec)}, ${lo.year}"); if (mNow != null && r.size > 1) Text(rank(mNow.v, r.map { it.v }, a) + ".", color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
        if (mNow == null) Small("Too many days of this month are missing${if (own) "" else " at $name"}.")
    }
}

/** "The warmest high since 12 Dec 2026", whichever way goes back further; null when neither goes back two weeks. */
internal fun since(p: Past, a: Value, on: LocalDate): String? {
    val i = p.index(on); val v = p.of(a); if (i !in v.indices || v[i].isNaN()) return null
    return listOf(true, false).filter { it || a.temp }.filter { a.temp || v[i] > 0 }.map { up -> val j = Almanac.since(v, i, up); Triple(up, j, if (j < 0) Int.MAX_VALUE else i - j) }.maxByOrNull { it.third }?.takeIf { it.third >= 14 }?.let { (up, j, _) ->
        val what = if (a.temp) "${if (up) "warmest" else "coldest"} ${a.label.lowercase()}" else if (a == Value.RAIN) "wettest day" else if (a == Value.SNOW) "snowiest day" else "most ${a.label.lowercase()} degree days"
        "The $what " + if (j < 0) "in the whole record" else "since ${p.date(j).format(full)}" }
}

@Composable
internal fun ByMonth(p: Past, mine: Past, own: Boolean) {
    val c = look(); val got = figured(p, mine) { Triple(Almanac.months(p), if (own) null else Almanac.months(mine), Almanac.thirty(p)) }; if (got == null) { Wait(); return }; val (all, me, thirty) = got
    val at = remember { mutableStateOf<Int?>(null) }; val m = at.value; val names = (0 until 12).map { it to java.time.Month.of(it + 1).getDisplayName(Names3.SHORT, Locale.US) }; fun some(l: List<Almanac.Month>, text: String) = if (m == null && l.any { it.high.isNaN() || it.low.isNaN() }) "not every month yet" else text
    fun year(f: (Almanac.Month) -> Float, l: List<Almanac.Month>) = l.map(f).average().toFloat()
    fun total(f: (Almanac.Month) -> Float, l: List<Almanac.Month>) = l.sumOf { f(it).toDouble() }.toFloat()
    fun deg(l: List<Almanac.Month>) = some(l, "${Show.TEMP.n(m?.let { l[it].low } ?: year({ it.low }, l))} to ${Show.TEMP(m?.let { l[it].high } ?: year({ it.high }, l))}")
    val temps = all.flatMap { listOf(it.high, it.low) } + me.orEmpty().flatMap { listOf(it.high, it.low) }
    if (temps.all { it.isNaN() }) { None("Not enough days of any month yet"); return }
    Card {
        Head("Average low to high", if (m == null) "all year" else java.time.Month.of(m + 1).getDisplayName(Names3.FULL, Locale.US))
        Marks { Tag(c.s2, if (own) "Your station" else if (thirty) "1991\u20132020" else "All years", deg(all)); me?.let { Tag(c.s3, "Your station", deg(it)) } }
        Frame(12, temps, names, at, "\u00B0", show = Show.TEMP) { x, y, w ->
            for (k in 0 until 12) { val q = all[k]; if (!q.high.isNaN() && !q.low.isNaN()) drawRoundRect(c.s2, Offset(x(k) - w * (if (me == null) 0.25f else 0.36f), y(q.high)), Size(w * (if (me == null) 0.5f else 0.34f), y(q.low) - y(q.high)), androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
                me?.get(k)?.let { o -> if (!o.high.isNaN() && !o.low.isNaN()) drawRoundRect(c.s3, Offset(x(k) + w * 0.02f, y(o.high)), Size(w * 0.34f, y(o.low) - y(o.high)), androidx.compose.ui.geometry.CornerRadius(3.dp.toPx())) } } }
    }
    for ((title, f) in listOf<Pair<String, (Almanac.Month) -> Float>>("Rain" to { it.rain }, "Snow" to { it.snow })) { if (all.all { f(it).isNaN() } || all.all { f(it).isNaN() || f(it) < 0.05f }) continue
        val dec = if (title == "Rain") 2 else 1; val show = if (title == "Rain") Show.RAIN else Show.SNOW; val mineToo = me?.takeIf { o -> o.any { !f(it).isNaN() } }; fun say(l: List<Almanac.Month>) = (m?.let { f(l[it]) } ?: total(f, l)).let { if (it.isNaN()) "not every month yet" else show(it, dec) }
        Card {
            Head("$title in a month, ${show.word}", if (m == null) "all year" else java.time.Month.of(m + 1).getDisplayName(Names3.FULL, Locale.US))
            Marks { Tag(c.s1, if (own) "Your station" else if (thirty) "1991\u20132020" else "All years", say(all)); mineToo?.let { Tag(c.s3, "Your station", say(it)) } }
            Frame(12, listOf(0f) + all.map(f) + mineToo.orEmpty().map(f), names, at, "", true, 170, show) { x, y, w ->
                for (k in 0 until 12) { val v = f(all[k]); if (v > 0) drawRect(c.s1, Offset(x(k) - w * (if (mineToo == null) 0.3f else 0.38f), y(v)), Size(w * (if (mineToo == null) 0.6f else 0.36f), y(0f) - y(v)))
                    mineToo?.let { val o = f(it[k]); if (o > 0) drawRect(c.s3, Offset(x(k) + w * 0.02f, y(o)), Size(w * 0.36f, y(0f) - y(o))) } } }
        }
    }
    Small((if (thirty) "The 1991\u20132020 average there." else if (own) "The average of every whole day your station has stored." else "The average of every year on record there: it has too few of 1991\u20132020.") + if (own || me == null) "" else " Yours is every whole day stored, only a few of each month, so expect it to differ.")
}

@Composable
internal fun Damp(h: Home, months: Set<Int>, hours: IntRange?) {
    val r = produceState<Pair<Any, Almanac.Damp>?>(null, h, months, hours) { value = (months to hours) to withContext(Dispatchers.IO) { Almanac.damp(h.db.sql, months, hours) } }.value?.takeIf { it.first == months to hours }?.second; if (r == null) { Wait(); return }
    val c = look(); val ms = rememberTextMeasurer(); if (r.n == 0) { Text("No readings then", color = c.soft, fontSize = 13.sp); return }
    var at by remember(r) { mutableStateOf<Pair<Int, Int>?>(null) }; val n = r.share.size
    val best = (0 until n).flatMap { i -> (0 until 10).map { i to it } }.maxBy { (i, k) -> r.share[i][k] }; val (i, k) = at ?: best; val most = r.share[best.first][best.second]
    fun edge(a: Int) = num(r.from + a * r.step, 1).removeSuffix(".0")
    fun pct(v: Float) = if (v > 0 && v < 0.1f) "under 0.1%" else num(v, 1) + "%"
    Head((if (at == null) "Most often " else "") + "${edge(i)} to ${edge(i + 1)}\u00B0 at ${k * 10} to ${k * 10 + 10}%", "${pct(r.share[i][k])} of readings")
    Marks { Tag(c.s1, "These temperatures", pct(r.warm[i])); Tag(c.s3, "This humidity", pct(r.wet[k])) }
    Canvas(Modifier.fillMaxWidth().padding(top = 8.dp).height(330.dp).pointerInput(r) { detectTapGestures { o -> val left = 36.dp.toPx(); val side = 44.dp.toPx(); val top = 44.dp.toPx(); val w = (size.width - left - side) / n; val hh = (size.height - top - 18.dp.toPx()) / 10
        val a = floor((o.x - left) / w).toInt(); val b = 9 - floor((o.y - top) / hh).toInt(); at = if (a in 0 until n && b in 0..9) a to b else null } }) {
        val style = TextStyle(fontSize = 10.sp, color = c.soft); val left = 36.dp.toPx(); val side = 44.dp.toPx(); val top = 44.dp.toPx(); val w = (size.width - left - side) / n; val hh = (size.height - top - 18.dp.toPx()) / 10; val gap = 1.dp.toPx()
        for (a in 0 until n) for (b in 0 until 10) { val o = Offset(left + a * w, top + (9 - b) * hh); drawRect(c.grid.copy(alpha = 0.35f), o, Size(w - gap, hh - gap)); val v = r.share[a][b]; if (v > 0) drawRect(c.s1.copy(alpha = 0.12f + 0.88f * sqrt(v / most)), o, Size(w - gap, hh - gap)) }
        val tw = r.warm.max(); val tr = r.wet.max()
        for (a in 0 until n) { val q = r.warm[a] / tw * (top - 6.dp.toPx()); if (q > 0) drawRect(c.s1, Offset(left + a * w, top - 3.dp.toPx() - q), Size(w - gap, q)) }
        for (b in 0 until 10) { val q = r.wet[b] / tr * (side - 6.dp.toPx()); if (q > 0) drawRect(c.s3, Offset(size.width - side + 3.dp.toPx(), top + (9 - b) * hh), Size(q, hh - gap)) }
        for (b in 0..10 step 2) { val t = ms.measure("${b * 10}%", style); drawText(t, topLeft = Offset(left - 5.dp.toPx() - t.size.width, top + (10 - b) * hh - t.size.height / 2)) }
        val step = r.step * if (n > 16) 4 else 2; for (a in 0..n) if ((r.from + a * r.step).mod(step) == 0f) { val t = ms.measure("${edge(a)}\u00B0", style); drawText(t, topLeft = Offset(left + a * w - t.size.width / 2, size.height - t.size.height)) }
        drawRect(c.ink, Offset(left + i * w - gap, top + (9 - k) * hh - gap), Size(w + gap, hh + gap), style = Stroke(1.5.dp.toPx()))
    }
    Small("Temperature across, humidity up. Darker blue or brighter: more often. The bars add up each column and row. Average ${Show.TEMP(r.temp, 1)} and ${num(r.rh, 0)}%, ${"%,d".format(java.util.Locale.US, r.n)} readings. Tap a square to read it.")
}
