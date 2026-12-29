package app.barnwx

import androidx.compose.foundation.layout.*
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** More questions for a daily record, after charts of IEM's Autoplot (14, 15, 19, 63, 104, 115, 132, 139 and 215). */
object Record {
    private val thirty = 1991..2020
    /** The usual value of each calendar day: the mean of the days up to a week away, of 1991-2020 where the record has enough of it. Null with under ten years. */
    fun normal(p: Past, value: Value): FloatArray? {
        val v = p.of(value); if (v.count { !it.isNaN() } < 3000) return null
        val only = (0 until p.size).count { p.on[it] / 10000 in thirty && !v[it].isNaN() } >= 20 * 365; val s = DoubleArray(366); val n = IntArray(366)
        for (i in v.indices) { if (v[i].isNaN() || only && p.on[i] / 10000 !in thirty) continue; val k = slot(p.on[i], false); s[k] += v[i].toDouble(); n[k]++ }
        return FloatArray(366) { k -> var a = 0.0; var b = 0; for (j in -7..7) { val q = (k + j + 366) % 366; a += s[q]; b += n[q] }; if (b == 0) Float.NaN else (a / b).toFloat() }
    }
    /** For each of [size] days up to [to]: how far the [n] days that end with it were from [normal], as a mean for temperatures, else as a sum. NaN with more than a tenth of them missing. */
    fun lately(p: Past, value: Value, normal: FloatArray, n: Int, to: LocalDate, size: Int): FloatArray {
        val v = p.of(value); val off = FloatArray(size + n - 1) { val i = p.index(to) - (size + n - 2) + it; if (i !in v.indices) Float.NaN else v[i] - normal[slot(p.on[i], false)] }
        var s = 0.0; var have = 0; val out = FloatArray(size) { Float.NaN }
        for (k in off.indices) { if (!off[k].isNaN()) { s += off[k].toDouble(); have++ }; if (k >= n && !off[k - n].isNaN()) { s -= off[k - n].toDouble(); have-- }
            if (k >= n - 1 && have * 10 >= n * 9 && have > 0) out[k - n + 1] = (s / have * if (value.temp) 1 else n).toFloat() }
        return out
    }

    /** Every month of every year: the mean of a temperature, the sum of the rest; NaN with more than a tenth of its days missing. */
    class Grid(val first: Int, val month: Array<FloatArray>) { val mean = FloatArray(12) { m -> month.map { it[m] }.filter { !it.isNaN() }.let { if (it.isEmpty()) Float.NaN else it.average().toFloat() } }
        fun sorted(m: Int) = month.map { it[m] }.filter { !it.isNaN() }.toFloatArray().also { it.sort() } }
    fun grid(p: Past, value: Value): Grid {
        val v = p.of(value); val first = p.firstYear; val n = max(1, p.on.last() / 10000 - first + 1); val s = Array(n) { DoubleArray(12) }; val c = Array(n) { IntArray(12) }
        for (i in v.indices) { val y = p.on[i] / 10000 - first; if (v[i].isNaN() || y < 0) continue; val m = p.on[i] / 100 % 100 - 1; s[y][m] += v[i].toDouble(); c[y][m]++ }
        return Grid(first, Array(n) { y -> FloatArray(12) { m -> if (c[y][m] < 0.9 * java.time.YearMonth.of(first + y, m + 1).lengthOfMonth()) Float.NaN else (if (value.temp) s[y][m] / c[y][m] else s[y][m]).toFloat() } })
    }

