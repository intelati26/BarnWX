package app.barnwx

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

/**
 * The station checked against NOAA's analysis, as a picture (SVG) in the manner of plotter.py of StationComparisonScripts: its colors, labels, UTC times, six-hour blocks and summary
 * of each local day, and its sign, model minus station, so above 0 the station reads low. (The app's own Area page has it the other way round.) What follows the last analysis hour
 * is drawn, but is in no average, because a forecast cannot check a sensor. It says nothing of where the station is.
 */
class Check(
    val from: Long, /** Now, or the end of an earlier stretch. */ val now: Long, private val zone: ZoneId,
    private val t: LongArray, private val temp: FloatArray, private val wind: FloatArray, /** Inches since the reading before. */ private val rain: FloatArray, private val solar: FloatArray, /** A clear sky's; null when not known. */ private val clear: FloatArray?,
    /** The analysis hours, their temperatures and how much the 3 by 3 squares around the station differ (NaN: not known). */ private val at: LongArray, private val model: FloatArray, private val sd: FloatArray,
    private val urmaEnd: Long?, /** From the last analysis hour on. */ private val aheadAt: LongArray, private val ahead: FloatArray,
    /** The sun's height in degrees; null when not known. */ private val sun: ((Long) -> Double)?,
) {
    private val split = at.lastOrNull() ?: now
    private val end = maxOf(now, aheadAt.lastOrNull() ?: 0)

    private fun between(at: LongArray, v: FloatArray, x: Long): Float { val j = at.binarySearch(x); if (j >= 0) return v[j]; val b = -j - 1
        return if (b == 0 || b == at.size || at[b] - at[b - 1] > 3 * 3600) Float.NaN else v[b - 1] + (v[b] - v[b - 1]) * (x - at[b - 1]) / (at[b] - at[b - 1]) }
    /** Model minus station at each reading, up to the last analysis hour, and after it. */
    val error = FloatArray(t.size) { between(at, model, t[it]) - temp[it] }
    private val later = FloatArray(t.size) { if (t[it] < split) Float.NaN else between(aheadAt, ahead, t[it]) - temp[it] }

    class Part(val n: Int, val mean: Float, val sd: Float)
    fun part(a: Long, b: Long): Part { val v = t.indices.filter { t[it] >= a && t[it] < b && !error[it].isNaN() }.map { error[it] }; val m = v.average()
        return Part(v.size, if (v.isEmpty()) Float.NaN else m.toFloat(), if (v.size < 2) Float.NaN else sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1)).toFloat()) }

    private class Block(val end: Long, val mean: Float, val wind: Float)
    private val blocks = t.indices.filter { !error[it].isNaN() }.groupBy { -Math.floorDiv(-t[it], SIX) * SIX }.toSortedMap().map { (e, q) ->
        val w = t.indices.filter { t[it] > e - SIX && t[it] <= e && !wind[it].isNaN() }.map { wind[it] }; Block(e, q.map { error[it] }.average().toFloat(), if (w.isEmpty()) Float.NaN else w.average().toFloat()) }

    /** When the sun rises (true) and sets, from a day before to a day after. */
    private val events: List<Pair<Long, Boolean>> = sun?.let { h -> val out = ArrayList<Pair<Long, Boolean>>(); var a = from - DAY; var up = h(a) > HORIZON
        while (a < end + 2 * DAY) { val b = a + 600; val now = h(b) > HORIZON; if (now != up) { var lo = a; var hi = b; while (hi - lo > 20) { val m = (lo + hi) / 2; if ((h(m) > HORIZON) == up) lo = m else hi = m }; out += hi to now; up = now }; a = b }
        out } ?: emptyList()

    /** Bias and SD for each day of the station's clock, its daylight and the night after it. */
    val summary: List<String> = buildList {
        fun day(s: Long) = Instant.ofEpochSecond(s).atZone(zone).toLocalDate()
        val first = day(t.indices.firstOrNull { !error[it].isNaN() }?.let { t[it] } ?: return@buildList); val last = day(minOf(split, now)); val today = day(now)
        var days = generateSequence(first) { it.plusDays(1) }.takeWhile { it <= last }.toList()
        if (days.size > MOST) { add("  (showing most recent $MOST of ${days.size} days -- ${days.size - MOST} earlier day(s) omitted)"); add(""); days = days.takeLast(MOST) }
        fun say(p: Part) = if (p.n == 0) "no data" else "Bias ${signed(p.mean, 2)}F  SD ${if (p.sd.isNaN()) "  \u2014" else f(p.sd, 2) + "F"}  n=${p.n}"
        for (d in days) { val a = d.atStartOfDay(zone).toEpochSecond(); val b = d.plusDays(1).atStartOfDay(zone).toEpochSecond(); val dd = d.format(MD)
            add("  $dd${if (d == today) " (in progress)" else ""}  Full Day     ${say(part(a, b))}")
            val rise = events.firstOrNull { it.second && it.first >= a }?.first; val set = rise?.let { r -> events.firstOrNull { !it.second && it.first > r }?.first }; val next = set?.let { s -> events.firstOrNull { it.second && it.first > s }?.first }
            if (rise != null && set != null) add("           Daytime      ${if (rise >= now) "not yet started" else say(part(rise, set))}")
            if (set != null && next != null) add("           Night of $dd into ${d.plusDays(1).format(MD)}${if (now in set until next) " (in progress)" else ""}  ${if (set >= now) "not yet started" else say(part(set, next))}")
            add("") }
        if (last() == "") removeAt(size - 1)
    }

    // ---- drawing

    private val hours = (end - from) / 3600f
    private val wide = (16 + max(0f, hours - 72) / 24 * 2) * 72; private val left = wide * 0.125f; private val right = wide * 0.9f
    private val out = StringBuilder()
    private fun x(s: Long) = left + (right - left) * (s - from) / (end - from).toFloat()

    private fun text(x: Float, y: Float, s: String, size: Float, color: String = "black", anchor: String = "middle", more: String = "") { out.append("<text x=\"${f(x, 1)}\" y=\"${f(y, 1)}\" font-size=\"$size\" fill=\"$color\" text-anchor=\"$anchor\" $more>${s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")}</text>\n") }
    private fun upright(s: Long, a: Float, b: Float, style: String) { if (s in from..end) out.append("<line x1=\"${f(x(s), 1)}\" x2=\"${f(x(s), 1)}\" y1=\"${f(a, 1)}\" y2=\"${f(b, 1)}\" $style/>\n") }
    private fun level(v: Float, style: String) { out.append("<line x1=\"${f(left, 1)}\" x2=\"${f(right, 1)}\" y1=\"${f(v, 1)}\" y2=\"${f(v, 1)}\" $style/>\n") }
    private fun box(a: Float, b: Float, c: Float, d: Float, style: String) { if (b > a && d > c) out.append("<rect x=\"${f(a, 1)}\" y=\"${f(c, 1)}\" width=\"${f(b - a, 1)}\" height=\"${f(d - c, 1)}\" $style/>\n") }
    private fun dot(s: Long, y: Float, r: Float, style: String) { out.append("<circle cx=\"${f(x(s), 1)}\" cy=\"${f(y, 1)}\" r=\"$r\" $style/>\n") }
    /** A line through the values, broken where they are missing or more than [gap] apart. */
    private fun line(at: LongArray, v: FloatArray, y: (Float) -> Float, style: String, gap: Long = 2 * 3600) { val d = StringBuilder(); var was = Long.MIN_VALUE / 2
        for (i in at.indices) { if (v[i].isNaN() || at[i] !in from..end) continue; d.append(if (at[i] - was > gap) "M" else "L").append(f(x(at[i]), 1)).append(' ').append(f(y(v[i]), 1)); was = at[i] }
        if (d.isNotEmpty()) out.append("<path d=\"$d\" fill=\"none\" stroke-linejoin=\"round\" $style/>\n") }
    /** The area between two lines, wherever both are known. */
    private fun area(at: LongArray, a: FloatArray, b: FloatArray, y: (Float) -> Float, style: String, gap: Long = 3 * 3600) { val run = ArrayList<Int>(); val d = StringBuilder()
        fun done() { if (run.size > 1) { run.forEachIndexed { k, i -> d.append(if (k == 0) "M" else "L").append(f(x(at[i]), 1)).append(' ').append(f(y(a[i]), 1)) }; run.reversed().forEach { d.append("L").append(f(x(at[it]), 1)).append(' ').append(f(y(b[it]), 1)) }; d.append("Z") }; run.clear() }
        for (i in at.indices) { if (at[i] !in from..end) continue; if (a[i].isNaN() || b[i].isNaN()) { done(); continue }; if (run.isNotEmpty() && at[i] - at[run.last()] > gap) done(); run += i }
        done(); if (d.isNotEmpty()) out.append("<path d=\"$d\" stroke=\"none\" $style/>\n") }

    private class Key(val label: String, val mark: String)
    private fun stroke(style: String) = "<line x1=\"0\" x2=\"22\" y1=\"0\" y2=\"0\" $style/>"
    private fun patch(style: String) = "<rect x=\"0\" y=\"-4\" width=\"22\" height=\"8\" $style/>"
    /** The legend under a graph, its columns filled downward; returns where it ends. */
    private fun legend(top: Float, keys: List<Key>, columns: Int, size: Float): Float { val rows = (keys.size + columns - 1) / columns; val w = FloatArray(columns) { c -> keys.drop(c * rows).take(rows).maxOfOrNull { it.label.length * size * 0.53f + 44 } ?: 0f }
        val all = w.sum(); val x0 = (left + right - all) / 2; val high = rows * (size + 4) + 8; box(x0 - 6, x0 + all, top, top + high, "fill=\"white\" stroke=\"#cccccc\" rx=\"3\"")
        keys.forEachIndexed { i, k -> val c = i / rows; val kx = x0 + w.take(c).sum(); val ky = top + 4 + (i % rows + 0.62f) * (size + 4); out.append("<g transform=\"translate(${f(kx, 1)} ${f(ky - 1, 1)})\">${k.mark}</g>\n"); text(kx + 29, ky + size * 0.3f, k.label, size, anchor = "start") }
        return top + high }

    private class Axis(val lo: Float, val hi: Float, val marks: List<Float>, val dec: Int)
    private fun axis(values: List<Float>, least: Float): Axis { var lo = values.min(); var hi = values.max(); if (hi - lo < least) { val m = (lo + hi) / 2; lo = m - least / 2; hi = m + least / 2 }; val pad = (hi - lo) * 0.05f; lo -= pad; hi += pad
        val ten = 10.0.pow(floor(log10((hi - lo) / 5.0))).toFloat(); val step = listOf(1f, 2f, 5f, 10f).map { it * ten }.first { (hi - lo) / it <= 8 }
        return Axis(lo, hi, (ceil(lo / step).toInt()..floor(hi / step).toInt()).map { it * step }, if (step < 1) 1 else 0) }

    /** The times under the graphs: far apart enough for how long they are. */
    private fun each(n: Long) = generateSequence(-Math.floorDiv(-from, n) * n) { it + n }.takeWhile { it <= end }.toList()
    private fun ticks(): Triple<List<Long>, List<Long>, DateTimeFormatter> { val d = hours / 24
        return if (d <= 3) Triple(each(6 * 3600), each(3600), MDHM) else if (d <= 14) Triple(each(DAY), each(6 * 3600), MDHM) else Triple(each(DAY).filter { Instant.ofEpochSecond(it).atOffset(ZoneOffset.UTC).dayOfMonth in listOf(1, 8, 15, 22, 29) }, each(DAY), YMD) }

    private fun frame(top: Float, high: Float, a: Axis, y: (Float) -> Float, name: List<String>, size: Float) { val (major, _, _) = ticks()
        a.marks.forEach { level(y(it), GRID); text(left - 6, y(it) + 3.5f, f(it, a.dec).replace("-", "\u2212"), 10f, anchor = "end") }; major.forEach { upright(it, top, top + high, GRID) }
        name.forEachIndexed { i, s -> val nx = left - 46 + i * 13 - (name.size - 1) * 6; text(nx, top + high / 2, s, size, more = "transform=\"rotate(-90 ${f(nx, 1)} ${f(top + high / 2, 1)})\"") } }
    private fun under(top: Float): Float { val (major, minor, say) = ticks(); minor.forEach { upright(it, top, top + 2, TICK) }; major.forEach { upright(it, top, top + 4, TICK); text(x(it) + 3, top + 14, utc(it, say), 10f, anchor = "end", more = "transform=\"rotate(-30 ${f(x(it) + 3, 1)} ${f(top + 14, 1)})\"") }; text((left + right) / 2, top + 58, "Time (UTC)", 10f); return top + 64 }
    private fun edge(top: Float, high: Float) = box(left, right, top, top + high, "fill=\"none\" stroke=\"black\" stroke-width=\"0.8\"")
    private fun clip(id: String, top: Float, high: Float, draw: () -> Unit) { out.append("<clipPath id=\"$id\"><rect x=\"${f(left, 1)}\" y=\"${f(top, 1)}\" width=\"${f(right - left, 1)}\" height=\"${f(high, 1)}\"/></clipPath><g clip-path=\"url(#$id)\">\n"); draw(); out.append("</g>\n") }

    /** What stands on both graphs: sunrise and sunset, where each kind of model hour ends, and now. */
    private fun marks(top: Float, high: Float) { val b = top + high
        events.forEach { (s, up) -> upright(s, top, b, if (up) RISE else SET) }
        if (urmaEnd != null && urmaEnd in from..end) { box(x(urmaEnd), right, top, b, "fill=\"orange\" fill-opacity=\"0.04\""); upright(urmaEnd, top, b, URMA) }
        if (rtma) upright(split, top, b, RTMA); if (now <= end && aheadAt.isNotEmpty()) upright(now, top, b, NOW)
        if (aheadAt.isNotEmpty()) { box(x(maxOf(split, from)), right, top, b, "fill=\"purple\" fill-opacity=\"0.06\"") } }
    private val rtma = at.isNotEmpty() && split in from..end && (urmaEnd == null || split > urmaEnd)

    /** Each stretch's highest and lowest, marked on the line and told above the graph. */
    private fun extremes(label: String, q: List<Int>, v: FloatArray, y: (Float) -> Float, header: Float) { val hi = q.maxBy { v[it] }; val lo = q.minBy { v[it] }; for (i in listOf(hi, lo)) dot(t[i], y(v[i]), 3f, "fill=\"crimson\" stroke=\"black\" stroke-width=\"0.8\"")
        text((left + right) / 2, header, "$label  Max ${f(v[hi], 1)}\u00B0F (${utc(t[hi], MDHM)})   |   Min ${f(v[lo], 1)}\u00B0F (${utc(t[lo], MDHM)})", 8f, "crimson", more = "font-weight=\"bold\"") }

    fun svg(): String {
        out.clear(); val seen = t.indices.filter { !temp[it].isNaN() && t[it] in from..end }; require(seen.isNotEmpty()) { "no readings" }
        val on = at.indices.filter { at[it] in from..end }
        // ---- the temperatures
        val periods = seen.groupBy { Instant.ofEpochSecond(t[it]).atZone(zone).minusHours(8).toLocalDate() }.toSortedMap(); var y0 = 8f + periods.size * 11.5f
        text((left + right) / 2, y0 + 16, "Temperature Comparison & Ambient Sensor Bias (Solar Marked)", 12f, more = "font-weight=\"bold\""); val top1 = y0 + 24; val h1 = 560f
        val a1 = axis(seen.map { temp[it] } + on.flatMap { i -> listOf(model[i] - (sd[i].takeIf { !it.isNaN() } ?: 0f), model[i] + (sd[i].takeIf { !it.isNaN() } ?: 0f)) } + ahead.toList(), 5f); val y1 = { v: Float -> top1 + h1 * (1 - (v - a1.lo) / (a1.hi - a1.lo)) }
        frame(top1, h1, a1, y1, listOf("Temperature (F)"), 11f)
        // what is read at 5:00 fell before it
        val fell = t.indices.filter { !rain[it].isNaN() && rain[it] > 0 }.groupBy { Math.floorDiv(t[it] - 1, 3600L) * 3600 }.mapValues { (_, q) -> q.sumOf { rain[it].toDouble() }.toFloat() }; val most = max(0.01f, fell.values.maxOrNull() ?: 0f) * 3.3f
        clip("a", top1, h1) {
            fell.forEach { (s, v) -> val w = (right - left) * 0.03f * DAY / (end - from) / 2; box(x(s) - w, x(s) + w, top1 + h1 * (1 - v / most), top1 + h1, "fill=\"crimson\" fill-opacity=\"0.5\"") }
            marks(top1, h1)
            area(at, FloatArray(at.size) { model[it] - sd[it] }, FloatArray(at.size) { model[it] + sd[it] }, y1, "fill=\"purple\" fill-opacity=\"0.12\"")
            line(t, temp, y1, STATION); line(at, model, y1, ANALYSIS, 3 * 3600)
            line(aheadAt, ahead, y1, HRRR); aheadAt.forEachIndexed { i, s -> dot(s, y1(ahead[i]), 2f, "fill=\"purple\" fill-opacity=\"0.7\"") }
        }
        if (fell.isNotEmpty()) { val step = listOf(0.01f, 0.02f, 0.05f, 0.1f, 0.2f, 0.5f, 1f, 2f).first { most / it <= 8 || it == 2f }; var v = 0f; while (v <= most) { text(right + 6, top1 + h1 * (1 - v / most) + 3, f(v, 2), 8f, "steelblue", "start"); v += step }
            text(right + 40, top1 + h1 / 2, "Rain (in)", 9f, "steelblue", more = "transform=\"rotate(-90 ${f(right + 40, 1)} ${f(top1 + h1 / 2, 1)})\"") }
        periods.entries.forEachIndexed { i, (d, q) -> extremes("Ambient ${d.format(MD)}:", q, temp, y1, 14f + i * 11.5f) }; edge(top1, h1)
        val band = on.any { !sd[it].isNaN() }
        var y = legend(top1 + h1 + 14, listOfNotNull(Key("Sunrise", stroke(RISE)).takeIf { events.isNotEmpty() }, Key("Sunset", stroke(SET)).takeIf { events.isNotEmpty() }, urmaEnd?.takeIf { it in from..end }?.let { Key("URMA Frontier (${utc(it, HM)} UTC)", stroke(URMA)) },
            Key("RTMA Frontier (${utc(split, HM)} UTC)", stroke(RTMA)).takeIf { rtma }, Key("Now (${utc(now, HM)} UTC)", stroke(NOW)).takeIf { aheadAt.isNotEmpty() }, Key("Station: Ambient", stroke(STATION)), Key("Analysis (URMA->RTMA)", stroke(ANALYSIS)),
            Key("HRRR change after the analysis frontier", stroke(HRRR)).takeIf { aheadAt.isNotEmpty() }, Key("Model Spatial Stencil SD (+/-1sigma)", patch("fill=\"purple\" fill-opacity=\"0.12\"")).takeIf { band }, Key("Ambient Rain (hourly, in)", patch("fill=\"crimson\" fill-opacity=\"0.5\"")).takeIf { fell.isNotEmpty() }), 3, 8.5f)

        // ---- the bias
        val err = t.indices.filter { !error[it].isNaN() && t[it] in from..end }
        if (err.isNotEmpty()) {
            val top2 = y + 30; val h2 = 290f; val band2 = FloatArray(t.size) { if (t[it] > split) Float.NaN else between(at, sd, t[it]) }
            val a2 = axis(err.map { error[it] } + later.filter { !it.isNaN() } + err.map { band2[it] }.filter { !it.isNaN() }.flatMap { listOf(it, -it) } + 0f, 4f); val y2 = { v: Float -> top2 + h2 * (1 - (v - a2.lo) / (a2.hi - a2.lo)) }
            frame(top2, h2, a2, y2, listOf("Error (F)", "(Model - Station)"), 10f); val zero = FloatArray(t.size) { if (error[it].isNaN()) Float.NaN else 0f }
            clip("b", top2, h2) {
                if (aheadAt.isNotEmpty()) box(x(maxOf(split, from)), right, top2, top2 + h2, "fill=\"url(#hatch)\" fill-opacity=\"0.3\"")
                area(t, FloatArray(t.size) { if (error[it].isNaN()) Float.NaN else max(0f, error[it]) }, zero, y2, "fill=\"royalblue\" fill-opacity=\"0.2\""); area(t, FloatArray(t.size) { if (error[it].isNaN()) Float.NaN else min(0f, error[it]) }, zero, y2, "fill=\"crimson\" fill-opacity=\"0.2\"")
                area(t, FloatArray(t.size) { -band2[it] }, band2, y2, "fill=\"gray\" fill-opacity=\"0.3\""); level(y2(0f), "stroke=\"black\" stroke-width=\"0.8\" stroke-opacity=\"0.7\"")
                line(t, error, y2, BIAS); line(t, rolling(), y2, ROLLING); line(t, later, y2, HRRR); marks(top2, h2)
                blocks.forEach { b -> out.append("<line x1=\"${f(x(b.end - SIX), 1)}\" x2=\"${f(x(b.end), 1)}\" y1=\"${f(y2(b.mean), 1)}\" y2=\"${f(y2(b.mean), 1)}\" $BLOCK/>\n") }
                blocks.forEach { b -> val m = x(b.end - SIX / 2); if (m < left + 14 || m > right - 14) return@forEach; val by = top2 + h2 * 0.76f; val two = !b.wind.isNaN(); box(m - 17, m + 17, by - (if (two) 23 else 13), by, "fill=\"${if (b.mean > 0) "royalblue" else "crimson"}\" fill-opacity=\"0.85\" rx=\"3\"")
                    text(m, by - (if (two) 13.5f else 3.5f), "${signed(b.mean, 1)}F", 8f, "white", more = "font-weight=\"bold\""); if (two) text(m, by - 3.5f, "${f(b.wind, 0)}mph", 8f, "white", more = "font-weight=\"bold\"") }
            }
            extremes("Bias:", err, error, y2, top2 - 6); edge(top2, h2)
            val v = err.map { error[it] }; val say = "Sum: ${signed(v.sum(), 1)}F  |  Mean: ${signed(v.average().toFloat(), 2)}F  |  n=${v.size}"; val sw = say.length * 4.9f; box(right - 20 - sw, right - 12, top2 + 8, top2 + 25, "fill=\"wheat\" fill-opacity=\"0.8\" stroke=\"black\" stroke-width=\"0.8\" rx=\"3\""); text(right - 16 - sw / 2, top2 + 20, say, 9f)
            y = under(top2 + h2); y = legend(y + 8, listOfNotNull(Key("Bias (Interp. Ambient)", stroke(BIAS)), Key("3-Hr Rolling Average Bias", stroke(ROLLING)), Key("Model Stencil Uncertainty (+/-1sigma)", patch("fill=\"gray\" fill-opacity=\"0.3\"")).takeIf { band }, Key("6-Hour Block Mean Segment", stroke(BLOCK)), Key("Against HRRR's change: in no average", stroke(HRRR)).takeIf { later.any { !it.isNaN() } }), 2, 9f)
            if (summary.isNotEmpty()) { val w = summary.maxOf { it.length } * 4.55f + 16; val bx = (left + right - w) / 2; val high = summary.size * 10.2f + 12; box(bx, bx + w, y + 12, y + 12 + high, "fill=\"lightyellow\" fill-opacity=\"0.9\" stroke=\"dimgray\" rx=\"4\"")
                summary.forEachIndexed { i, s -> if (s.isNotEmpty()) text(bx + 8, y + 25 + i * 10.2f, s, 7.5f, anchor = "start", more = "font-family=\"monospace\" xml:space=\"preserve\"") }; y += 12 + high }
        } else y = under(top1 + h1)

        // ---- the clouds
        val lit = t.indices.filter { !solar[it].isNaN() && t[it] in from..end }
        if (lit.isNotEmpty() && clear != null) {
            val top3 = y + 34; val h3 = 173f; val a3 = axis(lit.map { solar[it] } + lit.map { clear[it] } + 0f, 100f); val y3 = { v: Float -> top3 + h3 * (1 - (v - a3.lo) / (a3.hi - a3.lo)) }
            text((left + right) / 2, top3 - 6, "Cloudiness: Ambient Solar Radiation vs. Clear-Sky Estimate", 10f); frame(top3, h3, a3, y3, listOf("Solar Radiation (W/m^2)"), 10f)
            clip("c", top3, h3) { events.filter { !it.second }.forEach { (s, _) -> val r = events.firstOrNull { it.second && it.first > s }?.first ?: end; if (r > from && s < end) box(x(maxOf(s, from)), x(minOf(r, end)), top3, top3 + h3, "fill=\"navy\" fill-opacity=\"0.05\"") }
                area(t, solar, FloatArray(t.size) { if (solar[it].isNaN()) Float.NaN else max(solar[it], clear[it]) }, y3, "fill=\"dimgray\" fill-opacity=\"0.25\""); line(t, clear, y3, CLEAR); line(t, solar, y3, SOLAR) }
            edge(top3, h3); y = under(top3 + h3); y = legend(y + 8, listOf(Key("Clear-Sky Estimate (Haurwitz, calibrated)", stroke(CLEAR)), Key("Measured Solar Radiation", stroke(SOLAR)), Key("Below Clear-Sky (cloudier)", patch("fill=\"dimgray\" fill-opacity=\"0.25\""))), 2, 8f)
        }
        text(right, y + 14, "BarnWX. Model: NOAA NWS NCEP URMA, RTMA and HRRR", 7f, "dimgray", "end")
        val body = out.toString(); val high = y + 22
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ${f(wide, 0)} ${f(high, 0)}\" width=\"${f(wide, 0)}\" height=\"${f(high, 0)}\" font-family=\"DejaVu Sans, Roboto, Helvetica, Arial, sans-serif\">\n" +
            "<defs><pattern id=\"hatch\" width=\"8\" height=\"8\" patternUnits=\"userSpaceOnUse\"><path d=\"M-2 2L2 -2M0 8L8 0M6 10L10 6\" stroke=\"purple\" stroke-width=\"0.8\"/></pattern></defs>\n<rect width=\"100%\" height=\"100%\" fill=\"white\"/>\n$body</svg>\n"
    }

    /** The mean from 90 minutes before each reading to 90 after. */
    private fun rolling(): FloatArray { var a = 0; var b = 0; var s = 0.0; var n = 0
        return FloatArray(t.size) { i -> while (b < t.size && t[b] <= t[i] + 5400) { if (!error[b].isNaN()) { s += error[b]; n++ }; b++ }; while (t[a] < t[i] - 5400) { if (!error[a].isNaN()) { s -= error[a]; n-- }; a++ }; if (error[i].isNaN() || n == 0) Float.NaN else (s / n).toFloat() } }

    companion object {
        private const val DAY = 86400L; private const val SIX = 6 * 3600L; private const val MOST = 21; private const val HORIZON = -0.833
        private val MD = DateTimeFormatter.ofPattern("MM-dd"); private val MDHM = DateTimeFormatter.ofPattern("MM-dd HH:mm"); private val HM = DateTimeFormatter.ofPattern("HH:mm"); private val YMD = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        private fun utc(s: Long, p: DateTimeFormatter) = Instant.ofEpochSecond(s).atOffset(ZoneOffset.UTC).format(p)
        private fun f(v: Float, dec: Int) = String.format(Locale.US, "%.${dec}f", v)
        private fun signed(v: Float, dec: Int) = (if (v > 0) "+" else "") + f(v, dec)
        private const val GRID = "stroke=\"#b0b0b0\" stroke-width=\"0.8\" stroke-dasharray=\"0.8 1.3\" stroke-opacity=\"0.5\""; private const val TICK = "stroke=\"black\" stroke-width=\"0.8\""
        private const val RISE = "stroke=\"goldenrod\" stroke-dasharray=\"1 1.6\" stroke-opacity=\"0.8\""; private const val SET = "stroke=\"dimgray\" stroke-dasharray=\"3.7 1.6\" stroke-opacity=\"0.8\""
        private const val URMA = "stroke=\"darkgreen\" stroke-width=\"2\" stroke-opacity=\"0.7\""; private const val RTMA = "stroke=\"teal\" stroke-width=\"1.5\" stroke-dasharray=\"5.5 2.4\" stroke-opacity=\"0.6\""; private const val NOW = "stroke=\"red\" stroke-width=\"1.5\" stroke-opacity=\"0.6\""
        private const val STATION = "stroke=\"crimson\" stroke-width=\"1.2\" stroke-opacity=\"0.9\""; private const val ANALYSIS = "stroke=\"purple\" stroke-width=\"1.8\" stroke-dasharray=\"6.7 2.9\""; private const val HRRR = "stroke=\"purple\" stroke-width=\"1.8\" stroke-dasharray=\"1.8 3\" stroke-opacity=\"0.7\""
        private const val BIAS = "stroke=\"crimson\" stroke-width=\"0.8\" stroke-opacity=\"0.6\""; private const val ROLLING = "stroke=\"darkred\" stroke-width=\"2\""; private const val BLOCK = "stroke=\"darkblue\" stroke-width=\"2\" stroke-dasharray=\"12.8 3.2 2 3.2\""
        private const val CLEAR = "stroke=\"goldenrod\" stroke-width=\"1.1\" stroke-dasharray=\"4 1.8\""; private const val SOLAR = "stroke=\"darkorange\" stroke-width=\"1.3\""
    }
}
