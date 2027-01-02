package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs

/** A place with a thermometer. */
private class Spot(val key: String, val temp: Field, val feels: Field, val dew: Field, val name: () -> String)
private fun spots() = listOf(Spot("temp", Field.TEMP, Field.FEELS, Field.DEW) { "Outdoor" }, Spot("in", Field.TIN, Field.FEELSIN, Field.DEWIN) { "Indoor" }) +
    (1..10).map { n -> Spot("temp$n", Field.T[n - 1], Field.FEELSS[n - 1], Field.DEWS[n - 1]) { Names.of("temp", n) } }

/** One glance: the headline, the day's temperature, and a small graph per sensor. Sized to fit a phone without scrolling. */
@Composable
fun Front(h: Home, settings: () -> Unit, alerts: () -> Unit = settings, open: (String) -> Unit) {
    val c = look(); val r = h.now
    // the headline is the outdoor sensor; without one, the first thermometer there is
    val spot = remember(h) { spots().firstOrNull { it.temp in h.seen } ?: spots()[0] }; val out = spot.temp == Field.TEMP
    val temp = r.last(spot.temp); val feels = if (out) r.feels10.lastOrNull { !it.isNaN() } ?: Float.NaN else r.last(spot.feels)
    val age by produceState((System.currentTimeMillis() / 1000 - h.now.t.last()).coerceAtLeast(0) / 60, h.now) { while (true) { value = (System.currentTimeMillis() / 1000 - h.now.t.last()).coerceAtLeast(0) / 60; delay(30_000) } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth > 700.dp
    val warm = spot.temp in h.seen                         // a station can do without any thermometer
    val (inside, outside) = (tiles(r, h.seen) + Own.tiles(r, h.seen, Cards.saved)).partition { Places.tile(it.key) }; val tiles = outside + remember(h) { degreeTiles(h) } + inside; val ready = remember(Live.asked) { Live.ready(h.db.sql) }
    // every card there is, in the order they come by themselves
    val names = LinkedHashMap<String, String>().apply { if (warm) put(Cards.GRAPH, "Temperature, last 24 hours"); if (compared(h.seen)) put(Cards.OTHERS, "Yours beside others"); if (ready) put(Cards.TODAY, "Today: forecast, alerts, radar"); if (SixWeeks.told) put(Cards.WEEKS, "Last six weeks")
        (tiles - inside.toSet()).forEach { put(it.key, it.name) }; put(Cards.SUN, "Sun and moon"); if (inside.isNotEmpty()) put(Cards.INDOORS, "Heading: Indoors"); inside.forEach { put(it.key, it.name) } }
    var arranging by rememberSaveable { mutableStateOf(false) }
    if (arranging) { Page { Arrange(h.db.sql, names, remember(h) { Sense.all(h.seen) }) { arranging = false } }; return@BoxWithConstraints }
    Page {
        val usual = Climate.dew?.let { it to Daily.dayOf(r.t.last(), zone) }
        if (warm) {
            if (!out) Text(spot.name(), color = c.soft, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            val now = if (out && age <= 30) outdoor(temp, if (feels.isNaN()) temp else feels) else null
            Text(Show.TEMP(temp, 1), color = now?.tone?.ink() ?: c.ink, fontSize = 64.sp, lineHeight = 66.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            now?.let { Text(it.word, color = it.tone.ink(), fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp).background(it.tone.wash(), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 2.dp)) }
            Row(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Stat(if (temp >= 80f) "Heat index" else if (out && feels != temp) "Wind chill" else "Feels like", Show.TEMP(feels, 1))
                Stat("Dew point", Show.TEMP(r.last(spot.dew), 1), if (out) usual?.let { (n, day) -> "usual ${Show.TEMP.n(n.low(day))} to ${Show.TEMP(n.high(day))}" } else null)
                Stat("From yesterday", h.dayAgo?.let { val x = temp - it; "${if (x >= 0) "\u2191" else "\u2193"} ${Show.GAP(abs(x), 1)}" } ?: "-")
            }
        }
        val ago = if (age < 1) "just now" else if (age < 60) "$age min ago" else if (age < 2880) "${age / 60} h ${age % 60} min ago" else "${age / 1440} days ago"
        val normal = Climate.normals?.let { n -> h.days.firstOrNull()?.date?.let { " (average ${Show.TEMP(n.low(it))} to ${Show.TEMP(n.high(it))})" } }
        val today = h.spans.firstOrNull { it.first == "today" }?.second
        Text((today?.let { "Today ${Show.TEMP(it.lo)} to ${Show.TEMP(it.hi)}${normal ?: ""} \u00B7 " } ?: "") + "read $ago" + if (Live.busy) " \u00B7 updating" else if (Live.failed) " \u00B7 update failed, see Settings" else if (Live.left > 0) " \u00B7 ${Live.left} older days to fill in" else "", color = c.soft, fontSize = 12.sp,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
        UpdateCard()
        SixWeeksKeep(h)
        GaugeWarning { open("drought") }

        WatchCard(h, alerts)
        val leak = leaks(r, h.seen)
        if (leak.isNotEmpty()) Card(Modifier.clickable { open("leak") }) { Text("Water leak: ${leak.joinToString { leakName(it) }}", color = c.s2, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        // anything the station sent within the last day that could not be used
        val lost = Unused.list.filter { it.t > h.last - 86400 }
        if (lost.isNotEmpty()) Card {
            Text(if (lost.any { it.why != Unused.UNKNOWN }) "Error: some values could not be read" else if (lost.size == 1) "New sensor: BarnWX does not know this one yet" else "New sensors: BarnWX does not know these yet", color = c.s2, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            lost.take(4).forEach { Text(if (it.why == Unused.UNKNOWN) it.name + " = " + it.value.ifEmpty { "(not a number)" } else it.text, color = c.ink, fontSize = 12.sp) }
            if (lost.size > 4) Text("All of them are listed in Settings", color = c.soft, fontSize = 12.sp)
        }
        val sky = skyPlace(h.db.sql); val date = remember(age) { LocalDate.now(zone) }; val by = tiles.associateBy { it.key }
        val cards = remember(names, Cards.saved) { Cards.order(Cards.saved, names.keys.toList()).filter { it.key in names && !it.hidden } }.let { l -> l.filterIndexed { i, o -> o.key != Cards.INDOORS || l.getOrNull(i + 1)?.key?.let(Places::tile) == true } }          // a heading needs something under it
        Board(cards.map(Cards::span)) { cards.forEach { o -> key(o.key) { Column { when (o.key) {
            Cards.GRAPH -> Card(Modifier.clickable { open(spot.key) }) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    listOf("Temperature" to c.s1, "Dew point" to c.s3).forEach { (name, color) ->
                        Canvas(Modifier.size(8.dp)) { drawCircle(color) }
                        Text(" $name   ", color = c.soft, fontSize = 11.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    Text("${Show.TEMP.short}, last 24 hours", color = c.soft, fontSize = 11.sp)
                }
                LastDay(r, listOf(r[spot.dew] to c.s3, r[spot.temp] to c.s1), 5f, Modifier.fillMaxWidth().height((if (wide) 170.dp else 112.dp) * (if (o.size == 4) 1.7f else 1f)))
            }
            Cards.OTHERS -> BesideCard(h, (if (wide) 170.dp else 112.dp) * (if (o.size == 4) 1.7f else 1f)) { open(OTHERS) }
            Cards.TODAY -> TodayCard(h.db.sql, r)
            Cards.WEEKS -> SixWeeksCard { open("drought") }
            Cards.SUN -> SunMoonCard(date, sky, true)
            Cards.INDOORS -> Text("Indoors", color = c.soft, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
            else -> by[o.key]?.let { s ->
                val now = remember(h.now, age) { condition(s.key, r, System.currentTimeMillis() / 1000) }; val big = o.size == 3
                Card(Modifier.combinedClickable(onLongClickLabel = "Arrange cards", onLongClick = { arranging = true }) { open(s.key) }, now?.tone?.wash() ?: Color.Transparent) {
                    Row { Text(s.name, color = c.soft, fontSize = 12.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)); now?.let { Text(it.word, color = it.tone.ink(), fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1) } }
                    Text(s.value, color = c.ink, fontSize = if (big) 28.sp else 20.sp, lineHeight = if (big) 32.sp else 24.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    Text(if (s.key == "rh") usual?.let { (n, day) -> n.word(r.last(Field.DEW), day) } ?: s.note else s.note, color = c.soft, fontSize = 11.sp, lineHeight = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.graph, color = c.soft, fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    val small = Modifier.fillMaxWidth().height((if (wide) 56.dp else 42.dp) * (if (big) 2f else 1f))
                    if (s.bars) DayBars(s.data, s.least, small, s.say) else Spark(r, listOf(s.data to c.s1), s.least, s.say, small)
                }
            }
        } } } } }
        remember(h) { if (Airport.home(h.db.sql) != null) null else Backup.due(h.db.sql, h.days.size) }?.let { Text(it, color = c.soft, fontSize = 13.sp, modifier = Modifier.clickable(onClick = settings).padding(8.dp)) }
        val low = batteries(r, h.seen).filter { it.second == true }
        if (low.isNotEmpty()) Text("Low battery: ${low.joinToString { it.first }}", color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
        FlowRow { Text("Arrange cards", color = c.s1, fontSize = 13.sp, modifier = Modifier.clickable { arranging = true }.padding(horizontal = 8.dp, vertical = 14.dp))
            if (Field.TEMP in h.seen && !compared(h.seen)) Text("Compare with another place", color = c.s1, fontSize = 13.sp, modifier = Modifier.clickable { open(OTHERS) }.padding(horizontal = 8.dp, vertical = 14.dp)) }
    }
    }
}

@Composable
private fun Stat(label: String, value: String, note: String? = null) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) { Text(label, fontSize = 12.sp, color = look().soft); Text(value, fontSize = 18.sp, color = look().ink, fontWeight = FontWeight.Medium); note?.let { Text(it, fontSize = 11.sp, color = look().soft) } }
}

/** Temperatures over the past 24 hours, on the same scale and with the same times as on the Graphs page. */
@Composable
internal fun LastDay(r: Readings, lines: List<Pair<FloatArray, Color>>, least: Float, modifier: Modifier) {
    val c = look(); val measurer = rememberTextMeasurer(); val style = TextStyle(fontSize = 11.sp, color = c.soft)
    val scale = remember(r, least) { scaleOf(lines.map { it.first }, least, show = Show.TEMP) }; val hours = remember(r) { axis(r.from, r.to) }
    if (scale == null) { Text("No readings in 24 hours", modifier, color = c.soft, fontSize = 11.sp); return }
    Canvas(modifier) {
        val left = Beside.toPx(); val top = Above.toPx(); val h = size.height - top - Under.toPx()
        val x = { t: Long -> left + (size.width - left) * (t - r.from) / (r.to - r.from) }; val y = { v: Float -> top + h * (1 - scale.up(v)) }
        levels(measurer, style, c.grid, scale.marks, left, y, say = scale::say); times(measurer, style, c.grid, hours, left, top, top + h, x)
        lines.forEach { (a, col) -> drawPath(linePath(r.t, a, x, y), col, style = Stroke(1.5.dp.toPx())) }
    }
}

/** A tile's lines, at least [least] tall: the highest and lowest values are written beside where they are, with a line at noon and midnight. */
@Composable
private fun Spark(r: Readings, lines: List<Pair<FloatArray, Color>>, least: Float, say: (Float) -> String, modifier: Modifier) {
    val c = look(); val measurer = rememberTextMeasurer(); val style = TextStyle(fontSize = 9.sp, color = c.soft)
    Canvas(modifier) {
        var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
        for ((a, _) in lines) for (v in a) if (!v.isNaN()) { if (v < lo) lo = v; if (v > hi) hi = v }
        if (lo > hi) { drawText(measurer.measure("No readings in 24 hours", style, maxLines = 2, constraints = Constraints(maxWidth = size.width.toInt()))); return@Canvas }
        val top = hi; val bottom = lo
        if (hi - lo < least) { if (lo == 0f) hi = least else { val m = (hi + lo) / 2; lo = m - least / 2; hi = m + least / 2 } }
        val marks = listOf(top, bottom).distinctBy(say)
        val texts = marks.map { it to measurer.measure(say(it), style) }
        val gap = 4.dp.toPx(); val left = texts.maxOf { it.second.size.width } + gap; val line = texts[0].second.size.height.toFloat()
        val y0 = line / 2; val h = size.height - line * 1.5f - 1.dp.toPx(); val thin = 1.dp.toPx()
        val x = { t: Long -> left + (size.width - left) * (t - r.from) / (r.to - r.from) }; val y = { v: Float -> y0 + h * (1 - (v - lo) / (hi - lo)) }
        var above = -line
        texts.sortedByDescending { it.first }.forEach { (v, m) ->
            drawLine(c.grid, Offset(left, y(v)), Offset(size.width, y(v)), thin)
            val at = maxOf(y(v) - line / 2, above + line * 0.85f)              // two values close together stay readable
            drawText(m, topLeft = Offset(left - gap - m.size.width, at)); above = at
        }
        var free = 0f
        var z = Instant.ofEpochSecond(r.from).atZone(zone).toLocalDate().atStartOfDay()
        while (true) {
            val t = z.atZone(zone).toEpochSecond(); z = z.plusHours(12)
            if (t > r.to) break
            if (t < r.from) continue
            drawLine(c.grid, Offset(x(t), y0), Offset(x(t), y0 + h), thin)
            val m = measurer.measure(hourName(t), style); val at = (x(t) - m.size.width / 2f).coerceIn(minOf(left, size.width - m.size.width), size.width - m.size.width)
            if (at >= free) { drawText(m, topLeft = Offset(at, size.height - line)); free = at + m.size.width + gap }
        }
        lines.forEach { (a, col) -> drawPath(linePath(r.t, a, x, y), col, style = Stroke(1.5.dp.toPx())) }
    }
}