    /** How often each high comes with each low, in steps of 5 °F or 2.5 °C, the first of them [low] and [high] in the unit shown; the days in [n]; and the days with the widest and the narrowest range. */
    class Pairs(val low: Float, val high: Float, val step: Float, val n: Array<IntArray>, val days: Int, val wide: List<Int>, val narrow: List<Int>)
    fun pairs(p: Past, months: Set<Int>): Pairs {
        val step = if (Units.celsius) 2.5f else 5f; fun bin(x: Float) = floor(Show.TEMP.to(x) / step + 1e-3f).toInt()
        val on = (0 until p.size).filter { !p.hi[it].isNaN() && !p.lo[it].isNaN() && p.hi[it] >= p.lo[it] && (months.isEmpty() || p.on[it] / 100 % 100 in months) }; if (on.isEmpty()) return Pairs(0f, 0f, step, emptyArray(), 0, emptyList(), emptyList())
        val l0 = on.minOf { bin(p.lo[it]) }; val l1 = on.maxOf { bin(p.lo[it]) }; val h0 = on.minOf { bin(p.hi[it]) }; val h1 = on.maxOf { bin(p.hi[it]) }; val n = Array(l1 - l0 + 1) { IntArray(h1 - h0 + 1) }
        on.forEach { n[bin(p.lo[it]) - l0][bin(p.hi[it]) - h0]++ }; val by = on.sortedWith(compareByDescending<Int> { p.hi[it] - p.lo[it] }.thenByDescending { it })
        return Pairs(l0 * step, h0 * step, step, n, on.size, by.take(5), by.asReversed().take(5))
    }

    /** From one day to the next, by month: what a tenth and nine tenths of the changes stay under, the extremes, the mean size; and the largest rises and falls as places in the record. */
    class Steps(val p10: FloatArray, val p90: FloatArray, val least: FloatArray, val most: FloatArray, val mean: FloatArray, val all: Float, val by: FloatArray, val up: List<Int>, val down: List<Int>)
    fun steps(p: Past, value: Value): Steps {
        val v = p.of(value); val by = FloatArray(v.size) { if (it == 0) Float.NaN else v[it] - v[it - 1] }; val on = by.indices.filter { !by[it].isNaN() }
        val m = Array(12) { k -> on.filter { p.on[it] / 100 % 100 == k + 1 }.map { by[it] }.toFloatArray().also { it.sort() } }; fun q(x: Float) = FloatArray(12) { if (m[it].size < 15) Float.NaN else quantile(m[it], x) }
        return Steps(q(0.1f), q(0.9f), q(0f), q(1f), FloatArray(12) { if (m[it].size < 15) Float.NaN else m[it].map(::abs).average().toFloat() }, if (on.isEmpty()) Float.NaN else on.map { abs(by[it]) }.average().toFloat(), by, on.sortedByDescending { by[it] }.take(5), on.sortedBy { by[it] }.take(5))
    }

    /** The first and the last years with nearly all their days, up to thirty each and never the same ones; null with under 40. */
    fun halves(p: Past): Pair<IntRange, IntRange>? {
        val y = p.hi.indices.filter { !p.hi[it].isNaN() }.groupingBy { p.on[it] / 10000 }.eachCount().filter { it.value >= 330 }.keys.sorted(); if (y.size < 40) return null
        val n = min(30, y.size / 2); return y.first()..y[n - 1] to y[y.size - n]..y.last()
    }
    fun only(p: Past, years: IntRange): Past { fun f(v: FloatArray) = FloatArray(v.size) { if (p.on[it] / 10000 in years) v[it] else Float.NaN }
    return Past(p.id, p.name, p.start, f(p.hi), f(p.lo), f(p.rain), f(p.snow)) }

    /** The stretches of [n] days, none missing and none sharing a day, with the highest or lowest mean of a temperature, or the largest sum. */
    class Stretch(val from: LocalDate, val v: Float)
    fun stretches(p: Past, value: Value, n: Int, top: Boolean, take: Int = 10): List<Stretch> {
        val v = p.of(value); val s = FloatArray(max(0, v.size - n + 1)) { Float.NaN }; var sum = 0.0; var have = 0
        for (i in v.indices) { if (v[i].isNaN()) { sum = 0.0; have = 0; continue }; sum += v[i].toDouble(); have++; if (have > n) { sum -= v[i - n].toDouble(); have = n }; if (have == n) s[i - n + 1] = (if (value.temp) sum / n else sum).toFloat() }
        val by = s.indices.filter { !s[it].isNaN() && (value.temp || s[it] > 0.004f) }.sortedWith(compareBy<Int> { if (top) -s[it] else s[it] }.thenByDescending { it }); val out = ArrayList<Int>()
        for (i in by) { if (out.none { abs(it - i) < n }) out += i; if (out.size == take) break }
        return out.map { Stretch(p.date(it), s[it]) }
    }

