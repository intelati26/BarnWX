package app.barnwx

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import kotlin.math.*

// What the graphs share: how tall the scale is, its level lines, and the times under it.

/** An upright scale from [lo] to [hi] and the round numbers marked on it, which need not be its ends. All are in the stored unit; the marks are round in the one shown. */
class Scale(val lo: Float, val hi: Float, val marks: List<Float>, private val show: Show = Show.PLAIN) {
    constructor(marks: List<Float>) : this(marks.first(), marks.last(), marks)
    /** How far up [v] is, from 0 to 1. */
    fun up(v: Float) = (v - lo) / (hi - lo)
    /** A mark's number, in the unit shown. */
    fun say(v: Float): String { val step = show.to(marks[1]) - show.to(marks[0]); return num(show.to(v), if (step < 0.099f) 2 else if (step < 0.99f) 1 else 0) }
}

/**
 * A scale that fits values from [lo] to [hi]: at least three marks (or [least]), 1, 2, 5 or 10 (or 0.1, 20 and so on) apart, and ends rounded outward more finely than that,
 * so 47 to 83 is drawn from 45 to 85 with marks at 50, 60, 70 and 80. The scale is never more than about a third taller than the values. With [floor] it starts at [lo] itself, for what cannot be lower.
 */
fun fitted(lo: Float, hi: Float, floor: Boolean = false, least: Int = 3): Scale {
    if (!lo.isFinite() || !hi.isFinite()) return fitted(0f, 1f, true, least)
    // a flat line, or steps closer than a Float can tell apart: drawn on a scale tall enough to have marks
    val big = max(abs(lo), abs(hi)); if (hi - lo < max(1e-3f, big * 1e-5f)) { val tall = max(1f, big * 1e-3f); return if (floor) fitted(lo, lo + tall, true, least) else fitted(lo - tall / 2, lo + tall / 2, false, least) }
    var ten = 10f.pow(ceil(log10(hi - lo)).toInt())
    repeat(6) { for (n in listOf(5, 2, 1)) { val step = ten * n / 10; val end = step / (if (n == 5) 5 else if (n == 2) 4 else 2)
        val a = if (floor) lo else floor(lo / end + 1e-3f) * end; val b = ceil(hi / end - 1e-3f) * end
        val k0 = ceil(a / step - 1e-3f).toInt(); val k1 = floor(b / step + 1e-3f).toInt(); if (k1 - k0 >= least - 1 && b - a <= (hi - lo) * 1.35f) return Scale(a, b, (k0..k1).map { it * step }) }; ten /= 10 }
    return Scale(listOf(lo, (lo + hi) / 2, hi))
}

/** The same for stored values that are written as [show]: round numbers of the unit shown. */
fun fitted(lo: Float, hi: Float, show: Show, floor: Boolean = false, least: Int = 3): Scale =
    fitted(show.to(lo), show.to(hi), floor, least).let { s -> Scale(show.back(s.lo), show.back(s.hi), s.marks.map(show::back), show) }

/** The scale for all of [values], at least [least] tall and with [marks] marks or more; from [from] up if that is given. Null without a value. */
fun scaleOf(values: List<FloatArray>, least: Float, from: Float? = null, show: Show = Show.PLAIN, marks: Int = 3): Scale? {
    var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
    for (a in values) for (v in a) if (!v.isNaN()) { if (v < lo) lo = v; if (v > hi) hi = v }
    if (lo > hi) return null
    if (from != null) return fitted(from, max(hi, from + least), show, true, marks)
    if (hi - lo < least) { val m = (hi + lo) / 2; lo = m - least / 2; hi = m + least / 2 }
    return fitted(lo, hi, show, least = marks)
}
/** The scale for [values] alone, for a graph that is stretched to show small changes: it need not start at [from] or end at [to], but never goes past them. */
fun closeScale(values: List<FloatArray>, least: Float, from: Float?, to: Float?, show: Show, marks: Int): Scale? {
    val all = values.flatMap { v -> v.filter { !it.isNaN() } }; if (all.isEmpty()) return null; var lo = all.min(); var hi = all.max()
    if (hi - lo < least) { val m = (hi + lo) / 2; lo = m - least / 2; hi = m + least / 2 }
    if (to != null && hi > to && all.max() <= to) { lo -= hi - to; hi = to }; if (from != null && lo < from && all.min() >= from) { hi = max(hi, from + least); lo = from }
    val s = fitted(lo, hi, show, from != null && lo == from, marks)
    return if (from != null && s.lo < from && lo >= from) fitted(from, hi, show, true, marks) else s
}

/** The room for the numbers beside a graph, above it and for the times under it. */
val Beside = 40.dp; val Above = 6.dp; val Under = 18.dp

/** A level line at each of [marks] and its name to the left of it. */
fun DrawScope.levels(m: TextMeasurer, style: TextStyle, grid: Color, marks: List<Float>, left: Float, y: (Float) -> Float, right: Float = size.width, say: (Float) -> String) = marks.forEach { v ->
    drawLine(grid, Offset(left, y(v)), Offset(right, y(v)), 1.dp.toPx()); val t = m.measure(say(v), style); drawText(t, topLeft = Offset(left - 6.dp.toPx() - t.size.width, y(v) - t.size.height / 2f)) }

/** An upright line at each time of [names] and its name under it, left out where it would run into the one before. */
fun DrawScope.times(m: TextMeasurer, style: TextStyle, grid: Color, names: List<Pair<Long, String>>, left: Float, top: Float, foot: Float, x: (Long) -> Float) { var free = left
    names.forEach { (t, name) -> drawLine(grid, Offset(x(t), top), Offset(x(t), foot), 1.dp.toPx())
        val s = m.measure(name, style); val at = (x(t) - s.size.width / 2f).coerceIn(left, max(left, size.width - s.size.width)); if (at >= free) { drawText(s, topLeft = Offset(at, foot + 3.dp.toPx())); free = at + s.size.width + 4.dp.toPx() } } }
