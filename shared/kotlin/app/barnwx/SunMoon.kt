package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.*

/** Where the moon is, by the short formulas of the Astronomical Almanac: good to about a third of a degree, or two minutes of its rising. */
object Moon {
    private fun s(a: Double, b: Double, t: Double) = sin(Math.toRadians(a + b * t)); private fun c(a: Double, b: Double, t: Double) = cos(Math.toRadians(a + b * t))
    private fun century(t: Long) = (t / 86400.0 + 2440587.5 - 2451545.0) / 36525.0
    /** Along the sun's path and above it, in degrees. */
    private fun along(t: Long): Double { val k = century(t)
        return 218.32 + 481267.881 * k + 6.29 * s(135.0, 477198.87, k) - 1.27 * s(259.3, -413335.36, k) + 0.66 * s(235.7, 890534.22, k) + 0.21 * s(269.9, 954397.74, k) - 0.19 * s(357.5, 35999.05, k) - 0.11 * s(186.5, 966404.03, k) }
    private fun above(t: Long): Double { val k = century(t); return 5.13 * s(93.3, 483202.02, k) + 0.28 * s(228.2, 960400.89, k) - 0.28 * s(318.3, 6003.15, k) - 0.17 * s(217.6, -407332.21, k) }

    /** Its height over the horizon in degrees, 0 when its upper edge is on it: how near the moon is, its size and the bending of light are in that. */
    fun height(t: Long, lat: Double, lon: Double): Double {
        val k = century(t); val l = Math.toRadians(along(t)); val b = Math.toRadians(above(t)); val e = Math.toRadians(23.439 - 0.013 * k)
        val x = cos(b) * cos(l); val y = cos(e) * cos(b) * sin(l) - sin(e) * sin(b); val z = sin(e) * cos(b) * sin(l) + cos(e) * sin(b)
        val turn = Math.toRadians((280.46062 + 360.98564737 * (t / 86400.0 + 2440587.5 - 2451545.0) + lon) % 360); val p = Math.toRadians(lat)
        val up = Math.toDegrees(asin((sin(p) * z + cos(p) * sqrt(x * x + y * y) * cos(turn - atan2(y, x))).coerceIn(-1.0, 1.0)))
        val near = 0.9508 + 0.0518 * c(135.0, 477198.87, k) + 0.0095 * c(259.3, -413335.36, k) + 0.0078 * c(235.7, 890534.22, k) + 0.0028 * c(269.9, 954397.74, k)
        return up - 0.7275 * near + 0.5667
    }
    /** How far it is ahead of the sun, 0 to 360 degrees: 0 is new, 180 full. */
    fun ahead(t: Long) = (along(t) - Math.toDegrees(Sun.along(t))).mod(360.0)
    /** The part of its face that is lit, 0 to 1. */
    fun lit(t: Long) = (1 - cos(Math.toRadians(above(t))) * cos(Math.toRadians(ahead(t)))) / 2
    /** The first time after [t] when it is [at] degrees ahead. */
    fun next(t: Long, at: Double): Long {
        var x = t + ((at - ahead(t)).mod(360.0) / 360 * 29.530588 * 86400).toLong()
        repeat(6) { x += (((at - ahead(x) + 180).mod(360.0) - 180) / 360 * 29.530588 * 86400).toLong() }
        return if (x > t) x else next(t + 86400, at)
    }
    internal val quarters = listOf("New moon", "First quarter", "Full moon", "Last quarter")
    private val between = listOf("Waxing crescent", "Waxing gibbous", "Waning gibbous", "Waning crescent")
    /** Its name on a day: new, full or a quarter on the day it is that. */
    fun name(from: Long, to: Long): String = quarters.indices.firstOrNull { next(from - 1, it * 90.0) < to }?.let { quarters[it] } ?: between[(ahead(from) / 90).toInt() % 4]
}