    /** How many of today's records, one of each kind for each calendar day, each year set. Equal ones belong to the latest. */
    class Sets(val first: Int, val high: IntArray, val low: IntArray)
    fun sets(p: Past, value: Value): Sets {
        val u = Study.usual(p, value); val first = p.firstYear; val n = p.on.last() / 10000 - first + 1; val a = IntArray(n); val b = IntArray(n)
        for (k in 0 until 366) { if (u.high[k].isNaN()) continue; if (value.temp || u.high[k] > 0) a[u.highYear[k] - first]++; if (value.temp) b[u.lowYear[k] - first]++ }
        return Sets(first, a, b)
    }

    /** The rain in five equal parts, from its smallest days to its largest: where each ends, inches, and its days in a usual year; [year] is the same limits in the newest whole one. [half] is how many days a year bring half of the rain. */
    class Fifths(val ends: FloatArray, val days: FloatArray, val year: Int, val now: IntArray, val nowRain: Float, val wet: Float, val half: Float, val total: Float)
    fun fifths(p: Past): Fifths? {
        val r = p.rain; val have = r.count { !it.isNaN() }; val w = r.filter { it >= 0.0095f }.sorted(); if (w.size < 50) return null; val years = have / 365.25f; val all = w.sumOf { it.toDouble() }
        val ends = FloatArray(5); val n = IntArray(5); var s = 0.0; var k = 0
        for (x in w) { s += x.toDouble(); while (k < 4 && s > all * (k + 1) / 5 + 1e-6) k++; ends[k] = x; n[k]++ }
        for (j in 1 until 5) if (n[j] == 0) ends[j] = ends[j - 1]
        var big = 0; s = 0.0; for (x in w.asReversed()) { if (s >= all / 2 - 1e-6) break; s += x.toDouble(); big++ }
        val whole = r.indices.filter { !r[it].isNaN() }.groupingBy { p.on[it] / 10000 }.eachCount().filter { it.value >= 330 }.keys.maxOrNull() ?: 0; val now = IntArray(5); var sum = 0f
        for (i in r.indices) if (p.on[i] / 10000 == whole && r[i] >= 0.0095f) { sum += r[i]; now[(0 until 5).firstOrNull { r[i] <= ends[it] } ?: 4]++ }
        return Fifths(ends, FloatArray(5) { n[it] / years }, whole, now, sum, w.size / years, big / years, (all / years).toFloat())
    }

    /** The change over ten years of a line fitted through the years; NaN with under 30. */
    fun trend(y: List<Study.Year>): Float { if (y.size < 30) return Float.NaN; val a = y.map { it.year }.average(); val b = y.map { it.value.toDouble() }.average(); return (10 * y.sumOf { (it.year - a) * (it.value - b) } / y.sumOf { (it.year - a).pow(2) }).toFloat() }
}

private val dayMonth = DateTimeFormatter.ofPattern("d MMM")
private fun Value.say(v: Float, d: Int = dec) = if (v.isNaN()) "-" else show(v, d)
private fun Value.off(v: Float, d: Int = 1) = if (v.isNaN()) "-" else (if (temp) Show.GAP else show).off(v, d)
private val Value.mark get() = if (temp) "\u00B0" else ""
private fun marks(first: Int, n: Int) = (0 until n).filter { (first + it) % (if (n > 60) 20 else if (n > 25) 10 else if (n > 12) 5 else 1) == 0 }.map { it to "${first + it}" }

