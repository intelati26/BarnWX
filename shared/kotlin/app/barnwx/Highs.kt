package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.*

/** The low, the high and the average of any sensor by day, week, month and year, from every reading. */
object Highs {
    enum class Per(val label: String, /** How many the graph shows. */ val shown: Int) {
        DAY("Day", 31), WEEK("Week", 26), MONTH("Month", 24), YEAR("Year", 30);
        /** The first day of the one that holds [d]; a week begins as in the calendar. */
        fun start(d: LocalDate): LocalDate = when (this) { DAY -> d; WEEK -> d.with(TemporalAdjusters.previousOrSame(WeekFields.of(Locale.getDefault()).firstDayOfWeek)); MONTH -> d.withDayOfMonth(1); YEAR -> d.withDayOfYear(1) }
        fun plus(d: LocalDate, n: Long): LocalDate = when (this) { DAY -> d.plusDays(n); WEEK -> d.plusWeeks(n); MONTH -> d.plusMonths(n); YEAR -> d.plusYears(n) }
        fun name(d: LocalDate, now: LocalDate): String = d.format(when (this) { DAY, WEEK -> if (d.year == now.year) dayMonth else whole; MONTH -> monthYear; YEAR -> year })
    }
    private val dayMonth = DateTimeFormatter.ofPattern("d MMM"); private val whole = DateTimeFormatter.ofPattern("d MMM yyyy"); private val monthYear = DateTimeFormatter.ofPattern("MMM yyyy"); private val year = DateTimeFormatter.ofPattern("yyyy")

    /** What can be said of a sensor: both ends; only the high, of what is at 0 most of the time; only the low, of a distance; or how much in all. */
    enum class Shape { RANGE, TOP, NEAR, SUM }
    fun shape(s: Sense) = if (s.key == Heat.KEY) Shape.RANGE else when (s.field) { Field.RDAY, Field.LDAY -> Shape.SUM; Field.LDIST -> Shape.NEAR; Field.WIND, Field.WIND2, Field.WIND10, Field.SOLAR, Field.UV -> Shape.TOP; in Field.PEAKS -> Shape.TOP; else -> Shape.RANGE }
    fun averaged(s: Sense) = shape(s) == Shape.RANGE || shape(s) == Shape.TOP && s.field !in Field.PEAKS && s.field != Field.UV
    fun name(s: Sense) = when (s.field) { Field.RDAY -> "Rain"; Field.LDAY -> "Lightning strikes"; else -> s.name }
    /** All but states, and counters over days, whose high is only the last value before they start again. */
    fun senses(seen: Set<Field>) = Sense.all(seen).filter { it.words == null && it.field !in setOf(Field.GMAX, Field.REVENT, Field.RWEEK, Field.RMONTH, Field.GDD) }

    /** From [from] on: the lowest and highest and when they were read, the mean of the days, and [sum], their total. [days] had readings; [whole] of a single day: hardly an hour is missing. */
    class High(val from: LocalDate, val lo: Float, val loT: Long, val hi: Float, val hiT: Long, val mean: Float, val sum: Float, val days: Int, val whole: Boolean)

