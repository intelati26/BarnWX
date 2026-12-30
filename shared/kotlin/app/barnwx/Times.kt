package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlin.math.*

/**
 * Every time one of the user's alerts would have gone off. Not a log: it is worked out from all stored readings by the rule as it is now, so it reaches back to before the alert was made, and changing the alert
 * changes it. The steps are those of [Watch.check]: once until it has been over for an hour.
 */
object Times {
    /** From [from] to [to], the last reading that it held at. [worst] is the value farthest past the limit, or the largest difference with its sign, or for a silence its seconds. [on]: not over yet. */
    class Time(val rule: Watch.Rule, val from: Long, val to: Long, val worst: Float, val on: Boolean) { val long get() = to - from }
    enum class Order(val label: String) { NEW("Newest first"), OLD("Oldest first"), LONG("Longest first"), /** Farthest past the limit. */ FAR("Most extreme first") }
    enum class Since(val label: String, val days: Long?) { ALL("All time", null), YEAR("12 months", 365), MONTH("30 days", 30), WEEK("7 days", 7) }

    /** Whether one can be worked out: which batteries were low is not looked at. */
    fun can(r: Watch.Rule) = r.sense != Sense.BATTERY.key

    fun of(db: Sql, s: Sense, r: Watch.Rule): List<Time> {
        if (s === Sense.SILENT) return silences(db, r); if (!can(r)) return emptyList()
        val out = ArrayList<Time>(); val rest = if (s.field == Field.LDIST) Watch.AGAIN else 86400L
        var from = 0L; var held = 0L; var worst = 0f; var on = false; var last = 0L
        fun close(open: Boolean) { if (on) out += Time(r, from, held, worst, open); on = false }
        val day = r.kind == Sense.Kind.DAY; val diff = r.kind >= Sense.Kind.RISE; val back = if (day) 86400L + 600 else r.hours * 3600L
        val win = ArrayDeque<Pair<Long, Float>>(); val low = ArrayDeque<Pair<Long, Float>>(); val high = ArrayDeque<Pair<Long, Float>>()          // the readings within the hours; of them the ones that can still be the lowest, and the highest, in order
        s.each(db, Long.MIN_VALUE) { t, v ->
            if (v.isNaN()) return@each; last = t
            val x = if (!diff) v else if (day) {
                win += t to v; while (win.first().first < t - back) win.removeFirst()
                var k = 0; while (k + 1 < win.size && abs(win[k + 1].first - (t - 86400)) < abs(win[k].first - (t - 86400))) k++
                if (abs(win[k].first - (t - 86400)) > 600) return@each; v - win[k].second
            } else {
                while (low.isNotEmpty() && low.last().second > v) low.removeLast(); low += t to v; while (low.first().first < t - back) low.removeFirst()
                while (high.isNotEmpty() && high.last().second < v) high.removeLast(); high += t to v; while (high.first().first < t - back) high.removeFirst()
                val up = v - low.first().second; val down = v - high.first().second; when (r.kind) { Sense.Kind.RISE -> up; Sense.Kind.FALL -> down; else -> if (up > -down) up else down }
            }
            val holds = when (r.kind) { Sense.Kind.ABOVE -> if (s.words != null) v.roundToInt() == 1 else v >= r.limit - 1e-3f; Sense.Kind.BELOW -> v <= r.limit + 1e-3f; else -> abs(x) >= r.limit - 1e-3f }
            if (holds) {
                if (on && t - held > rest) close(false)
                if (!on) { on = true; from = t; worst = x } else if (if (diff) abs(x) > abs(worst) else if (r.kind == Sense.Kind.BELOW) x < worst else x > worst) worst = x
                held = t
            } else if (on && t - held >= Watch.AGAIN) close(false)
        }
        close(last - held < Watch.AGAIN); return out
    }
    /** Gaps between stored readings. The one that may be going on now is not here: only a look at Ambient can tell it from a phone that is offline. */
    private fun silences(db: Sql, r: Watch.Rule): List<Time> { val out = ArrayList<Time>(); var was = 0L
        db.query("SELECT t FROM obs ORDER BY t") { q -> while (q.next()) { val t = q.getLong(0); if (was > 0 && t - was >= r.hours * 3600L) out += Time(r, was, t, (t - was).toFloat(), false); was = t } }; return out }