/** The last weeks, months or year against what is usual. [base] is the record that says what is usual. */
@Composable
internal fun Lately(p: Past, mine: Past, base: Past?, value: Value, own: Boolean, name: String) {
    val c = look(); var n by remember { mutableIntStateOf(30) }; val at = remember { mutableStateOf<Int?>(null) }; val size = 730
    Card { Scroller { listOf(7, 30, 90, 180, 365).forEach { d -> Choice(if (d == 365) "A year" else "$d days", d == n) { n = d } } } }
    if (base == null) return None("This needs a long record to say what is usual. Pick a station above and download it.")
    val to = remember(p, mine) { (listOf(p, mine)).mapNotNull { q -> q.of(value).indexOfLast { !it.isNaN() }.takeIf { it >= 0 }?.let(q::date) }.maxOrNull() } ?: return None("No days of this")
    val r = figured(p, mine, base, value, n) { Record.normal(base, value)?.let { u -> Record.lately(p, value, u, n, to, size) to if (own) null else Record.lately(mine, value, u, n, to, size) } to 0 }; if (r == null) { Wait(); return }
    val (a, me) = r.first ?: return None("That record is too short to say what is usual"); val i = at.value ?: a.indexOfLast { !it.isNaN() }.let { if (it < 0) size - 1 else it }; val end = to.minusDays(size - 1L - i)
    if (a.all { it.isNaN() } && me?.all { it.isNaN() } != false) return None("Too few days in a row for this yet"); val first = to.minusDays(size - 1L)
    Card {
        Head("$n days up to ${end.format(wholeDate)}", if (value.temp) "against the usual ${value.label.lowercase()}" else "against the usual ${value.label.lowercase()}, ${value.show.word}")
        Marks { Tag(if (value.temp == (a[i] > 0)) c.s2 else c.s1, if (own) "Your station" else name, value.off(a[i], if (value.temp) 1 else value.dec)); me?.let { Tag(c.s3, "Your station", value.off(it[i], if (value.temp) 1 else value.dec)) } }
        Frame(size, listOf(0f) + a.toList() + me?.toList().orEmpty(), (0 until size).mapNotNull { k -> first.plusDays(k.toLong()).let { if (it.dayOfMonth == 15 && it.monthValue % 3 == 1) k to it.format(DateTimeFormatter.ofPattern("MMM yy")) else null } }, at, value.mark, show = if (value.temp) Show.GAP else value.show) { x, y, w ->
            for (k in 0 until size) if (!a[k].isNaN()) { val u = y(a[k]); val z = y(0f); drawRect(if (value.temp == (a[k] > 0)) c.s2 else c.s1, Offset(x(k) - w / 2, min(u, z)), Size(w + 0.5f, abs(u - z))) }
            drawLine(c.ink, Offset(x(0), y(0f)), Offset(size.toFloat().let { x(size - 1) }, y(0f)), 1.dp.toPx()); me?.let { curve(it, c.s3, 2f, x, y) } }
        Small((if (value.temp) "Each day shows how far the average of the $n days up to it was from usual: orange is warmer, blue colder." else "Each day shows how much more or less than usual fell in the $n days up to it: blue is wetter, orange drier.") + " Usual is the average of the same dates${if (Almanac.thirty(base)) " in 1991\u20132020" else ""}" + (if (own) " at ${Nearby.sites.firstOrNull { it.first == base.id }?.second ?: base.name}, so a part of the difference may only be the distance between you." else "."))
    }
}

/** Every month of every year as a colored square. */
@Composable
internal fun EveryMonth(p: Past, value: Value) {
    val c = look(); val r = figured(p, value) { Record.grid(p, value) }; if (r == null) { Wait(); return }; val n = r.month.size; val d = if (value.temp) 1 else value.dec
    val on = (0 until n).flatMap { y -> (0 until 12).map { it to y } }.filter { (m, y) -> !r.month[y][m].isNaN() }; if (on.isEmpty()) return None("No month has enough days yet")
    val at = remember { mutableStateOf<Pair<Int, Int>?>(null) }; val spot = at.value ?: on.maxBy { (m, y) -> y * 12 + m }; val (m, y) = spot; val v = r.month[y][m]
    // the strongest color is what one month in fifty passes, so that one freak month does not pale the rest
    val most = remember(r) { on.map { (a, b) -> abs(r.month[b][a] - r.mean[a]) }.sorted().let { max(1e-3f, it[((it.size - 1) * 0.98f).toInt()]) } }
    Card {
        Head("${monthName(m)} ${r.first + y}", if (v.isNaN()) "too few days" else "${value.say(v, d)}, ${value.off(v - r.mean[m], d)}")
        Heat(12, n, twelve, marks(r.first, n), at, spot, (n * 26).coerceIn(80, 440)) { a, b -> r.month[b][a].let { if (it.isNaN()) null else { val o = ((it - r.mean[a]) / most).coerceIn(-1f, 1f); (if ((o > 0) == (value.temp || value == Value.COOL || value == Value.GROW)) c.s2 else c.s1).copy(alpha = 0.06f + 0.94f * abs(o)) } } }
        Small("Against the average of the same month in all ${if (n == 1) "one year" else "$n years"}: " + (if (value.temp || value == Value.COOL || value == Value.GROW) "orange is more, blue less" else if (value == Value.HEAT) "blue is more, so colder, orange less" else "blue is more, orange less") + ", the stronger the further. Tap a square to read it.")
    }
    if (n >= 5) Card {
        Head("What to expect of a month"); Cells("", "1 year in 5\nunder", "Middle", "1 year in 5\nover", head = true)
        for (k in 0 until 12) { val s = r.sorted(k); if (s.size >= 5) Cells(monthName(k), value.say(quantile(s, 0.2f), d), value.say(quantile(s, 0.5f), d), value.say(quantile(s, 0.8f), d)) }
    }
}