    /** Every day with readings, oldest first. Rain and strikes are the days' own, because their counters can start again a little after midnight, and a rain gauge can be marked as not working. */
    fun days(db: Sql, s: Sense, all: List<Day>, /** The start of the first day wanted. */ from: Long = Long.MIN_VALUE): List<High> {
        if (shape(s) == Shape.SUM) return all.asReversed().mapNotNull { d -> (if (s.field == Field.RDAY) d.rain else d.strikes).let { if (it.isNaN()) null else High(d.date, it, d.start, it, d.start, it, it, 1, d.whole) } }
        val out = ArrayList<High>(); var on = LocalDate.MIN; var until = Long.MIN_VALUE; var lo = 0f; var loT = 0L; var hi = 0f; var hiT = 0L; var sum = 0.0; var n = 0; var hour = 0L; var hours = 0
        fun close() { if (n > 0) out += High(on, lo, loT, hi, hiT, (sum / n).toFloat(), 0f, 1, hours >= 22) }
        s.each(db, if (from == Long.MIN_VALUE) from else from - 1) { t, v -> if (v.isNaN()) return@each
            if (t >= until) { close(); on = Daily.dayOf(t, zone); until = on.plusDays(1).atStartOfDay(zone).toEpochSecond(); lo = v; loT = t; hi = v; hiT = t; sum = 0.0; n = 0; hours = 0; hour = Long.MIN_VALUE }
            if (v < lo) { lo = v; loT = t }; if (v > hi) { hi = v; hiT = t }; sum += v; n++; hourAt(t).let { if (it != hour) { hour = it; hours++ } } }
        close(); return out
    }
    /** [days] put together, oldest first. */
    fun by(days: List<High>, per: Per): List<High> = if (per == Per.DAY) days else days.groupBy { per.start(it.from) }.toSortedMap().map { (d, l) -> join(d, l) }
    fun join(d: LocalDate, l: List<High>): High { val a = l.minBy { it.lo }; val b = l.maxBy { it.hi }; return High(d, a.lo, a.loT, b.hi, b.hiT, l.map { it.mean }.average().toFloat(), l.sumOf { it.sum.toDouble() }.toFloat(), l.size, true) }

    /** What is not all there: "so far", or how many of its days have readings. */
    fun note(x: High, per: Per, now: LocalDate): String {
        val end = per.plus(x.from, 1); val full = (minOf(end, now.plusDays(1)).toEpochDay() - x.from.toEpochDay()).toInt(); val less = if (x.days < full && per != Per.DAY) "${x.days} of $full days" else ""
        return if (end > now) "so far" + if (less.isEmpty()) "" else ", $less" else if (per == Per.DAY && !x.whole) "hours missing" else less }
}

/** A value and under it when it was read; a tap opens that day. */
@Composable
private fun RowScope.Found(v: String, t: Long, per: Highs.Per?, sum: Boolean, now: LocalDate, go: (LocalDate) -> Unit) { val c = look(); val d = Daily.dayOf(t, zone)
    Column(Modifier.weight(1f).clickable { go(d) }.padding(vertical = 5.dp), horizontalAlignment = androidx.compose.ui.Alignment.End) {
        Text(v, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Text(if (per == Highs.Per.DAY) (if (sum) "" else clockTime(t)) else Highs.Per.DAY.name(d, now), color = c.soft, fontSize = 11.sp) } }

@Composable
private fun HighRow(name: String, note: String, x: Highs.High?, s: Sense, per: Highs.Per?, now: LocalDate, go: (LocalDate) -> Unit) { val c = look(); val shape = Highs.shape(s)
    Row(Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1.1f).padding(vertical = 5.dp)) { Text(name, color = c.soft, fontSize = 13.sp); if (note.isNotEmpty()) Text(note, color = c.soft, fontSize = 11.sp) }
        if (x == null) { Text("-", color = c.soft, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f).padding(vertical = 5.dp)); return@Row }
        if (shape == Highs.Shape.SUM) Text(s.say(x.sum), color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.End, modifier = Modifier.weight(1f).padding(vertical = 5.dp))
        if (shape == Highs.Shape.RANGE || shape == Highs.Shape.NEAR) Found(s.say(x.lo), x.loT, per, false, now, go)
        if (shape == Highs.Shape.RANGE || shape == Highs.Shape.TOP || shape == Highs.Shape.SUM && per != Highs.Per.DAY) { if (shape == Highs.Shape.SUM && x.hi <= 0f) Spacer(Modifier.weight(1f)) else Found(s.say(x.hi), x.hiT, per, shape == Highs.Shape.SUM, now, go) }
        if (Highs.averaged(s)) Text(if (s.mark.isEmpty()) s.show.n(x.mean, s.dec) else s.say(x.mean), color = c.ink, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.weight(0.9f).padding(vertical = 5.dp))
    } }