    /** Of the rule numbered [rule], or of all, those that began at [since] or later, in the [order] asked for; ties are newest first. */
    fun pick(all: List<Time>, rule: Int?, since: Long, order: Order): List<Time> { val l = all.filter { (rule == null || it.rule.id == rule) && it.from >= since }.sortedByDescending { it.from }
        return when (order) { Order.NEW -> l; Order.OLD -> l.asReversed(); Order.LONG -> l.sortedByDescending { it.long }
            Order.FAR -> l.sortedByDescending { x -> if (x.rule.kind >= Sense.Kind.RISE) abs(x.worst) else if (x.rule.kind == Sense.Kind.BELOW) -x.worst else x.worst } } }

    /** "one reading", "25 min", "3 h 20 min", "2 days 4 h". */
    fun long(s: Long): String { val m = (s + 30) / 60; return when { m == 0L -> "one reading"; m < 60 -> "$m min"; m < 48 * 60 -> "${m / 60} h" + if (m % 60 > 0) " ${m % 60} min" else ""; else -> "${m / 1440} days" + if (m % 1440 >= 60) " ${m % 1440 / 60} h" else "" } }
    fun said(x: Time, s: Sense): String = when { s === Sense.SILENT -> "No readings"; s.words != null -> s.say(1f).replaceFirstChar(Char::uppercase)
        x.rule.kind == Sense.Kind.DAY -> "${s.by(x.worst)} ${if (x.worst > 0) "higher" else "lower"} than a day earlier"; x.rule.kind >= Sense.Kind.RISE -> "${if (x.worst > 0) "Rose" else "Fell"} ${s.by(x.worst)}"; else -> s.say(x.worst) }
}

private val dated = DateTimeFormatter.ofPattern("d MMM yyyy")