/** Which highs come with which lows, and the widest and narrowest days. */
@Composable
internal fun HighLow(p: Past, months: Set<Int>, own: Boolean, go: (LocalDate) -> Unit) {
    val c = look(); val r = figured(p, months, Units.celsius) { Record.pairs(p, months) }; if (r == null) { Wait(); return }; if (r.days == 0) return None("No days of this")
    val lows = r.n.size; val highs = r.n[0].size; val at = remember(r) { mutableStateOf<Pair<Int, Int>?>(null) }; val best = (0 until lows).flatMap { a -> (0 until highs).map { a to it } }.maxBy { (a, b) -> r.n[a][b] }; val most = r.n[best.first][best.second]
    val (l, row) = at.value ?: (best.first to highs - 1 - best.second); val h = highs - 1 - row; fun e(from: Float, k: Int) = num(from + k * r.step, 1).removeSuffix(".0")
    fun names(from: Float, n: Int) = (0 until n).filter { (from + it * r.step).mod(r.step * if (n > 14) 4 else 2) == 0f }
    Card {
        Head((if (at.value == null) "Most often: " else "") + "low ${e(r.low, l)} to ${e(r.low, l + 1)}\u00B0, high ${e(r.high, h)} to ${e(r.high, h + 1)}\u00B0", "${count(r.n[l][h])} days, ${num(100f * r.n[l][h] / r.days, 1)}%")
        Heat(lows, highs, names(r.low, lows).map { it to e(r.low, it) + "\u00B0" }, names(r.high, highs).map { highs - 1 - it to e(r.high, it) + "\u00B0" }, at, l to row, 380) { a, b -> r.n[a][highs - 1 - b].let { if (it == 0) null else c.s1.copy(alpha = 0.12f + 0.88f * sqrt(it.toFloat() / most)) } }
        Small("The day's low across, its high up; the stronger the blue, the more such days. ${count(r.days)} days. Tap a square to read it.")
    }
    for ((title, list) in listOf("Widest range in a day" to r.wide, "Narrowest range in a day" to r.narrow)) Card { Head(title); list.forEach { i -> Cells(Show.GAP(p.hi[i] - p.lo[i], 0), "${Show.TEMP.n(p.lo[i])} to ${Show.TEMP(p.hi[i])}", p.date(i).format(wholeDate), go = if (own) ({ go(p.date(i)) }) else null) } }
}

