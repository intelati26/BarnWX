package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** The readings of a stretch of time, and whether they are the ones of the stretch last asked for: until those are read, the ones before stay. */
@Composable
fun zoomed(h: Home, z: Zoom): Pair<Readings?, Boolean> {
    // the first screen's readings have the newest one, which may not be stored yet
    val near = remember(h, z) { if (z.start == null && z.long <= Zoom.DAY) h.now.since(h.now.t.last() - z.long + 1) else null }
    val got by produceState<Pair<Zoom, Readings>?>(null, h, z) { if (near == null) value = withContext(Dispatchers.IO) { val a = z.from(h.last); val b = a + z.long
        z to (if (z.long > Zoom.EVERY) h.db.hourly(a, b) else h.db.readings(a, b, "graphs").also { it.change = h.db.change24(it) }) } }
    return if (near != null) near to true else got?.second to (got?.first == z)
}

private val day = DateTimeFormatter.ofPattern("EEE d MMM"); private val dayYear = DateTimeFormatter.ofPattern("d MMM yyyy")

/** Chooses what the graphs show: a length, or from any date and time to any other. */
@Composable
fun ZoomBar(h: Home, z: Zoom, picked: Long?, ready: Boolean, end: @Composable () -> Unit = {}, set: (Zoom) -> Unit) {
    val last = h.now.t.last(); val from = Instant.ofEpochSecond(z.from(last)).atZone(zone); val to = Instant.ofEpochSecond(if (z.start == null) last else z.from(last) + z.long).atZone(zone)
    var asking by remember { mutableStateOf(false) }; val year = LocalDate.now().year
    fun name(t: ZonedDateTime) = t.format(if (t.year == year && from.year == year) day else dayYear)
    Column {
        Row { Box(Modifier.weight(1f)) { Scroller { Zoom.lengths.forEach { n -> Choice(if (n <= Zoom.DAY) Zoom.name(n) else "${n / Zoom.DAY} d", n == z.long, 46.dp) { set(z.length(n, picked, last)) } } } }; end() }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {          // the dates take a second line where one is too short, so that nothing is ever off the edge
            if (h.days.isEmpty() || from.toEpochSecond() > h.days.last().start) Arrow("\u2039", "Earlier", true, 48.dp) { set(z.earlier(last)) }
            Text("${name(from)}, ${clockTime(from.toEpochSecond())} to".replace(' ', '\u00A0') + " " + ( (if (to.toLocalDate() == from.toLocalDate()) "" else "${name(to)}, ") + clockTime(to.toEpochSecond()) + " \u25BE").replace(' ', '\u00A0'), color = look().ink, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f, fill = false).clickable(onClickLabel = "Choose the dates", role = androidx.compose.ui.semantics.Role.Button) { asking = true }.heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 6.dp))
            if (z.start != null) { Arrow("\u203A", "Later", true, 48.dp) { set(z.later(last)) }; Choice("Latest", false) { set(Zoom(z.long)) } }
        }
        if (!ready) Small("Reading stored data") else if (z.long > Zoom.EVERY) Small("Hourly: means, but the strongest gust and heaviest rain of each hour.")
    }
    if (asking) FromTo(h, from, to, { asking = false }) { a, b -> asking = false; set(Zoom(b - a, a)) }
}

// the date pickers count their days in UTC
internal fun pickerDate(utc: Long): LocalDate = Instant.ofEpochMilli(utc).atZone(ZoneOffset.UTC).toLocalDate()
internal fun pickerTime(d: LocalDate): Long = d.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()

/** A calendar for the two dates, then the two times. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FromTo(h: Home, from: ZonedDateTime, to: ZonedDateTime, close: () -> Unit, show: (Long, Long) -> Unit) {
    val first = h.days.lastOrNull()?.date; val end = Instant.ofEpochSecond(h.now.t.last()).atZone(zone).toLocalDate()
    val years = minOf(first?.year ?: 2000, from.year)..end.year
    val days = rememberDateRangePickerState(initialSelectedStartDateMillis = pickerTime(from.toLocalDate()), initialSelectedEndDateMillis = pickerTime(minOf(to.toLocalDate(), end)), yearRange = years,
        selectableDates = remember(first, end) { object : SelectableDates { override fun isSelectableDate(utcTimeMillis: Long) = pickerDate(utcTimeMillis).let { it <= end && (first == null || it >= first) } } })
    val a = rememberTimePickerState(from.hour, from.minute, Units.day24); val b = rememberTimePickerState(to.hour, to.minute, Units.day24)
    var times by remember { mutableStateOf(false) }
    val one = days.selectedStartDateMillis?.let(::pickerDate); val two = days.selectedEndDateMillis?.let(::pickerDate) ?: one
    val cancel = @Composable { TextButton(close) { Text("Cancel") } }
    if (!times) DatePickerDialog(close, { TextButton({ times = true }, enabled = one != null) { Text("Next: times") } }, dismissButton = cancel) { DateRangePicker(days, Modifier.fillMaxWidth().height(480.dp)) }
    else if (one != null && two != null) {
        val s = one.atTime(LocalTime.of(a.hour, a.minute)).atZone(zone).toEpochSecond(); val e = two.atTime(LocalTime.of(b.hour, b.minute)).atZone(zone).toEpochSecond()
        AlertDialog(close, { TextButton({ show(s, e) }, enabled = e - s >= 600) { Text("Show") } }, dismissButton = cancel, title = { Text("From and to", fontSize = 18.sp) }, text = { Column {
            Text("From ${one.format(dayYear)}"); TimeInput(a, Modifier.padding(top = 8.dp)); Text("To ${two.format(dayYear)}"); TimeInput(b, Modifier.padding(top = 8.dp))
            if (e - s < 600) Text("The end has to be after the start.") } })
    }
}
