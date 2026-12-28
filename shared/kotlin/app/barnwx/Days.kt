package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter
import kotlin.math.abs

val dayName: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM yyyy")
private val shortDate = DateTimeFormatter.ofPattern("d MMM yyyy")
private fun signed(v: Float, dec: Int) = (if (v >= 0) "+" else "\u2212") + num(abs(v), dec)

/** What a day's numbers mean beside the other stored days. [days] is newest first. */
class DayContext(private val days: List<Day>) {
    private val byDay = days.associateBy { it.day }
    private val falls = days.map { it.d24 }.filter { it < 0 }.sorted()
    private val rises = days.map { it.d24 }.filter { it > 0 }.sortedDescending()

    fun dayBefore(d: Day): Day? = byDay[key(d.date.minusDays(1))]
    fun yearBefore(d: Day): Day? = byDay[key(d.date.minusYears(1))]
    private fun key(x: java.time.LocalDate) = x.year * 10000 + x.monthValue * 100 + x.dayOfMonth

    /** "coldest high since ..." when nothing in the 30 days before matched it; the longest-standing of the four. */
    private fun record(i: Int): String? {
        val d = days[i]
        if (!d.whole) return null
        class R(val text: String, val v: (Day) -> Float, val sign: Int, val unsure: Boolean = false)
        return listOf(R("coldest high", { it.tmax }, -1, d.highOpen), R("warmest high", { it.tmax }, 1), R("coldest low", { it.tmin }, -1), R("warmest low", { it.tmin }, 1, d.lowOpen)).filter { !it.unsure }.mapNotNull { q ->
            var j = i + 1
            while (j < days.size && !(days[j].whole && (q.v(days[j]) - q.v(d)) * q.sign >= 0)) j++
            val back = if (j < days.size) (d.date.toEpochDay() - days[j].date.toEpochDay()).toInt() else if (days.size - i > 180) Int.MAX_VALUE else 0
            if (back < 30) null else back to if (j < days.size) "${q.text} since ${days[j].date.format(shortDate)}" else "${q.text} since the station started"
        }.maxByOrNull { it.first }?.second
    }

    /** The largest 24-hour change in [r], and how many stored days had one at least that big. */
    fun rare(r: Readings): String? {
        if (r.raw != null) return null; val v = r.change ?: return null; val i = v.indices.filter { !v[it].isNaN() }.maxByOrNull { abs(v[it]) } ?: return null
        val all = days.filter { it.whole && !it.d24.isNaN() }; if (all.size < 30) return "Largest here ${signed(Show.GAP.to(v[i]), 1)}\u00B0 at ${stamp(r.t[i], r.to - r.from)}"
        return "Largest here ${signed(Show.GAP.to(v[i]), 1)}\u00B0 at ${stamp(r.t[i], r.to - r.from)}. ${all.count { abs(it.d24) >= abs(v[i]) }} of ${all.size} stored days had a rise or fall at least that big."
    }

