package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Dates on which the rain gauge did not work, as told by the user, and a guess that it does not now. Rain on those dates counts as unknown, not as none. The readings
 * themselves are never changed: taking the mark away brings the rain back. The dates are a setting, so they are part of every backup.
 */
object Gauge {
    private const val OFF = "rain_off"; private const val FINE = "rain_fine"
    /** What the warning looks at: this many finished days, and at least [KNOWN] of them known at both places. */
    const val DAYS = 14; private const val KNOWN = 10

    var spans by mutableStateOf(emptyList<ClosedRange<LocalDate>>())
        private set
    /** Counts the changes made here, for the screens to read the days again. */
    var changes by mutableIntStateOf(0)
        private set
    var doubt by mutableStateOf<Doubt?>(null)
        private set

    fun parse(s: String): List<ClosedRange<LocalDate>> = s.split(',').mapNotNull { p -> try { (LocalDate.parse(p.substringBefore("..")) .. LocalDate.parse(p.substringAfter(".."))).takeIf { !it.isEmpty() } } catch (e: java.time.format.DateTimeParseException) { null } }
    /** In order, and those that overlap or follow each other as one. */
    fun merge(all: List<ClosedRange<LocalDate>>): List<ClosedRange<LocalDate>> = all.sortedBy { it.start }.fold(emptyList()) { out, s ->
        val last = out.lastOrNull(); if (last != null && s.start <= last.endInclusive.plusDays(1)) out.dropLast(1).plusElement(last.start..maxOf(last.endInclusive, s.endInclusive)) else out.plusElement(s) }
    fun stored(db: Sql) = Settings.get(db, OFF)?.let { merge(parse(it)) }.orEmpty()
    fun load(db: Sql) { spans = stored(db) }

    private fun keep(db: Sql, all: List<ClosedRange<LocalDate>>) {
        val m = merge(all); if (m.isEmpty()) Settings.remove(db, OFF) else Settings.set(db, OFF, m.joinToString(",") { "${it.start}..${it.endInclusive}" }); spans = m; changes++ }
    fun mark(db: Sql, from: LocalDate, to: LocalDate) = keep(db, stored(db).plusElement(from..to))
    fun unmark(db: Sql, span: ClosedRange<LocalDate>) = keep(db, stored(db).filter { it != span })
    /** The user says that the gauge works: nothing up to [day] is brought up again. */
    fun fine(db: Sql, day: LocalDate) { Settings.set(db, FINE, "$day"); doubt = null }

    /** Rain at the long-term station that the gauge hardly saw: [mine] against [near] inches over the same days. [ask]: the days for the radar to decide on, [radar] what it says of them, null when not asked yet. */
    class Doubt(val from: LocalDate, val to: LocalDate, val mine: Float, val near: Float, val ask: List<LocalDate>, val there: Float, val radar: Float?) {
        /** The radar has rain here on days when the gauge had next to none. */
        val sure get() = radar != null && radar >= 0.25f && there <= 0.3f * radar
    }

    /**
     * Null when nothing is odd, and when the radar has shown that the rain missed this place. The limits come from two years at one station and an airport near it: they found
     * the one clog there was, on the day of the first real rain after it began, and besides it one storm that had passed by, which is for the radar to tell.
     */
    fun doubt(mine: Past, near: Past, radar: Map<Long, Float>, fine: LocalDate?, today: LocalDate): Doubt? {
        fun at(p: Past, d: LocalDate) = p.rain.getOrNull((d.toEpochDay() - p.start).toInt())?.takeIf { !it.isNaN() }
        val both = (1..DAYS).map { today.minusDays(it.toLong()) }.filter { fine == null || it > fine }.mapNotNull { d -> val a = at(mine, d); val b = at(near, d); if (a == null || b == null) null else Triple(d, a, b) }
        val a = both.sumOf { it.second.toDouble() }.toFloat(); val b = both.sumOf { it.third.toDouble() }.toFloat()
        if (both.size < KNOWN || b < 0.75f || a > 0.2f * b) return null
        val ask = both.filter { it.third >= 0.1f && it.second <= 0.1f * it.third }.sortedByDescending { it.third }.take(3); if (ask.isEmpty()) return null
        val seen = ask.map { radar[it.first.toEpochDay()] }; val sum = if (null in seen) null else seen.sumOf { it!!.toDouble() }.toFloat()
        return Doubt(both.last().first, both.first().first, a, b, ask.map { it.first }, ask.sumOf { it.second.toDouble() }.toFloat(), sum).takeIf { sum == null || it.sure }
    }
    fun look(db: Sql, mine: Past, near: Past, radar: Map<Long, Float>, today: LocalDate = LocalDate.now(zone)) {
        doubt = doubt(mine, near, radar, Settings.get(db, FINE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }, today) }

    /** The day after the last one with real rain in the gauge: from then on it may not have worked. */
    fun since(days: List<Day>, before: LocalDate): LocalDate? = days.firstOrNull { it.date < before && it.rain >= 0.1f }?.date?.plusDays(1)
}

private val short = DateTimeFormatter.ofPattern("d MMM"); private val long = DateTimeFormatter.ofPattern("d MMM yyyy")
private fun ClosedRange<LocalDate>.days() = generateSequence(start) { it.plusDays(1) }.takeWhile { it <= endInclusive }.toList()
private fun Gauge.Doubt.text() = "From ${from.format(short)} to ${to.format(short)} the long-term station had ${num(near, 2)} in of rain and your gauge ${num(mine, 2)}."