/** Days, Alerts: when each of the user's alerts went off, or would have. */
@Composable
fun TimesPage(h: Home, settings: () -> Unit, open: (Int) -> Unit) = Page {
    val c = look(); val rules = Watch.rules; val by = remember(h, Units.celsius, Names.ids(h.seen).map(Names::given)) { (Sense.all(h.seen) + Sense.SILENT).associateBy { it.key } }
    var rule by remember { mutableStateOf<Int?>(null) }; var since by remember { mutableStateOf(Times.Since.ALL) }; var order by remember { mutableStateOf(Times.Order.NEW) }
    val mine = rules.filter { it.sense in by }; val one = mine.firstOrNull { it.id == rule } ?: mine.singleOrNull(); val sorts = Times.Order.entries.filter { it != Times.Order.FAR || one != null && by.getValue(one.sense).words == null && one.sense != Sense.SILENT.key }; val sort = if (order in sorts) order else Times.Order.NEW
    fun name(r: Watch.Rule) = by.getValue(r.sense).let { s -> "${s.name} ${Watch.words(r, s)}".trim() }
    if (rules.isEmpty()) { None("No alerts yet. Add one in Settings, and every time it would have gone off since your first reading is listed here."); return@Page }
    val change = @Composable { Text("Add or change alerts", color = c.s1, fontSize = 14.sp, modifier = Modifier.clickable(onClick = settings).padding(horizontal = 8.dp, vertical = 12.dp)) }
    if (mine.isEmpty()) { None(if (rules.any { !Times.can(it) }) "There is no history of low batteries." else "The sensors of your alerts have not been heard for a month."); change(); return@Page }
    val on = Folds.open("alert times")
    Row(Modifier.folds("alert times").padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) { Text(if (on) "Done  \u25B4" else listOf(if (one == null) "All alerts" else name(one), since.label, sort.label).joinToString(" \u00B7 ") + "  \u25BE", color = c.s1, fontSize = 13.sp) }
    if (on) Card {
        if (mine.size > 1) FlowRow { Choice("All alerts", one == null) { rule = null }; mine.forEach { r -> Choice(name(r), r === one) { rule = r.id } } }
        Scroller { Times.Since.entries.forEach { Choice(it.label, it == since) { since = it } } }
        FlowRow { sorts.forEach { Choice(it.label, it == sort) { order = it } } }
    }
    val all = figured(h, rules) { mine.flatMap { Times.of(h.db.sql, by.getValue(it.sense), it) } }; if (all == null) { Card { Wait() }; return@Page }
    val list = remember(all, one, since, sort) { Times.pick(all, one?.id, since.days?.let { h.last - it * 86400 } ?: Long.MIN_VALUE, sort) }; val index = remember(h) { h.days.withIndex().associate { it.value.date to it.index } }
    if (list.isEmpty()) None(if (since == Times.Since.ALL) "It has not gone off in any stored reading." else "None in the last ${since.label}.")
    else {
        if (since == Times.Since.ALL || since == Times.Since.YEAR) Card { Months(list, Daily.dayOf(h.last, zone)) }
        var rows by remember(one, since, sort) { mutableIntStateOf(20) }
        Card { Head(if (list.size == 1) "Once" else "${list.size} times", if (one == null) "" else if (list.all { it.long == 0L }) "" else "${Times.long(list.sumOf { it.long })} in all")
            list.take(rows).forEach { x -> val s = by.getValue(x.rule.sense); val d = Daily.dayOf(x.from, zone)
                Row(Modifier.fillMaxWidth().clickable(index[d] != null) { index[d]?.let(open) }.heightIn(min = 48.dp).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(if (one == null && s !== Sense.SILENT) "${s.name}: ${Times.said(x, s).replaceFirstChar(Char::lowercase)}" else Times.said(x, s), color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text("${d.format(dated)}, ${clockTime(x.from)}", color = c.soft, fontSize = 12.sp) }
                    Text(if (x.on) "still, ${Times.long(x.long)}" else Times.long(x.long), color = if (x.on) c.s2 else c.ink, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp)) } }
            if (rows < list.size) Text("Show more", color = c.s1, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.fillMaxWidth().clickable { rows += 50 }.padding(vertical = 12.dp)) else Small("Tap one to open its day.") }
    }
    Small("Worked out from every stored reading by your alerts as they are now, so it reaches back to before you set them, and changes when you change them. One that comes back within an hour counts as the same." + if (rules.any { !Times.can(it) }) " Low batteries are not listed." else "")
    change()
}

/** How many began in each of the last 12 months, or in each year when they reach back further than two. */
@Composable
private fun Months(list: List<Times.Time>, now: LocalDate) {
    val c = look(); val at = remember(list) { mutableStateOf<Int?>(null) }; val days = list.map { Daily.dayOf(it.from, zone) }; val yearly = days.min() < now.minusYears(2)
    val n = if (yearly) now.year - days.min().year + 1 else (now.year - days.min().year) * 12 + now.monthValue - days.min().monthValue + 1; val wide = max(n, if (yearly) 3 else 12)
    val count = FloatArray(wide).also { a -> days.forEach { d -> a[wide - 1 - if (yearly) now.year - d.year else (now.year - d.year) * 12 + now.monthValue - d.monthValue]++ } }
    fun name(k: Int, short: Boolean) = if (yearly) "${now.year - (wide - 1 - k)}" else YearMonth.from(now).minusMonths((wide - 1L - k)).format(DateTimeFormatter.ofPattern(if (short) "MMM" else "MMMM yyyy"))
    val i = (at.value ?: (wide - 1)).coerceIn(0, wide - 1)
    Head(if (yearly) "In each year" else "In each month", "${name(i, false)}: ${count[i].toInt()}"); val every = max(1, (wide + 5) / 6)
    Frame(wide, count.toList(), (0 until wide).filter { (wide - 1 - it) % every == 0 }.map { it to name(it, true) }, at, "", true, 130) { x, y, w -> val b = min(w * 0.7f, 28.dp.toPx()); count.forEachIndexed { k, v -> if (v > 0) drawRect(c.s1, Offset(x(k) - b / 2, y(v)), Size(b, y(0f) - y(v))) } }
}