    fun lines(i: Int): List<String> {
        val d = days[i]; val out = ArrayList<String>()
        record(i)?.let { out += it.replaceFirstChar(Char::uppercase) }
        if (abs(d.d24) >= 20f) {
            val list = if (d.d24 < 0) falls else rises
            val rank = list.indexOfFirst { if (d.d24 < 0) it >= d.d24 else it <= d.d24 } + 1
            out += "24-hour change ${signed(Show.GAP.to(d.d24), 1)}\u00B0 (${clockTime(d.d24T)}), ${ordinal(rank)} largest ${if (d.d24 < 0) "fall" else "rise"}"
        }
        if (d.lowOpen || d.highOpen) out += "Readings are missing where the " + (if (!d.highOpen) "low may have been lower" else if (!d.lowOpen) "high may have been higher" else "low or high may have been")
        yearBefore(d)?.let { out += "A year earlier: ${it.high()} / ${it.low()}" }
        return out
    }
    private fun ordinal(n: Int) = "$n" + if (n % 100 in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
}

private fun facts(d: Day, n: Normals?, sun: Float): List<Pair<String, String>> = buildList {
    if (n != null) add("Average" to "${Show.TEMP(n.high(d.date))} / ${Show.TEMP(n.low(d.date))}" + (n.off(d)?.let { ", this day " + if (abs(it) < 0.5f) "near it" else "${Show.GAP(abs(it), 1)} ${if (it > 0) "above" else "below"}" } ?: ""))
    d.degreeText()?.let { add("Deg. days" to it) }
    areaFact(d, Area.gaps)?.let { add("Area" to it) }
    if (!d.dmin.isNaN()) add("Moisture" to "dew point ${Show.TEMP.n(d.dmin)} to ${Show.TEMP(d.dmax)}, RH ${num(d.rhmin, 0)} to ${num(d.rhmax, 0)}%, vapor ${num(d.vapor, 1)} hPa" + (Climate.dew?.off(d)?.let { ", " + if (abs(it) < 0.5f) "near normal" else "${Show.GAP(abs(it))} ${if (it > 0) "more humid" else "drier"} than normal" } ?: ""))
    if (!d.gust.isNaN()) add("Wind" to "gust ${Show.WIND(d.gust)}${if (d.gust > 0) " at ${clockTime(d.gustT)}" else ""}, mean ${Show.WIND.n(d.wmean, 1)}, from ${compass(d.wdir)}")
    if (!d.pmin.isNaN()) add("Pressure" to "${Show.PRESS.n(d.pmin, 1)} to ${Show.PRESS(d.pmax, 1)}" + if (d.dp3.isNaN()) "" else ", most in 3 h ${signed(Show.PRESS.to(d.dp3), Show.PRESS.dec(1))}")
    if (d.gaugeOff) add("Rain" to "unknown, the gauge was not working") else if (!d.rain.isNaN()) add("Rain" to if (d.rain > 0) Show.RAIN(d.rain, 2) + (if (d.wet > 5) ", longest spell ${if (d.wet >= 60) "${d.wet / 60} h ${d.wet % 60} min" else "${d.wet} min"}" else "") else "none")
    listOfNotNull(if (d.solar.isNaN()) null else "peak ${num(d.solar, 0)} W/m\u00B2", if (d.uv.isNaN()) null else "UV ${num(d.uv, 0)}", if (sun.isNaN()) null else "${num(sun, 0)}% of a clear sky").let { if (it.isNotEmpty()) add("Sun" to it.joinToString()) }
    if (!d.strikes.isNaN()) add("Lightning" to if (d.strikes > 0) "${d.strikes.toInt()} strikes" + (if (d.near.isNaN()) "" else ", nearest ${Show.FAR(d.near)}") else "none")
}

@Composable
fun DayCard(d: Day, index: Int, ctx: DayContext, pts: Readings?, night: Night?, open: () -> Unit) {
    val c = look()
    val sun = remember(pts, d, Sun.sky) { if (pts == null || !d.whole) Float.NaN else Sun.sky?.share(pts, d.start, d.end) ?: Float.NaN }
    val facts = remember(d, Climate.normals, Climate.dew, Area.gaps, sun) { facts(d, Climate.normals, sun) }; val dark = remember(night) { night?.facts().orEmpty() }
    val lines = remember(d, ctx) { ctx.lines(index) }
    val before = remember(d, ctx) { ctx.dayBefore(d) }
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(RoundedCornerShape(12.dp)).background(c.card).then(if (c.card == c.page) Modifier.border(1.dp, c.grid, RoundedCornerShape(12.dp)) else Modifier).clickable(onClick = open).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(d.date.format(dayName), color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (!d.whole) Text("  ${if (index == 0) "so far" else "part of the day missing"}", color = c.soft, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            if (d.midnightHigh && d.whole) Text("high at midnight", color = c.ink, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(c.grid).padding(horizontal = 6.dp, vertical = 2.dp))
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Extreme("High", d.high(1), d.tmaxT, Modifier.width(80.dp)); Extreme("Low", d.low(1), d.tminT, Modifier.width(80.dp))
            Spark(pts, d, Modifier.weight(1f).height(54.dp))
        }
        Text("Mean ${Show.TEMP(d.tmean, 1)}" + if (before != null && d.whole && before.whole) ", ${signed(Show.GAP.to(d.tmean - before.tmean), 1)}\u00B0 from the day before" else "", color = c.soft, fontSize = 12.sp)
        Spacer(Modifier.height(4.dp))
        (facts + dark).forEach { (k, v) -> Row { Text(k, Modifier.width(68.dp), color = c.soft, fontSize = 12.sp); Text(v, color = c.ink, fontSize = 12.sp) } }
        if (lines.isNotEmpty()) Spacer(Modifier.height(4.dp))
        lines.forEach { Text(it, color = c.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
    }
}

@Composable
private fun Extreme(label: String, v: String, t: Long, modifier: Modifier) {
    val c = look()
    Column(modifier) { Text("$label ${clockTime(t)}", color = c.soft, fontSize = 10.sp, maxLines = 1); Text(v, color = c.ink, fontSize = 22.sp, maxLines = 1) }
}

/** The day's temperature (blue) and dew point (green), midnight to midnight. */
@Composable
private fun Spark(r: Readings?, d: Day, modifier: Modifier) {
    val c = look()
    Canvas(modifier) {
        if (r == null || r.size < 2) return@Canvas
        val lo = minOf(d.tmin, if (d.dmin.isNaN()) d.tmin else d.dmin) - 1f; val hi = d.tmax + 1f
        val x = { t: Long -> size.width * (t - d.start) / (d.end - d.start) }; val y = { v: Float -> size.height * (1 - (v - lo) / (hi - lo)) }
        drawPath(linePath(r.t, r[Field.DEW], x, y), c.s3, style = Stroke(1.dp.toPx()))
        drawPath(linePath(r.t, r[Field.TEMP], x, y), c.s1, style = Stroke(1.5.dp.toPx()))
    }
}