/** The sun and moon over one place on one day: times are null when there is none that day, and [up] is where the sun stays when it neither rises nor sets. */
class SunMoon(val date: LocalDate, lat: Double, lon: Double, zone: ZoneId) {
    private val from = date.atStartOfDay(zone).toEpochSecond(); private val to = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
    private val sun = crossings(from, to) { Sun.height(it, lat, lon) + 0.833 }; private val moon by lazy { crossings(from, to) { Moon.height(it, lat, lon) } }
    val sunrise = sun.first; val sunset = sun.second; val moonrise get() = moon.first; val moonset get() = moon.second
    val up = Sun.height((from + to) / 2, lat, lon) > -0.833
    /** Seconds of daylight. */
    val light: Long = when { sunrise != null && sunset != null -> (sunset - sunrise).let { if (it > 0) it else to - from + it }; sunrise != null -> to - sunrise; sunset != null -> sunset - from; up -> to - from; else -> 0 }

    /** The dark stretches of the day, in seconds of the clock. */
    val nights: List<Pair<Long, Long>> = when { sunrise != null && sunset != null -> if (sunrise < sunset) listOf(from to sunrise, sunset to to) else listOf(sunset to sunrise)
        sunrise != null -> listOf(from to sunrise); sunset != null -> listOf(sunset to to); up -> emptyList(); else -> listOf(from to to) }

    companion object {
        /** When [height] goes up through 0 and when down, to the second; the first of each. */
        fun crossings(from: Long, to: Long, height: (Long) -> Double): Pair<Long?, Long?> {
            var rise: Long? = null; var set: Long? = null; var a = from; var ha = height(a)
            while (a < to) { val b = min(a + 600, to); val hb = height(b)
                if (ha < 0 != hb < 0) { var x = a; var y = b; while (y - x > 1) { val m = (x + y) / 2; if (height(m) < 0 == ha < 0) x = m else y = m }; if (y < to) { if (ha < 0) { if (rise == null) rise = y } else if (set == null) set = y } }
                a = b; ha = hb }
            return rise to set
        }
    }
}

/** Where the sun and moon are worked out for: the long-term station chosen, near enough for a minute or two, so that the position of the house is not needed; or the airport. Null without either. */
@Composable
fun skyPlace(db: Sql): Pair<Double, Double>? = remember(db, Climate.normals) { Climate.place ?: Airport.home(db)?.let { it.lat to it.lon } }

private fun span(s: Long) = ((s + 30) / 60).let { "${it / 60} h ${it % 60} min" }

