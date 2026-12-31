package app.barnwx

import java.time.LocalDate
import kotlin.math.*

/**
 * How rare the last weeks' rain and temperature are for the date: the total rain and the mean temperature of the last [DAYS] days, placed among the same weeks of every year
 * since 1961 at a long-term station, a week either side included. Nothing is assumed about the ground or the crop.
 *
 * On six stations (Kansas twice, Missouri, Iowa, Texas, Georgia), 2000-2026, rain in the driest 30% went with 52% of the Drought Monitor's drought weeks for 6 weeks, 62% for 13 and 66% for 26: six weeks is early, longer is steadier.
 */
object Rarity {
    const val DAYS = 42
    private const val FROM = 1961
    private const val ENOUGH = 0.9f
    /** The Drought Monitor's steps for a share of years, in percent, D0 to D4. */
    private val limits = listOf(30f, 20f, 10f, 5f, 2f)
    /** 0 is not unusually dry, 5 the driest 2%. */
    fun level(share: Float) = if (share.isNaN()) 0 else limits.count { share <= it }

    /** One value for the [days] up to each day, and its share: the percent of years with less, those with the same counting half. [usual] is the 1991-2020 average of the same weeks at the long-term station. */
    class Line(val value: FloatArray, val share: FloatArray, val usual: FloatArray, val days: Int) { fun off(i: Int) = value[i] - usual[i] }
    /** The place's own rain and temperature, and those of the long-term station by itself, day by day from [start] (a day number). [unknown]: no rain was known from anywhere. */
    class Run(val start: Long, val rain: Line, val temp: Line, val nearRain: Line, val nearTemp: Line, val unknown: BooleanArray, val years: Int) {
        val size get() = unknown.size
        fun index(d: LocalDate) = (d.toEpochDay() - start).toInt().takeIf { it in unknown.indices }
        fun date(i: Int): LocalDate = LocalDate.ofEpochDay(start + i)
    }

    /** For each day the total or mean of the [days] up to it; NaN where more than a tenth of them are missing. */
    fun rolling(v: FloatArray, days: Int, mean: Boolean): FloatArray { var s = 0.0; var n = 0
        return FloatArray(v.size) { i -> if (!v[i].isNaN()) { s += v[i]; n++ }; if (i >= days && !v[i - days].isNaN()) { s -= v[i - days]; n-- }
            if (i < days - 1 || n < days * ENOUGH) Float.NaN else (if (mean) s / n else max(0.0, s)).toFloat() } }

    /** Each day takes the station's reading, then for rain the [radar] (inches, by day number), then the long-term station [near]. It ends with [last], as today is not over. Null when [near] has under 20 years. */
    fun run(mine: Past, near: Past, radar: Map<Long, Float>, days: Int = DAYS, last: LocalDate = LocalDate.now(zone).minusDays(1)): Run? {
        val first = max(near.start, LocalDate.of(FROM, 1, 1).toEpochDay()); val stop = last.toEpochDay() + 1
        val n = (min(stop, max(near.start + near.size, mine.start + mine.size)) - first).toInt(); if (n < 21 * 365) return null
        fun rain(own: Boolean) = FloatArray(n) { i -> val d = first + i
            (if (own) mine.rain.getOrNull((d - mine.start).toInt())?.takeIf { !it.isNaN() } ?: radar[d] else null) ?: near.rain.getOrNull((d - near.start).toInt()) ?: Float.NaN }
        fun middle(p: Past, d: Long): Float { val i = (d - p.start).toInt(); return if (i in p.hi.indices) (p.hi[i] + p.lo[i]) / 2 else Float.NaN }
        fun temp(own: Boolean) = FloatArray(n) { i -> val d = first + i; (if (own) middle(mine, d).takeIf { !it.isNaN() } else null) ?: middle(near, d) }
        val on = IntArray(n) { val d = LocalDate.ofEpochDay(first + it); slot(d.year * 10000 + d.monthValue * 100 + d.dayOfMonth, false) }
        fun lines(own: FloatArray, there: FloatArray, mean: Boolean): Pair<Line, Line> {
            val past = rolling(there, days, mean); val by = Array(366) { ArrayList<Float>() }; val sum = DoubleArray(366); val count = IntArray(366)
            for (i in 0 until n) if (!past[i].isNaN()) { val k = on[i]; by[k] += past[i]; if (LocalDate.ofEpochDay(first + i).year in 1991..2020) { sum[k] += past[i].toDouble(); count[k]++ } }
            val usual = FloatArray(366) { k -> var s = 0.0; var m = 0; for (j in -7..7) { val q = (k + j + 366) % 366; s += sum[q]; m += count[q] }; if (m < 20 * 15) Float.NaN else (s / m).toFloat() }
            val pool = Array(366) { k -> (-7..7).flatMap { by[(k + it + 366) % 366] }.toFloatArray().also { it.sort() } }
            fun line(v: FloatArray) = Line(v, FloatArray(n) { i -> val p = pool[on[i]]; if (v[i].isNaN() || p.size < 20 * 15) Float.NaN else (front(p) { it < v[i] } + front(p) { it <= v[i] }) * 50f / p.size }, FloatArray(n) { usual[on[it]] }, days)
            return line(rolling(own, days, mean)) to line(past) }
        val fell = rain(true); val (r, nr) = lines(fell, rain(false), false); val (t, nt) = lines(temp(true), temp(false), true)
        return Run(first, r, t, nr, nt, BooleanArray(n) { fell[it].isNaN() }, n / 365)
    }
    /** The latest year before this one whose same weeks had as little ([less]) or as much as the newest: [date] is that year's day. Null: no year since [from] did. [gaps]: years on the way with too few days to tell. [back]: how many years ago; [apart]: how far that year's value is from the newest. */
    class Since(val less: Boolean, val date: LocalDate?, val from: Int, val gaps: Int, val back: Int = 0, val apart: Float = Float.NaN)
    /** Null without a newest value or an earlier year to set it against. */
    fun since(run: Run, line: Line): Since? {
        val i = run.size - 1; val now = line.value[i]; val share = line.share[i]; if (now.isNaN() || share.isNaN()) return null
        val less = share < 50; val end = run.date(i); var gaps = 0; var back = 1L; var oldest = end.year
        while (true) { val d = end.minusYears(back); val k = run.index(d) ?: break; val v = line.value[k]
            if (v.isNaN()) gaps++ else { oldest = d.year; if (if (less) v <= now else v >= now) return Since(less, d, d.year, gaps, back.toInt(), abs(v - now)) }
            back++ }
        return if (oldest == end.year) null else Since(less, null, oldest, gaps)
    }
    /** How many at the front of a sorted list pass. */
    private inline fun front(v: FloatArray, pass: (Float) -> Boolean): Int { var a = 0; var b = v.size; while (a < b) { val m = (a + b) / 2; if (pass(v[m])) a = m + 1 else b = m }; return a }
}