/** How much a day differs from the one before. */
@Composable
internal fun DayToDay(p: Past, value: Value, own: Boolean, go: (LocalDate) -> Unit) {
    val c = look(); val r = figured(p, value) { Record.steps(p, value) }; if (r == null) { Wait(); return }; if (r.mean.all { it.isNaN() }) return None("Not enough days yet")
    val at = remember { mutableStateOf<Int?>(null) }; val on = r.mean.indices.filter { !r.mean[it].isNaN() }; val i = at.value ?: on.maxBy { r.mean[it] }; fun g(v: Float) = if (v.isNaN()) "-" else Show.GAP(v, 1)
    val s = "The ${value.label.lowercase()}"
    Card {
        Head((if (at.value == null) "Changes most in " else "") + monthName(i), "by ${g(r.mean[i])} a day")
        Marks { Tag(c.usualKey, "8 of 10 days", "${Show.GAP.off(r.p10[i])} to ${Show.GAP.off(r.p90[i])}"); Tag(c.s2, "Largest rise", Show.GAP.off(r.most[i])); Tag(c.s1, "Largest fall", Show.GAP.off(r.least[i])) }
        Frame(12, listOf(0f) + r.least.toList() + r.most.toList(), twelve, at, "\u00B0", show = Show.GAP) { x, y, w ->
            for (k in on) { val b = w * 0.6f; drawRect(c.s2.copy(alpha = 0.35f), Offset(x(k) - b / 2, y(r.most[k])), Size(b, y(0f) - y(r.most[k]))); drawRect(c.s1.copy(alpha = 0.35f), Offset(x(k) - b / 2, y(0f)), Size(b, y(r.least[k]) - y(0f)))
                drawRect(c.s2, Offset(x(k) - b / 2, y(max(0f, r.p90[k]))), Size(b, y(0f) - y(max(0f, r.p90[k])))); drawRect(c.s1, Offset(x(k) - b / 2, y(0f)), Size(b, y(min(0f, r.p10[k])) - y(0f))) }
            drawLine(c.ink, Offset(x(0) - w / 2, y(0f)), Offset(size.width, y(0f)), 1.dp.toPx()) }
        Small("$s differs from the day before by ${g(r.all)} on average, the least in ${monthName(on.minBy { r.mean[it] })}. The strong part of each bar holds 8 of 10 days, the pale part reaches the largest.")
    }
    for ((title, list) in listOf("Largest rises" to r.up, "Largest falls" to r.down)) Card { Head(title, "from one day to the next"); val v = p.of(value)
        list.forEach { k -> Cells(Show.GAP.off(r.by[k]), "${Show.TEMP.n(v[k - 1])} to ${Show.TEMP(v[k])}", p.date(k).format(wholeDate), go = if (own) ({ go(p.date(k)) }) else null) } }
}

/** The first years of a long record against the last. */
@Composable
internal fun ThenAndNow(p: Past, value: Value, months: Set<Int>) {
    val c = look(); val r = figured(p, value, months) { Record.halves(p)?.let { (a, b) -> val v = p.of(value).filter { !it.isNaN() }; val lo = floor(v.min() / Study.STEP).toInt() * Study.STEP; val n = (v.max().roundToInt() - lo) / Study.STEP + 1
        Triple(a to b, Study.often(Record.only(p, a), value, months, lo, n), Study.often(Record.only(p, b), value, months, lo, n)) } to 0 }; if (r == null) { Wait(); return }
    val (years, then, now) = r.first ?: return None("This needs a record of 40 years or more. Pick a long-term station above."); if (then.sorted.isEmpty() || now.sorted.isEmpty()) return None("No days of this")
    val at = remember { mutableStateOf<Int?>(null) }; val on = then.share.indices.filter { then.share[it] > 0 || now.share[it] > 0 }; val k0 = on.first(); val n = on.last() - k0 + 1
    // each step with its two neighbors: whole degrees read by hand like some numbers better than others
    fun smooth(s: FloatArray) = FloatArray(n) { k -> (-1..1).map { s.getOrElse(k0 + k + it) { 0f } }.average().toFloat() }
    val a = smooth(then.share); val b = smooth(now.share); val i = (at.value ?: b.indices.maxBy { b[it] }).coerceIn(0, n - 1)
    fun t(k: Int) = Show.TEMP((then.from + (k0 + k) * Study.STEP) + 0.5f)
    fun y(r: IntRange) = "${r.first}\u2013${r.last}"
    val names = (-15..30).map { d -> val f = if (Units.celsius) Show.TEMP.back(d * 5f) else d * 10f; ((f - then.from) / Study.STEP).roundToInt() - k0 to (if (Units.celsius) "${d * 5}\u00B0" else "${d * 10}\u00B0") }.filter { it.first in 0 until n }
    Card {
        Head("${value.label}s then and now", "around ${t(i)}"); Marks { Tag(c.s1, y(years.first), num(a[i], 1) + "%"); Tag(c.s2, y(years.second), num(b[i], 1) + "%") }
        Frame(n, listOf(0f) + a.toList() + b.toList(), names, at, "%", true) { x, yy, _ -> curve(a, c.s1, 2.5f, x, yy); curve(b, c.s2, 2.5f, x, yy) }
        Cells("", y(years.first), y(years.second), "Change", head = true); fun line(s: String, f: (Study.Often) -> Float) = f(then).let { u -> f(now).let { v -> s to listOf(Show.TEMP(u, 1), Show.TEMP(v, 1), Show.GAP.off(v - u, 1)) } }
        listOf(line("Average") { it.mean }, line("Coldest 1 in 10") { quantile(it.sorted, 0.1f) }, line("Middle") { quantile(it.sorted, 0.5f) }, line("Warmest 1 in 10") { quantile(it.sorted, 0.9f) }).forEach { (s, v) -> Cells(s, *v.toTypedArray()) }
        Small("How often each temperature came up, in percent of days. Stations have been moved and their thermometers changed over the years, so not all of a difference need be the climate's.")
    }
}