@Composable
private fun HighHead(s: Sense, per: Highs.Per?) { val shape = Highs.shape(s); val c = look()
    @Composable fun RowScope.of(t: String, w: Float = 1f) = Text(t, color = c.soft, fontSize = 11.sp, textAlign = TextAlign.End, modifier = Modifier.weight(w))
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) { Spacer(Modifier.weight(1.1f)); when (shape) { Highs.Shape.RANGE -> { of("Low"); of("High") }; Highs.Shape.TOP -> of("High"); Highs.Shape.NEAR -> of("Nearest"); Highs.Shape.SUM -> { of("In all"); if (per != Highs.Per.DAY) of("Most in a day") } }; if (Highs.averaged(s)) of("Average", 0.9f) } }

/** Days, Highs: one sensor, by the size of period chosen: a graph of the newest and a list of all. */
@Composable
fun HighsPage(h: Home, key: String, pick: (String) -> Unit, open: (Int) -> Unit) = Page {
    val c = look(); val all = remember(h, Units.celsius) { Highs.senses(h.seen) }; val s = all.firstOrNull { it.key == key } ?: all.firstOrNull() ?: return@Page None("No sensor for this")
    var per by remember { mutableStateOf(Highs.Per.DAY) }; val now = Daily.dayOf(h.last, zone); val index = remember(h) { h.days.withIndex().associate { it.value.date to it.index } }; val go = { d: LocalDate -> index[d]?.let(open); Unit }
    Card { Scroller { all.forEach { Choice(Highs.name(it), it.key == s.key) { pick(it.key) } } }; Scroller { Highs.Per.entries.forEach { Choice(it.label, it == per) { per = it } } } }
    val days = figured(h, s.key) { Highs.days(h.db.sql, s, h.days) }; if (days == null) { Card { Wait() }; return@Page }; if (days.isEmpty()) return@Page None("No readings from this sensor yet")
    val list = remember(days, per) { Highs.by(days, per) }; val shape = Highs.shape(s); val at = remember(s.key, per) { mutableStateOf<Int?>(null) }
    val first = remember(list, per) { val start = per.start(now); generateSequence(0L) { it - 1 }.take(per.shown).map { per.plus(start, it) }.takeWhile { it >= list[0].from }.toList().asReversed().ifEmpty { listOf(start) } }
    val shown = remember(first, list) { val by = list.associateBy { it.from }; first.map { by[it] } }; val n = shown.size; val i = (at.value ?: (n - 1)).coerceIn(0, n - 1); val x = shown[i]
    Card {
        Head(Highs.name(s), (if (per == Highs.Per.WEEK) "week of " else "") + per.name(first[i], now)); val dash = "-"
        Marks { if (shape == Highs.Shape.SUM) Tag(c.s1, "In all", x?.let { s.say(it.sum) } ?: dash) else { if (shape != Highs.Shape.TOP) Tag(c.s1, if (shape == Highs.Shape.NEAR) "Nearest" else "Low", x?.let { s.say(it.lo) } ?: dash); if (shape != Highs.Shape.NEAR) Tag(if (shape == Highs.Shape.TOP) c.s1 else c.s2, "High", x?.let { s.say(it.hi) } ?: dash) }
            if (Highs.averaged(s)) Tag(c.ink, "Average", x?.let { s.say(it.mean) } ?: dash, true) }
        val zero = shape != Highs.Shape.RANGE; val values = shown.filterNotNull().flatMap { when (shape) { Highs.Shape.SUM -> listOf(it.sum); Highs.Shape.TOP -> listOf(it.hi); Highs.Shape.NEAR -> listOf(it.lo); else -> listOf(it.lo, it.hi) } }
        val every = max(1, (n + 5) / 6); val names = first.indices.filter { (n - 1 - it) % every == 0 }.map { it to first[it].format(DateTimeFormatter.ofPattern(when (per) { Highs.Per.DAY, Highs.Per.WEEK -> "d MMM"; Highs.Per.MONTH -> "MMM yy"; else -> "yyyy" })) }
        Frame(n, values, names, at, s.mark, zero, 200, s.show) { px, py, w -> val wide = min(w * 0.7f, 28.dp.toPx())
            shown.forEachIndexed { k, q -> if (q == null) return@forEachIndexed; val left = px(k) - wide / 2
                when (shape) {
                    Highs.Shape.RANGE -> { val top = py(q.hi); val low = py(q.lo); val mid = py(q.mean); drawRect(c.s2, Offset(left, top), Size(wide, mid - top + 1)); drawRect(c.s1, Offset(left, mid), Size(wide, max(1f, low - mid))) }
                    Highs.Shape.NEAR -> drawCircle(c.s1, 4.dp.toPx(), Offset(px(k), py(q.lo)))
                    else -> { val v = if (shape == Highs.Shape.SUM) q.sum else q.hi; if (v > 0) drawRect(c.s1, Offset(left, py(v)), Size(wide, py(0f) - py(v))) } }
                if (Highs.averaged(s)) { drawCircle(c.card, 3.5.dp.toPx().coerceAtMost(wide), Offset(px(k), py(q.mean))); drawCircle(c.ink, 2.dp.toPx(), Offset(px(k), py(q.mean))) } } }
    }
    val ever = remember(days) { Highs.join(days[0].from, days) }
    Card { Head("Since ${Highs.Per.DAY.name(days[0].from, LocalDate.MIN)}", if (days.size == 1) "1 day" else "${days.size} days"); HighHead(s, null); HighRow("All", "", ever, s, null, LocalDate.MIN, go) }
    Card { var rows by remember(s.key, per) { mutableIntStateOf(14) }; Head(if (per == Highs.Per.DAY) "Each day" else "Each ${per.label.lowercase()}"); HighHead(s, per)
        list.asReversed().take(rows).forEach { q -> HighRow((if (per == Highs.Per.WEEK) "Week of " else "") + per.name(q.from, now), Highs.note(q, per, now), q, s, per, now, go) }
        if (rows < list.size) Text("Show more", color = c.s1, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.fillMaxWidth().clickable { rows += 50 }.padding(vertical = 8.dp)) else Small("Tap a low or a high to open its day.") }
}

