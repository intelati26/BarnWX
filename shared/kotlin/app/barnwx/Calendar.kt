package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

private val monthName = DateTimeFormatter.ofPattern("MMMM yyyy")
private val short = DateTimeFormatter.ofPattern("d MMM")

/** One day's piece of the month's readings. */
private class Cell(val day: Day, val from: Int, val to: Int, val rainByHour: FloatArray)

/**
 * A month at a glance, after StationComparisonScripts' bymonth.py and bymonth_viz.py: tinted by mean temperature, high and low,
 * the temperature line, hourly rain, strikes; then the month's summary.
 */
@Composable
fun MonthCalendar(h: Home, month: YearMonth, go: (YearMonth) -> Unit, open: (Int) -> Unit) {
    val c = look()
    val canAsk = remember(Live.asked) { Live.ready(h.db.sql) }          // with a source, earlier months can be downloaded
    val byDate = remember(h) { h.days.withIndex().associate { it.value.date to it.index } }
    val first = h.days.last().date; val last = h.days.first().date
    val days = remember(h, month) { (1..month.lengthOfMonth()).mapNotNull { byDate[month.atDay(it)]?.let { i -> h.days[i] } } }
    val read by produceState<Pair<Readings, Readings>?>(null, h, month) {
        if (value?.first?.from != days.minOfOrNull { it.start }) value = null          // another month; an update of this one keeps it on screen
        if (days.isNotEmpty()) value = withContext(Dispatchers.IO) { val a = days.minOf { it.start }; val b = days.maxOf { it.end }; h.db.readings(a, b, "month", listOf(Field.TEMP, Field.DEW, Field.SOLAR, Field.RDAY, Field.RH, Field.WIND, Field.CO2, Field.CO2X, Field.PM25, Field.PM25IN, Field.TIN)) to h.db.readings(a - 7200, b + 601, "month, rain past its ends", listOf(Field.RDAY)) }
    }
    val r = read?.first
    val cells = remember(read, days) {
        val (q, rain) = read ?: return@remember emptyMap<LocalDate, Cell>()
        fun index(t: Long) = q.t.binarySearch(t).let { if (it >= 0) it else -it - 1 }
        days.associate { d ->
            val a = index(d.start); val b = index(d.end)
            d.date to Cell(d, a, b, dayRain(rain, d.start, d.end))
        }
    }

    val place = skyPlace(h.db.sql); val suns = remember(month, place) { place?.let { (lat, lon) -> (1..month.lengthOfMonth()).map { SunMoon(month.atDay(it), lat, lon, zone) } } }
    val quarters = remember(month) { phases(month, zone).map { it.first }.toSet() }

    Page {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Arrow("\u2039", "Month before", month > YearMonth.from(first) || canAsk && month.year > 2010) { go(month.minusMonths(1)) }
            Text(month.format(monthName), color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            Arrow("\u203A", "Month after", month < YearMonth.from(last)) { go(month.plusMonths(1)) }
        }
        val start = WeekFields.of(Locale.getDefault()).firstDayOfWeek
        Row { (0L..6L).forEach { Text(start.plus(it).getDisplayName(TextStyle.SHORT, Locale.getDefault()), color = c.soft, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.weight(1f)) } }
        val lead = (month.atDay(1).dayOfWeek.value - start.value + 7) % 7
        val slots = List(lead) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
        slots.chunked(7).forEach { week ->
            val w = week.mapNotNull { it?.let { d -> cells[d] } }                 // one scale per week, as the script does
            val lo = w.minOfOrNull { it.day.tmin } ?: 0f; val hi = w.maxOfOrNull { it.day.tmax } ?: 1f
            val rainTop = maxOf(0.1f, w.maxOfOrNull { it.rainByHour.max() } ?: 0f)
            Row {
                week.forEach { date ->
                    if (date == null) Spacer(Modifier.weight(1f)) else {
                        val i = byDate[date]; val d = i?.let { h.days[it] }
                        DayBox(date, d, cells[date], suns?.get(date.dayOfMonth - 1), (place?.first ?: 1.0) < 0, date in quarters, r, lo, hi, rainTop, Modifier.weight(1f)) { i?.let(open) }
                    }
                }
                repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Climate.normals?.let { Text("+ and \u2212: degrees above and below the 1991\u20132020 average at ${it.name}", color = c.soft, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) }
        if (canAsk) Card { Download(h.db.sql, month) }
        MonthSky(month, suns?.first(), suns?.last())
        if (days.isNotEmpty()) Card { Summary(days, r) }
    }
}

/** Fetches older readings: back to the month on screen, or the whole record. */
@Composable
internal fun Download(db: Sql, month: YearMonth) {
    val c = look(); val running = Live.want?.area == false; val end = remember(db, Live.stored, Live.asked) { Live.end(db)?.let { Daily.dayOf(it, zone) } }; val port = remember(db, Live.asked) { Airport.home(db) != null }
    Text("Download older readings", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    if (Live.last?.area == false && Live.progress.isNotEmpty()) Text(Live.progress, color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
    if (running) TextButton({ Live.stop() }) { Text("Stop") }
    else if (Live.want != null) Text("The area download is running; this can start after it.", color = c.soft, fontSize = 13.sp)
    else if (end != null && port) Small("Everything is here: IEM has nothing before ${end.format(dayName)}.")
    else FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        // with the first day known only a month before it is a time to go back to, for who doubts it
        if (end == null || month < YearMonth.from(end)) TextButton({ Live.start(db, Live.Want(month.atDay(1))) }) { Text("Back to ${month.format(monthName)}") }
        TextButton({ Live.start(db, Live.Want(null)) }) { Text(if (end == null) "Full history" else "Look for missing days") }
    }
    if (end == null) Text("Go to an earlier month with the arrow to pick how far back. Days already complete here are skipped.", color = c.soft, fontSize = 12.sp)
    else if (!port) Text("Your readings go back to their start: Ambient has nothing before ${end.format(dayName)}.", color = c.soft, fontSize = 12.sp)
}

/** An arrow a thumb can find, and what it does in words for whoever has the screen read out. */
@Composable
internal fun Arrow(text: String, says: String, enabled: Boolean, width: Dp = 56.dp, go: () -> Unit) {
    Box(Modifier.size(width, 48.dp).clickable(enabled, role = Role.Button, onClick = go).clearAndSetSemantics { contentDescription = says; role = Role.Button; if (enabled) onClick { go(); true } else disabled() }, contentAlignment = Alignment.Center) { Text(text, color = if (enabled) look().ink else look().grid, fontSize = 26.sp) }
}

@Composable
private fun DayBox(date: LocalDate, d: Day?, cell: Cell?, sun: SunMoon?, south: Boolean, /** Whether the moon is new, full or at a quarter: it stands out then. */ quarter: Boolean, r: Readings?, lo: Float, hi: Float, rainTop: Float, modifier: Modifier, open: () -> Unit) {
    val c = look()
    val tint = d?.tmean?.let { Color.hsl(225f * (1f - ((it + 10f) / 115f).coerceIn(0f, 1f)), 0.7f, 0.5f, if (isDark()) 0.22f else 0.15f) } ?: Color.Transparent
    val night = Color.Black.copy(alpha = if (isDark()) 0.35f else 0.08f)
    val shape = RoundedCornerShape(6.dp)
    Column(modifier.padding(1.dp).height(96.dp).clip(shape).background(c.card).background(tint).border(1.dp, c.grid, shape).clickable(d != null, onClick = open).padding(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().height(13.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${date.dayOfMonth}", color = c.soft, fontSize = 10.sp, lineHeight = 12.sp)
            MoonFace(remember(date) { Moon.ahead(date.atTime(12, 0).atZone(zone).toEpochSecond()) }, south, Modifier.padding(start = 3.dp).size(if (quarter) 13.dp else 8.dp).alpha(if (quarter) 1f else 0.45f)); Spacer(Modifier.weight(1f))
            if (d != null && d.strikes > 0) Text("\u26A1${d.strikes.toInt()}", color = c.ink, fontSize = 9.sp, lineHeight = 12.sp)
        }
        if (d == null) return@Column
        Text(d.high(), color = c.s2, maxLines = 1, fontSize = 13.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold)
        Text(d.low(), color = c.s1, maxLines = 1, fontSize = 13.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth()) {
            Climate.normals?.off(d)?.let { Text(Show.GAP.off(it).removeSuffix(Show.GAP.unit), color = if (it > Climate.close) c.s2 else if (it < -Climate.close) c.s1 else c.soft, fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
            Spacer(Modifier.weight(1f))
            Text(if (d.rain >= 0.005f) Show.RAIN.n(d.rain, 2) + if (Units.metric) "" else "\"" else "", color = c.s3, fontSize = 9.sp, lineHeight = 11.sp, maxLines = 1)
        }
        Canvas(Modifier.fillMaxWidth().weight(1f)) {
            if (cell == null || r == null) return@Canvas
            val lineH = size.height * 0.68f; val x = { t: Long -> size.width * (t - d.start) / (d.end - d.start) }
            val y = { v: Float -> lineH * (1 - (v - lo) / (hi - lo).coerceAtLeast(1f)) }
            sun?.nights?.forEach { (a, b) -> drawRect(night, Offset(x(a), 0f), Size(x(b) - x(a), size.height)) }
            val temps = r[Field.TEMP]
            val slice = FloatArray(cell.to - cell.from) { temps[cell.from + it] }
            drawPath(linePath(r.t.copyOfRange(cell.from, cell.to), slice, x, y), c.ink, style = Stroke(1.dp.toPx()))
            val bar = size.height - lineH
            cell.rainByHour.forEachIndexed { hour, v ->
                if (v > 0.001f) { val bh = bar * (v / rainTop); drawRect(c.s3, Offset(size.width * hour / 24f, size.height - bh), Size(size.width / 28f, bh)) }
            }
        }
    }
}

private fun mean(v: FloatArray): Float? { var s = 0.0; var n = 0; for (x in v) if (!x.isNaN()) { s += x; n++ }; return if (n == 0) null else (s / n).toFloat() }
/** The rain of each hour of the day that starts at [start], from the running [total] of the readings [a] until [b]. A reading at 5:00 tells what fell before it, in the 4 o'clock hour. */
internal fun rainHours(t: LongArray, total: FloatArray, a: Int, b: Int, start: Long, early: BooleanArray? = null): FloatArray {
    val hours = FloatArray(24); var k = a - 1; while (k >= 0 && total[k].isNaN()) k--          // the last reading before may lack the counter
    var prev = if (k >= 0) total[k] else 0f
    for (i in a until b) if (!total[i].isNaN()) { if (early?.get(i) != true) hours[((t[i] - start - 1) / 3600).toInt().coerceIn(0, 23)] += total[i] - prev; prev = total[i] }
    // the last rain before midnight comes with the next day's first reading
    if (early != null) (b until t.size).firstOrNull { !total[it].isNaN() }?.let { if (early[it]) hours[23] += total[it] - prev }
    return hours
}
/** The rain of each hour of the day from [start] to [end], out of readings that may begin before it and go on after it. */
internal fun dayRain(r: Readings, start: Long, end: Long): FloatArray {
    fun index(t: Long) = r.t.binarySearch(t).let { if (it >= 0) it else -it - 1 }
    return rainHours(r.t, r.rainTotal, index(start), index(end), start, r.rainEarly)
}
/** The most rain in any stretch of [seconds], and when that stretch ended; null when it stayed dry. */
internal fun wettest(r: Readings, seconds: Long): Pair<Float, Long>? {
    val v = r.rainTotal; var a = 0; var before = 0f; var best = 0f; var at = 0L; var last = 0f
    for (i in v.indices) { if (v[i].isNaN()) continue; while (r.t[a] <= r.t[i] - seconds) { if (!v[a].isNaN()) before = v[a]; a++ }; if (v[i] > last && v[i] - before > best + 0.001f) { best = v[i] - before; at = r.t[i] }; last = v[i] }
    return if (best < 0.005f) null else best to at
}

@Composable
private fun Rows(rows: List<Pair<String, String>>) { val c = look(); rows.forEach { (k, v) -> Row(Modifier.fillMaxWidth().padding(top = 3.dp)) { Text(k, color = c.soft, fontSize = 13.sp, modifier = Modifier.weight(1f)); Text(v, color = c.ink, fontSize = 13.sp) } } }
private fun dust(q: Readings, f: Field) = mean(q[f])?.let { "Average PM2.5" to "${num(it, 1)} \u00B5g/m\u00B3" }
private fun carbon(q: Readings, f: Field): Pair<String, String>? { val v = q[f]; return v.indices.filter { !v[it].isNaN() }.maxByOrNull { v[it] }?.let { "Highest CO\u2082" to "${num(v[it], 0)} ppm (${Daily.dayOf(q.t[it], zone).format(short)})" } }

@Composable
private fun Summary(days: List<Day>, r: Readings?) {
    val c = look()
    fun on(text: String, d: Day) = "$text (${d.date.format(short)})"
    val whole = days.filter { it.whole }; val meterIn = Places.indoors(Places.METER)
    val rows = buildList {
        add("Days reporting" to "${days.size}")
        days.maxBy { it.tmax }.let { add("Highest" to "${it.high(1)} (${it.date.format(short)})") }
        days.minBy { it.tmin }.let { add("Lowest" to "${it.low(1)} (${it.date.format(short)})") }
        add("Average" to Show.TEMP((days.sumOf { it.tmean.toDouble() * it.n } / days.sumOf { it.n }).toFloat(), 1))
        Climate.normals?.let { n -> val b = n.balance(days); if (!b.mean.isNaN()) { add("Against the average" to Show.GAP.off(b.mean, 1)); add("Days against the average" to b.text) } }
        whole.filter { !it.lowOpen }.maxByOrNull { it.tmin }?.let { add("Warmest low" to on(Show.TEMP(it.tmin), it)) }
        whole.filter { !it.highOpen }.minByOrNull { it.tmax }?.let { add("Coolest high" to on(Show.TEMP(it.tmax), it)) }
        days.filter { !it.dmax.isNaN() }.maxByOrNull { it.dmax }?.let { add("Highest dew point" to on(Show.TEMP(it.dmax), it)) }
        days.filter { !it.dmin.isNaN() }.minByOrNull { it.dmin }?.let { add("Lowest dew point" to on(Show.TEMP(it.dmin), it)) }
        r?.let { q -> val dew = q[Field.DEW].filter { !it.isNaN() }; if (dew.isNotEmpty()) add("Average dew point" to Show.TEMP(dew.average().toFloat(), 1)) }
        if (days.any { !it.rain.isNaN() }) add("Rain" to "${rainSum(days)}${Show.RAIN.unit} on ${rainDays(days)}")
        r?.let { q -> for ((name, seconds) in listOf("Wettest hour" to 3600L, "Wettest 24 hours" to 86400L)) wettest(q, seconds)?.let { (v, t) -> add(name to "${Show.RAIN(v, 2)} (${Daily.dayOf(t, zone).format(short)})") } }
        r?.let { q -> mean(q[Field.RH])?.let { add("Average humidity" to "${num(it, 0)}%") }; mean(q[Field.WIND])?.let { add("Average wind" to Show.WIND(it, 1)) } }
        days.filter { !it.gust.isNaN() }.maxByOrNull { it.gust }?.let { add("Peak gust" to on(Show.WIND(it.gust), it)) }
        if (days.any { !it.strikes.isNaN() }) add("Lightning strikes" to "${days.sumOf { if (it.strikes.isNaN()) 0 else it.strikes.toInt() }}")
        days.filter { !it.near.isNaN() }.minByOrNull { it.near }?.let { add("Closest strike" to on(Show.FAR(it.near, 1), it)) }
        days.filter { !it.pmin.isNaN() }.let { p -> if (p.isNotEmpty()) { val lo = p.minBy { it.pmin }; val hi = p.maxBy { it.pmax }; add("Lowest pressure" to on(Show.PRESS(lo.pmin, 1), lo)); add("Highest pressure" to on(Show.PRESS(hi.pmax, 1), hi)) } }
        degreeKinds.forEach { v -> val x = days.map { it.degrees(v) }.filter { !it.isNaN() }; if (x.any { it > 0 }) add("${v.label} degree days" to Show.DAYS.n(x.sum()) + if (x.size < days.size) ", ${x.size} days" else "") }
        r?.let { q ->
            val s = q[Field.SOLAR]; var mj = 0.0
            if (s.all { it.isNaN() }) return@let
            for (i in 0 until q.size - 1) if (!s[i].isNaN()) mj += s[i] * minOf(q.t[i + 1] - q.t[i], 600L) / 1e6
            add("Solar energy" to "${num(mj.toFloat(), 0)} MJ/m\u00B2")
            Sun.sky?.let { k -> val part = whole.map { k.share(q, it.start, it.end) }.filter { !it.isNaN() }; if (part.isNotEmpty()) add("Sunshine" to "${num(part.average().toFloat(), 0)}% of a clear sky" + if (part.size < days.size) ", ${part.size} days" else "") }
        }
        days.filter { !it.solar.isNaN() }.maxByOrNull { it.solar }?.let { add("Strongest sun" to on("${num(it.solar, 0)} W/m\u00B2", it)) }
        days.filter { !it.uv.isNaN() }.maxByOrNull { it.uv }?.let { add("Highest UV index" to on(num(it.uv, 0), it)) }
        r?.let { q -> dust(q, Field.PM25)?.let { add(it) }; if (!meterIn) carbon(q, Field.CO2X)?.let { add(it) } }
    }
    val inside = r?.let { q -> listOfNotNull(mean(q[Field.TIN])?.let { "Average temperature" to Show.TEMP(it, 1) }, dust(q, Field.PM25IN), carbon(q, Field.CO2), if (meterIn) carbon(q, Field.CO2X)?.let { (k, v) -> "$k, meter" to v } else null) } ?: emptyList()
    Text("Month summary", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    if (days.any { it.lowOpen || it.highOpen }) Text("\u2264 or \u2265: readings are missing where the real low or high may have been.", color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
    Rows(rows)
    if (inside.isNotEmpty()) { Text("Indoors this month", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 12.dp)); Rows(inside) }
}

/** Every stored month, newest first; tap one for its calendar. */
@Composable
fun MonthList(h: Home, open: (YearMonth) -> Unit) {
    val c = look()
    val months = remember(h) { h.days.groupBy { YearMonth.from(it.date) }.toList() }
    PageList {
        items(months, key = { it.first.toString() }) { (month, days) ->
            val mean = remember(days) { (days.sumOf { it.tmean.toDouble() * it.n } / days.sumOf { it.n }).toFloat() }
            Card(Modifier.clickable { open(month) }) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(month.format(monthName), color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text(days.maxBy { it.tmax }.high(), color = c.s2, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text("  ${days.minBy { it.tmin }.low()}", color = c.s1, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                Climate.normals?.balance(days)?.takeIf { !it.mean.isNaN() }?.let { Text("${Show.GAP.off(it.mean, 1)} against the average \u00B7 ${it.text}", color = c.ink, fontSize = 12.sp) }
                val strikes = days.sumOf { if (it.strikes.isNaN()) 0 else it.strikes.toInt() }
                val gust = days.filter { !it.gust.isNaN() }.maxOfOrNull { it.gust } ?: Float.NaN
                Text("Average ${Show.TEMP(mean, 1)}" + (if (days.any { !it.rain.isNaN() }) " \u00B7 rain ${rainSum(days)}${Show.RAIN.unit} on ${rainDays(days)}" else "") + (if (gust.isNaN()) "" else " \u00B7 gust ${Show.WIND(gust)}") +
                    (if (strikes > 0) " \u00B7 \u26A1$strikes" else "") + (if (days.size < month.lengthOfMonth()) " \u00B7 ${days.size} days" else ""), color = c.soft, fontSize = 12.sp)
            }
        }
    }
}