/** On the front page while the gauge is in doubt. */
@Composable
fun GaugeWarning(open: () -> Unit) { val d = Gauge.doubt ?: return; val c = look()
    Card(Modifier.clickable(onClick = open)) { Text(if (d.sure) "Rain gauge: probably clogged" else "Rain gauge: may be clogged", color = c.s2, fontSize = 14.sp, fontWeight = FontWeight.Bold); Text(d.text() + if (d.radar == null) " Tap to check with radar" else " Radar has rain here too", color = c.ink, fontSize = 13.sp) }
}

/** The dates marked, the warning, and radar rain in their place. */
@Composable
fun GaugeCard(h: Home, act: @Composable (String, suspend () -> Unit) -> Unit) {
    val c = look(); val scope = rememberCoroutineScope(); val d = Gauge.doubt; var asking by remember { mutableStateOf<ClosedRange<LocalDate>?>(null) }
    val today = Daily.dayOf(h.last, zone); fun save(go: () -> Unit) { scope.launch { withContext(Dispatchers.IO) { go() } } }
    Card {
        Text("Rain gauge", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        if (d != null) {
            Text(if (d.sure) "It is probably clogged" else "It may be clogged", color = c.s2, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
            Small(d.text() + if (d.radar == null) " A storm can miss one of the two, so let the radar decide: ${d.ask.size} ${if (d.ask.size == 1) "day" else "days"}, about ${num(d.ask.size * Drought.MB, 0)} MB."
                else " On the ${if (d.ask.size == 1) "wettest day" else "${d.ask.size} wettest days"} the radar has ${num(d.radar, 2)} in here, your gauge ${num(d.there, 2)}. Look for leaves, webs or insects in the funnel, then mark the dates.")
            if (d.radar == null) act("Check with radar") { Drought.fill(h.db, d.ask) }
            Tap("Mark the dates it was not working") { asking = (Gauge.since(h.days, d.ask.min()) ?: d.from)..today }
            Tap("The gauge is fine") { save { Gauge.fine(h.db.sql, d.to) } }
        }
        Gauge.spans.asReversed().forEach { s -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Not working ${s.start.format(if (s.start.year == s.endInclusive.year) short else long)} to ${s.endInclusive.format(long)}", color = c.ink, fontSize = 14.sp, modifier = Modifier.weight(1f)); Tap("Remove") { save { Gauge.unmark(h.db.sql, s) } } } }
        if (Gauge.spans.isNotEmpty()) {
            val days = remember(Gauge.spans, h) { Gauge.spans.flatMap { it.days() }.filter { it < today } }; val gone = days.filter { it.toEpochDay() !in Drought.radar && it >= Drought.first }; val got = days.mapNotNull { Drought.radar[it.toEpochDay()] }
            Small("Rain on these dates counts as unknown, and totals that include them say \u2265, at least. The readings are kept: remove a mark and they are back." + if (got.isEmpty()) "" else " Radar has ${num(got.sum(), 2)} in for ${got.size} of the ${days.size} days; only the drought figures use it.")
            if (gone.isNotEmpty()) act("Get radar rain for ${gone.size} ${if (gone.size == 1) "day" else "days"}, about ${num(gone.size * Drought.MB, 0)} MB") { Drought.fill(h.db, gone) }
        } else if (d == null) Small("If it was clogged or broken for a while, mark the dates, so that they do not count as dry.")
        if (d == null) Tap("Mark dates it was not working") { asking = today..today }
    }
    asking?.let { a -> Dates(h, a, { asking = null }) { from, to -> asking = null; save { Gauge.mark(h.db.sql, from, to) } } }
}

@Composable
private fun Tap(text: String, go: () -> Unit) = Text(text, color = look().s1, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable(onClick = go).padding(vertical = 10.dp))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Dates(h: Home, start: ClosedRange<LocalDate>, close: () -> Unit, done: (LocalDate, LocalDate) -> Unit) {
    // the calendar counts its days in UTC
    fun date(utc: Long) = Instant.ofEpochMilli(utc).atZone(ZoneOffset.UTC).toLocalDate()
    fun utc(d: LocalDate) = d.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    val first = h.days.last().date; val end = Daily.dayOf(h.last, zone)
    val s = rememberDateRangePickerState(initialSelectedStartDateMillis = utc(start.start), initialSelectedEndDateMillis = utc(start.endInclusive), yearRange = first.year..end.year,
        selectableDates = remember(first, end) { object : SelectableDates { override fun isSelectableDate(utcTimeMillis: Long) = date(utcTimeMillis) in first..end } })
    val a = s.selectedStartDateMillis?.let(::date)
    DatePickerDialog(close, { TextButton({ done(a!!, s.selectedEndDateMillis?.let(::date) ?: a) }, enabled = a != null) { Text("Not working") } }, dismissButton = { TextButton(close) { Text("Cancel") } }) {
        DateRangePicker(s, Modifier.fillMaxWidth().height(480.dp), title = { Text("First and last day it was not working", fontSize = 14.sp, modifier = Modifier.padding(start = 24.dp, top = 16.dp)) }) }
}