/** Sunrise, sunset and the moon on [date]. Without a [place] there is only the moon's phase, which is the same everywhere. */
@Composable
fun SunMoonCard(date: LocalDate, place: Pair<Double, Double>?, /** Whether to say when the moon is next new and full. */ ahead: Boolean) {
    val c = look(); val noon = date.atTime(12, 0).atZone(zone).toEpochSecond(); val south = (place?.first ?: 1.0) < 0
    val s = remember(date, place) { place?.let { (lat, lon) -> SunMoon(date, lat, lon, zone) to SunMoon(date.minusDays(1), lat, lon, zone) } }
    val phase = remember(date) { Moon.name(date.atStartOfDay(zone).toEpochSecond(), date.plusDays(1).atStartOfDay(zone).toEpochSecond()) }
    Card { Row(verticalAlignment = Alignment.CenterVertically) {
        MoonFace(Moon.ahead(noon), south, Modifier.padding(end = 12.dp).size(44.dp))
        Column {
            s?.let { (now, was) ->
                Text(if (now.sunrise == null && now.sunset == null) (if (now.up) "The sun is up all day" else "The sun stays down all day") else listOfNotNull(now.sunrise?.let { "Sunrise ${clockTime(it)}" }, now.sunset?.let { "Sunset ${clockTime(it)}" }).joinToString(" \u00B7 "), color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                val more = ((now.light - was.light) / 60.0).roundToInt()
                if (now.sunrise != null || now.sunset != null) Text("${span(now.light)} of daylight, " + if (more == 0) "as long as the day before" else "${abs(more)} min ${if (more > 0) "longer" else "shorter"} than the day before", color = c.soft, fontSize = 12.sp)
            }
            val times = s?.first?.let { listOfNotNull(it.moonrise?.let { t -> t to "rises ${clockTime(t)}" }, it.moonset?.let { t -> t to "sets ${clockTime(t)}" }).sortedBy { it.first }.joinToString("") { ", " + it.second } } ?: ""
            Text("$phase, ${(Moon.lit(noon) * 100).roundToInt()}% lit$times", color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
            if (ahead) Text(remember(date) { listOf("New moon" to 0.0, "Full moon" to 180.0).map { (n, d) -> Moon.next(noon, d) to n }.sortedBy { it.first }.joinToString(" \u00B7 ") { (t, n) -> "$n ${Daily.dayOf(t, zone).format(DateTimeFormatter.ofPattern("EEE d MMM"))}" } }, color = c.soft, fontSize = 12.sp)
            if (s == null && ahead) Text("For sunrise and sunset, choose the long-term station near you in Settings.", color = c.soft, fontSize = 12.sp)
        }
    } }
}

/** The month's new and full moons and quarters, in order: the day and the name. */
fun phases(month: YearMonth, zone: ZoneId): List<Pair<LocalDate, String>> { val a = month.atDay(1).atStartOfDay(zone).toEpochSecond(); val b = month.plusMonths(1).atDay(1).atStartOfDay(zone).toEpochSecond()
    return Moon.quarters.flatMapIndexed { k, name -> generateSequence(Moon.next(a - 1, k * 90.0)) { Moon.next(it + 86400, k * 90.0) }.takeWhile { it < b }.map { it to name }.toList() }.sortedBy { it.first }.map { (t, n) -> Daily.dayOf(t, zone) to n } }

/** Under the calendar: the sun on the month's first and last day, and the moon's dates. */
@Composable
fun MonthSky(month: YearMonth, first: SunMoon?, last: SunMoon?) {
    val c = look(); val moons = remember(month) { phases(month, zone) }; val day = DateTimeFormatter.ofPattern("EEE d MMM"); val short = DateTimeFormatter.ofPattern("d MMM")
    @Composable fun line(name: String, text: String) = Row(Modifier.fillMaxWidth().padding(top = 3.dp)) { Text(name, color = c.soft, fontSize = 13.sp, modifier = Modifier.weight(1f)); Text(text, color = c.ink, fontSize = 13.sp) }
    Card {
        Text("Sun and moon", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        if (first != null && last != null) {
            Text("From ${first.date.format(short)} to ${last.date.format(short)}. Nights are shaded in the calendar.", color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
            fun two(a: Long?, b: Long?) = "${a?.let(::clockTime) ?: "none"} to ${b?.let(::clockTime) ?: "none"}"
            line("Sunrise", two(first.sunrise, last.sunrise)); line("Sunset", two(first.sunset, last.sunset)); line("Daylight", "${span(first.light)} to ${span(last.light)}")
        }
        moons.forEach { (d, name) -> line(name, d.format(day)) }
    }
}

/** The moon as it looks [ahead] degrees ahead of the sun: lit on the right while it grows, on the left seen from the [south]. */
@Composable
fun MoonFace(ahead: Double, south: Boolean, modifier: Modifier) {
    val dark = if (isDark()) Color(0xFF3A3D42) else Color(0xFF8E939B); val bright = if (isDark()) Color(0xFFE9E4D4) else Color(0xFFFFF6D6); val edge = look().mute
    Canvas(modifier) {
        val r = size.minDimension / 2 - 1.dp.toPx(); val m = center; drawCircle(dark, r, m)
        val right = (ahead < 180) != south; val way = if (right) 1f else -1f; val bulge = cos(Math.toRadians(ahead)).toFloat()          // where the shadow's edge crosses the middle: 1 at the lit side (new), -1 at the far one (full)
        val p = Path(); p.moveTo(m.x, m.y - r); p.arcTo(Rect(m, r), -90f, 180f * way, false)
        for (k in 1..40) { val a = PI / 2 - PI * k / 40; p.lineTo(m.x + (way * bulge * r * cos(a)).toFloat(), m.y + (r * sin(a)).toFloat()) }
        p.close(); drawPath(p, bright); drawCircle(edge, r, m, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
    }
}
