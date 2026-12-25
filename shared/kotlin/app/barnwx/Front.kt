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

/** What each front tile opens: the titles of the full panels. */
val groups = mapOf(
    "Temperature" to listOf("Temperature"), "Humidity" to listOf("Humidity"), "Wind" to listOf("Wind", "Wind direction"),
    "Pressure" to listOf("Pressure, sea level"), "Rain" to listOf("Rain"), "Sun" to listOf("Solar radiation", "UV index"),
    "Lightning" to listOf("Lightning strikes", "Strike distance"), "Indoor" to listOf("Indoor temperature", "Humidity"),
    "Porch" to listOf("Porch temperature", "Humidity"), "Air" to listOf("Fine particles, PM2.5", "Indoor PM10", "Indoor CO\u2082"),
)

/** One glance: the headline, the day's temperature, and a small graph per sensor. Sized to fit a phone without scrolling. */
@Composable
fun Front(h: Home, open: (String) -> Unit) {
    val c = look(); val r = h.now
    val temp = r.last(Field.TEMP); val feels = r.feels10.lastOrNull { !it.isNaN() } ?: Float.NaN
    val age by produceState(0L, h.last) { while (true) { value = (System.currentTimeMillis() / 1000 - h.last).coerceAtLeast(0) / 60; delay(30_000) } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth > 700.dp
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        Text("${num(temp, 1)}\u00B0", color = c.ink, fontSize = 72.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Row(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Stat(if (temp >= 80f) "Heat index" else if (feels != temp) "Wind chill" else "Feels like", "${num(feels, 1)}\u00B0")
            Stat("Dew point", "${num(r.last(Field.DEW), 1)}\u00B0")
            Stat("From yesterday", h.dayAgo?.let { val x = temp - it; "${if (x >= 0) "\u2191" else "\u2193"} ${num(abs(x), 1)}\u00B0" } ?: "-")
        }
        val ago = if (age < 60) "$age min ago" else if (age < 2880) "${age / 60} h ${age % 60} min ago" else "${age / 1440} days ago"
        val today = h.spans.firstOrNull { it.first == "today" }?.second
        Text((today?.let { "Today ${num(it.lo, 0)}\u00B0 to ${num(it.hi, 0)}\u00B0 \u00B7 " } ?: "") + "read $ago" + if (Live.busy) " \u00B7 updating" else if (Live.failed) " \u00B7 update failed, see Settings" else "", color = c.soft, fontSize = 12.sp,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
        Card(Modifier.clickable { open("Temperature") }) {
            Spark(r, listOf(r[Field.DEW] to c.s3, r[Field.TEMP] to c.s1), 5f, Modifier.fillMaxWidth().height(if (wide) 150.dp else 96.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("24 hours", color = c.soft, fontSize = 11.sp)
                Text("temperature and dew point", color = c.soft, fontSize = 11.sp)
            }
        }

        val pres = r[Field.PRES]; val j = nearest(r.t, h.last - 10800)
        val trend = if (j < 0 || pres[j].isNaN()) "" else (r.last(Field.PRES) - pres[j]).let { "${if (it >= 0) "\u2191" else "\u2193"} ${num(abs(it), 1)} in 3 h" }
        val rain = r.rainTotal.lastOrNull { !it.isNaN() } ?: Float.NaN
        val strikes = r.strikes.fold(0f) { a, x -> if (x.isNaN()) a else a + x }
        val dist = r.strikeDist.lastOrNull { !it.isNaN() }
        val aqi = r.last(Field.AQI)
        val tiles = listOf(
            Small("Wind", "${num(r.last(Field.WIND), 0)} mph", "${compass(r.last(Field.DIR))}, gust ${num(r.last(Field.GUST), 0)}", r[Field.GUST], 10f),
            Small("Humidity", "${num(r.last(Field.RH), 0)}%", "outdoor", r[Field.RH], 20f),
            Small("Pressure", num(r.last(Field.PRES), 0), trend, pres, 4f),
            Small("Rain", "${num(rain, 2)} in", "in 24 h", r.rainTotal, 0.2f),
            Small("Sun", num(r.last(Field.SOLAR), 0), "W/m\u00B2, UV ${num(r.last(Field.UV), 0)}", r[Field.SOLAR], 100f),
            Small("Lightning", strikes.toInt().toString(), dist?.let { "last ${num(it, 0)} mi" } ?: "none in 24 h", r.strikes, 5f),
            Small("Indoor", "${num(r.last(Field.TIN), 0)}\u00B0", "${num(r.last(Field.RHIN), 0)}% humidity", r[Field.TIN], 5f),
            Small("Porch", "${num(r.last(Field.T1), 0)}\u00B0", "${num(r.last(Field.RH1), 0)}% humidity", r[Field.T1], 5f),
            Small("Air", if (aqi.isNaN()) "-" else "AQI ${aqi.toInt()}", "CO\u2082 ${num(r.last(Field.CO2), 0)}", r[Field.PM25], 10f),
        )
        tiles.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { s ->
                    Card(Modifier.weight(1f).clickable { open(s.name) }) {
                        Text(s.name, color = c.soft, fontSize = 12.sp)
                        Text(s.value, color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text(s.note, color = c.soft, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spark(r, listOf(s.data to c.s1), s.least, Modifier.fillMaxWidth().padding(top = 4.dp).height(if (wide) 34.dp else 26.dp))
                    }
                }
            }
        }
        val low = listOf("outdoor" to Field.BOUT, "indoor" to Field.BIN, "porch" to Field.B1, "PM2.5" to Field.B25, "CO\u2082" to Field.BCO2).filter { r.last(it.second) < 1f }
        if (low.isNotEmpty()) Text("Low battery: ${low.joinToString { it.first }}", color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
    }
    }
}

private class Small(val name: String, val value: String, val note: String, val data: FloatArray, val least: Float)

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