/** On the page of a front tile: today, this week, month and year, and all of it, for the sensors in [of]. */
@Composable
fun HighsCard(h: Home, of: Set<Field>, /** The front card it goes with. */ tile: String?, more: ((String) -> Unit)?, open: (Int) -> Unit) {
    val all = remember(h, of, tile, Units.celsius) { Highs.senses(h.seen).filter { it.field in of && it.key != "temp" && (if (tile == "wbgt") it.field != Field.SOLAR || it.key == Heat.KEY else it.key != Heat.KEY) } }; if (all.isEmpty()) return; val c = look()          // the temperature has its own, with bars
    var key by remember { mutableStateOf(all[0].key) }; val s = all.firstOrNull { it.key == key } ?: all[0]; val now = Daily.dayOf(h.last, zone); val index = remember(h) { h.days.withIndex().associate { it.value.date to it.index } }
    Card { Head("Lows and highs", if (all.size == 1) Highs.name(s) else ""); if (all.size > 1) Scroller { all.forEach { Choice(Highs.name(it), it.key == s.key) { key = it.key } } }
        val days = figured(h, s.key) { Highs.days(h.db.sql, s, h.days) }; if (days == null) { Text("Working it out", color = c.soft, fontSize = 13.sp, modifier = Modifier.height(190.dp)); return@Card }; if (days.isEmpty()) { Small("No readings from this sensor yet"); return@Card }
        HighHead(s, null); for (p in Highs.Per.entries) { val start = p.start(now); val l = days.filter { it.from >= start }; HighRow(when (p) { Highs.Per.DAY -> "Today"; else -> "This ${p.label.lowercase()}" }, "", if (l.isEmpty()) null else Highs.join(start, l), s, if (p == Highs.Per.DAY) p else null, now) { d -> index[d]?.let(open) } }
        HighRow("All", "", Highs.join(days[0].from, days), s, null, LocalDate.MIN) { d -> index[d]?.let(open) }
        if (more != null) Text("Every day, week, month and year", color = c.s1, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.fillMaxWidth().clickable { more(s.key) }.padding(vertical = 8.dp)) }
}
