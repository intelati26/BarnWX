package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.Instant
import kotlin.math.abs

/** A place with a thermometer. */
private class Spot(val key: String, val temp: Field, val feels: Field, val dew: Field, val name: () -> String)
private fun spots() = listOf(Spot("temp", Field.TEMP, Field.FEELS, Field.DEW) { "Outdoor" }, Spot("in", Field.TIN, Field.FEELSIN, Field.DEWIN) { "Indoor" }) +
    (1..10).map { n -> Spot("temp$n", Field.T[n - 1], Field.FEELSS[n - 1], Field.DEWS[n - 1]) { Names.of("temp", n) } }

/** One glance: the headline, the day's temperature, and a small graph per sensor. Sized to fit a phone without scrolling. */
@Composable
fun Front(h: Home, open: (String) -> Unit) {
    val c = look(); val r = h.now
    // the headline is the outdoor sensor; without one, the first thermometer there is
    val spot = remember(h) { spots().firstOrNull { it.temp in h.seen } ?: spots()[0] }; val out = spot.temp == Field.TEMP
    val temp = r.last(spot.temp); val feels = if (out) r.feels10.lastOrNull { !it.isNaN() } ?: Float.NaN else r.last(spot.feels)
    val age by produceState(0L, h.last) { while (true) { value = (System.currentTimeMillis() / 1000 - h.last).coerceAtLeast(0) / 60; delay(30_000) } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth > 700.dp
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        val warm = spot.temp in h.seen                         // a station can do without any thermometer
        if (warm) {
            if (!out) Text(spot.name(), color = c.soft, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Text("${num(temp, 1)}\u00B0", color = c.ink, fontSize = 72.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Row(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Stat(if (temp >= 80f) "Heat index" else if (out && feels != temp) "Wind chill" else "Feels like", "${num(feels, 1)}\u00B0")
                Stat("Dew point", "${num(r.last(spot.dew), 1)}\u00B0")
                Stat("From yesterday", h.dayAgo?.let { val x = temp - it; "${if (x >= 0) "\u2191" else "\u2193"} ${num(abs(x), 1)}\u00B0" } ?: "-")
            }
        }
        val ago = if (age < 60) "$age min ago" else if (age < 2880) "${age / 60} h ${age % 60} min ago" else "${age / 1440} days ago"
        val today = h.spans.firstOrNull { it.first == "today" }?.second
        Text((today?.let { "Today ${num(it.lo, 0)}\u00B0 to ${num(it.hi, 0)}\u00B0 \u00B7 " } ?: "") + "read $ago" + if (Live.busy) " \u00B7 updating" else if (Live.failed) " \u00B7 update failed, see Settings" else "", color = c.soft, fontSize = 12.sp,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
        if (warm) Card(Modifier.clickable { open(spot.key) }) {
            Spark(r, listOf(r[spot.dew] to c.s3, r[spot.temp] to c.s1), 5f, Modifier.fillMaxWidth().height(if (wide) 150.dp else 96.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("24 hours", color = c.soft, fontSize = 11.sp)
                Text("temperature and dew point", color = c.soft, fontSize = 11.sp)
            }
        }

        val leak = leaks(r, h.seen)
        if (leak.isNotEmpty()) Card(Modifier.clickable { open("leak") }) { Text("Water leak: ${leak.joinToString { leakName(it) }}", color = c.s2, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        // anything the station sent within the last day that could not be used
        val lost = Unused.list.filter { it.t > h.last - 86400 }
        if (lost.isNotEmpty()) Card {
            Text(if (lost.size == 1) "Error: a value was not used" else "Error: ${lost.size} values were not used", color = c.s2, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            lost.take(4).forEach { Text(it.text, color = c.ink, fontSize = 12.sp) }
            if (lost.size > 4) Text("All of them are listed in Settings", color = c.soft, fontSize = 12.sp)
        }
        val tiles = tiles(r, h.seen)
        tiles.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { s ->
                    Card(Modifier.weight(1f).clickable { open(s.key) }) {
                        Text(s.name, color = c.soft, fontSize = 12.sp)
                        Text(s.value, color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text(s.note, color = c.soft, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spark(r, listOf(s.data to c.s1), s.least, Modifier.fillMaxWidth().padding(top = 4.dp).height(if (wide) 34.dp else 26.dp))
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        val low = batteries(r, h.seen).filter { it.second == true }
        if (low.isNotEmpty()) Text("Low battery: ${low.joinToString { it.first }}", color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
    }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) { Text(label, fontSize = 12.sp, color = look().soft); Text(value, fontSize = 18.sp, color = look().ink, fontWeight = FontWeight.Medium) }
}

/** Lines with no axes, all on one scale at least [least] tall. */
@Composable
private fun Spark(r: Readings, lines: List<Pair<FloatArray, Color>>, least: Float, modifier: Modifier) {
    Canvas(modifier) {
        var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
        for ((a, _) in lines) for (v in a) if (!v.isNaN()) { if (v < lo) lo = v; if (v > hi) hi = v }
        if (lo > hi) return@Canvas
        if (hi - lo < least) { if (lo == 0f) hi = least else { val m = (hi + lo) / 2; lo = m - least / 2; hi = m + least / 2 } }
        val x = { t: Long -> size.width * (t - r.from) / (r.to - r.from) }; val y = { v: Float -> 2f + (size.height - 4f) * (1 - (v - lo) / (hi - lo)) }
        lines.forEach { (a, col) -> drawPath(linePath(r.t, a, x, y), col, style = Stroke(1.5.dp.toPx())) }
    }
}