/** The hottest, coldest or wettest few days, weeks or months in a row. */
@Composable
internal fun InARow(p: Past, value: Value, own: Boolean, go: (LocalDate) -> Unit) {
    var n by remember { mutableIntStateOf(3) }; Card { Scroller { listOf(1, 2, 3, 5, 7, 14, 30, 90, 365).forEach { d -> Choice(if (d == 1) "1 day" else "$d days", d == n) { n = d } } } }
    val r = figured(p, value, n) { Record.stretches(p, value, n, true) to if (value.temp) Record.stretches(p, value, n, false) else emptyList() }; if (r == null) { Wait(); return }
    if (r.first.isEmpty()) return None("Not that many days in a row yet"); val l = value.label.lowercase()
    fun span(d: LocalDate) = if (n == 1) d.format(wholeDate) else { val e = d.plusDays(n - 1L); "${d.format(if (d.year == e.year) dayMonth else wholeDate)} to ${e.format(wholeDate)}" }
    for ((title, list) in listOf((if (value.temp) "Highest average $l" else "Most $l") to r.first, "Lowest average $l" to r.second)) if (list.isNotEmpty()) Card {
        Head(if (n == 1) title.replace(" average", "") else title, if (n == 1) "in a day" else "$n days in a row"); list.forEachIndexed { k, s -> Row(Modifier.fillMaxWidth().then(if (own) Modifier.clickable { go(s.from) } else Modifier).padding(vertical = 4.dp)) { Text("${k + 1}", color = look().soft, fontSize = 13.sp, modifier = Modifier.width(28.dp)); Text(span(s.from), color = look().ink, fontSize = 13.sp, modifier = Modifier.weight(1f)); Text(value.say(s.v, if (value.temp && n > 1) 1 else value.dec), color = look().ink, fontSize = 13.sp, fontWeight = FontWeight.Medium) } }
        if (n > 1) Small("No two share a day. Stretches with a missing day are left out.")
    }
}

/** Which years set the records that still stand. */
@Composable
internal fun RecordYears(p: Past, value: Value) {
    val c = look(); val r = figured(p, value) { Record.sets(p, value) }; if (r == null) { Wait(); return }; val n = r.high.size; if (n < 10) return None("This needs a record of ten years or more. Pick a long-term station above.")
    val at = remember { mutableStateOf<Int?>(null) }; val i = at.value ?: r.high.indices.maxBy { r.high[it] + r.low[it] }; val up = if (value.temp) "Highest ${value.label.lowercase()}" else "Most ${value.label.lowercase()}"
    Card {
        Head("${r.first + i}" + if (at.value == null) ", the most" else "", "of 366 dates"); Marks { Tag(if (value.temp) c.s2 else c.s1, up, "${r.high[i]}"); if (value.temp) Tag(c.s1, "Lowest ${value.label.lowercase()}", "${r.low[i]}") }
        Frame(n, listOf(0f) + r.high.map { it.toFloat() } + r.low.map { -it.toFloat() }, marks(r.first, n), at, "", !value.temp) { x, y, w -> val b = max(1f, w * 0.8f)
            for (k in 0 until n) { if (r.high[k] > 0) drawRect(if (value.temp) c.s2 else c.s1, Offset(x(k) - b / 2, y(r.high[k].toFloat())), Size(b, y(0f) - y(r.high[k].toFloat()))); if (r.low[k] > 0) drawRect(c.s1, Offset(x(k) - b / 2, y(0f)), Size(b, y(-r.low[k].toFloat()) - y(0f))) }
            drawLine(c.ink, Offset(x(0) - w / 2, y(0f)), Offset(size.width, y(0f)), 1.dp.toPx()) }
        val late = max(0, n - 30); fun part(v: IntArray) = "${v.drop(late).sum()} of ${v.sum()}"
        Small("How many dates have their record from each year${if (value.temp) "; the lowest are drawn downward" else ""}. Equal ones count for the latest year. If every year were alike, each would hold about ${num(r.high.sum().toFloat() / n, 1)}" + (if (n > 40) ". The last 30 years hold ${part(r.high)} of the highest" + (if (value.temp) " and ${part(r.low)} of the lowest" else "") + ", where ${num(30f / n * r.high.sum(), 0)} would be even." else "."))
    }
}

/** How much of the rain comes from a few large days. */
@Composable
internal fun BigDays(p: Past) {
    val c = look(); val r = figured(p) { Record.fifths(p) to 0 }; if (r == null) { Wait(); return }; val f = r.first ?: return None("Not enough days with rain yet"); val at = remember { mutableStateOf<Int?>(null) }
    fun span(k: Int) = if (k == 4) "over ${Show.RAIN(f.ends[3], 2)}" else "${Show.RAIN.n(if (k == 0) 0.01f else f.ends[k - 1] + 0.01f, 2)} to ${Show.RAIN(f.ends[k], 2)}"
    Card {
        Head("Half of the rain falls on ${num(f.half, 0)} days a year", ""); val i = at.value; Marks { Tag(c.s1, if (i == null) "Days in a usual year" else span(i), if (i == null) "" else "${num(f.days[i], 1)} days a year"); if (f.year > 0) Tag(c.s3, "${f.year}", if (i == null) "" else "${f.now[i]} days") }
        Frame(5, listOf(0f) + f.days.toList() + f.now.map { it.toFloat() }, (0 until 5).map { it to listOf("Smallest", "Small", "Middling", "Large", "Largest")[it] }, at, "", true) { x, y, w -> for (k in 0 until 5) { drawRect(c.s1, Offset(x(k) - w * 0.32f, y(f.days[k])), Size(w * 0.3f, y(0f) - y(f.days[k]))); if (f.year > 0) drawRect(c.s3, Offset(x(k) + w * 0.02f, y(f.now[k].toFloat())), Size(w * 0.3f, y(0f) - y(f.now[k].toFloat()))) } }
        Cells("Rain in a day", "Days a year", if (f.year > 0) "In ${f.year}" else "", head = true); for (k in 0 until 5) Cells(span(k), num(f.days[k], 1), if (f.year > 0) "${f.now[k]}" else "")
        Small("Each of the five sizes brings a fifth of all the rain. It rains on ${num(f.wet, 0)} days a year, ${Show.RAIN(f.total, 1)} in all" + (if (f.year > 0) "; in ${f.year} it was ${f.now.sum()} days and ${Show.RAIN(f.nowRain, 1)}." else "."))
    }
}

/** The stations whose names have every word of [text], in any order. */
internal fun List<Climate.Site>.like(text: String) = text.trim().split(' ', ',').filter { it.isNotEmpty() }.let { w -> filter { s -> w.all { s.name.contains(it, ignoreCase = true) } } }

/** A search over the long-term stations in the app; a tapped one joins the row of stations. */
@Composable
internal fun AddStation(pick: (Climate.Site) -> Unit) {
    val c = look(); var find by remember { mutableStateOf("") }; val have = Nearby.sites.map { it.first }.toSet()
    val sites by produceState(emptyList<Climate.Site>()) { value = withContext(Dispatchers.IO) { Climate.sites() } }; val around = remember(sites, have) { Climate.around(sites).filter { it.id !in have }.take(8) }
    Card {
        Text("Add a long-term station", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), label = { Text("Name or state, such as Chicago or MO") }, singleLine = true)
        val all = if (find.trim().length >= 2) sites.like(find) else around; if (find.trim().length < 2 && all.isNotEmpty()) Small("More near your climate station")
        all.take(12).forEach { s -> Text(s.name + if (s.id in have) "  \u2713" else "", color = c.ink, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable { pick(s) }.padding(vertical = 8.dp)) }
        if (all.size > 12) Small("And ${count(all.size - 12)} more: type more of the name.") else if (all.isEmpty() && sites.isNotEmpty() && find.trim().length >= 2) Small("No station by that name")
        Small("${count(sites.size)} U.S. stations with 1991\u20132020 averages. Adding one downloads nothing yet.")
    }
}
