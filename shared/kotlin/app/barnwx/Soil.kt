package app.barnwx

import java.time.LocalDate
import kotlin.math.*

/**
 * Water in the root zone from daily highs, lows and rain: a bucket that rain fills and grass drinks from.
 * What the air asks for is Hargreaves's reference evaporation (FAO-56, equation 52), from the high, the low and the sun's height; below half full the grass gets
 * less than it asks for. What does not fit runs off. Snow counts when it falls. A place's own past says what is dry for the date.
 *
 * How much the ground holds is never assumed: [Ground] is the user's to say, and until then every kind is shown. It matters. On six stations (Kansas twice, Missouri, Iowa, Texas, Georgia), 2000-2026,
 * when one kind of ground came out in the driest fifth, another was not dry at all in 24% of the weeks. Against the U.S. Drought Monitor of their counties the model was within one class in 78, 81 and 83%
 * of the weeks for 3, 6 and 10 inches, and saw no dryness in 44, 37 and 33% of the drought weeks. The Monitor also weighs rivers, wells and reports.
 */
object Soil {
    /** Kinds of ground by the water they hold for roots, in inches. */
    enum class Ground(val label: String, val holds: Float) { LIGHT("Sandy or shallow", 3f), MIDDLE("Sandy loam or heavy clay", 6f), DEEP("Deep loam", 10f) }
    private const val CHOSEN = "ground"
    fun ground(db: Sql): Ground? = Settings.get(db, CHOSEN)?.let { s -> Ground.entries.firstOrNull { it.name == s } }
    fun ground(db: Sql, g: Ground) = Settings.set(db, CHOSEN, g.name)
    private const val MEAN = 30          // days averaged before days are compared
    private const val FROM = 1961
    /** The Drought Monitor's limits for a share of years, in percent, D0 to D4. */
    private val limits = listOf(30f, 20f, 10f, 5f, 2f)
    /** 0 is no dryness, 1 is D0, 5 is D4. */
    fun level(share: Float) = if (share.isNaN()) 0 else limits.count { share <= it }

    /** Reference evaporation of one day, inches. */
    fun thirst(hi: Float, lo: Float, lat: Double, day: Int): Float {
        val p = Math.toRadians(lat); val turn = 2 * PI * day / 365; val tilt = 0.409 * sin(turn - 1.39); val w = acos((-tan(p) * tan(tilt)).coerceIn(-1.0, 1.0))
        val sun = 0.408 * 24 * 60 / PI * 0.082 * (1 + 0.033 * cos(turn)) * (w * sin(p) * sin(tilt) + cos(p) * cos(tilt) * sin(w))
        return (0.0023 * sun * (((hi + lo) / 2 - 32) / 1.8 + 17.8) * sqrt(max(0f, hi - lo) / 1.8) / 25.4).toFloat().coerceAtLeast(0f)
    }

    /** The bucket day by day from [start] (a day number), and the 30-day mean the days are compared by. [share]: how many of the years were as dry or drier around that date, in percent. [guessed]: no rain was known, so none was counted. */
    class Run(val start: Long, val water: FloatArray, val mean: FloatArray, val share: FloatArray, val low: FloatArray, val mid: FloatArray, val high: FloatArray, val guessed: BooleanArray, val rain: FloatArray, val years: Int, /** Inches the ground holds for roots when full. */ val full: Float) {
        fun index(d: LocalDate) = (d.toEpochDay() - start).toInt().takeIf { it in water.indices }
        fun date(i: Int): LocalDate = LocalDate.ofEpochDay(start + i)
    }

    /**
     * The place's own run. Each day takes the station's reading, then the [radar] rain (inches, by day number), then the long-term station [near]; a temperature missing everywhere is the month's usual one.
     * [near] by itself is what days are compared with. It ends with [last], as today is not over. Null when it has under 20 years.
     */
    fun run(mine: Past, near: Past, lat: Double, radar: Map<Long, Float>, full: Float, last: LocalDate = LocalDate.now(zone).minusDays(1)): Run? {
        val first = max(near.start, LocalDate.of(FROM, 1, 1).toEpochDay()); val skip = (first - near.start).toInt(); val stop = last.toEpochDay() + 1; val n = min(near.start + near.size, stop).toInt() - first.toInt()
        if (n < 21 * 365) return null
        val all = (min(stop, max(near.start + near.size, mine.start + mine.size)) - first).toInt()
        val sum = Array(2) { DoubleArray(13) }; val count = IntArray(13)
        for (i in skip until skip + n) if (!near.hi[i].isNaN() && !near.lo[i].isNaN()) { val m = near.on[i] / 100 % 100; sum[0][m] += near.hi[i].toDouble(); sum[1][m] += near.lo[i].toDouble(); count[m]++ }
        if ((1..12).any { count[it] == 0 }) return null
        val guessed = BooleanArray(all); val rains = FloatArray(all)
        fun go(own: Boolean, size: Int): FloatArray { var s = full * 0.7f
            return FloatArray(size) { i -> val day = first + i; val d = LocalDate.ofEpochDay(day); val j = (day - mine.start).toInt(); val k = i + skip
                fun pick(a: FloatArray, b: FloatArray, spare: Float) = (if (own) a.getOrNull(j) else null)?.takeIf { !it.isNaN() } ?: b.getOrNull(k)?.takeIf { !it.isNaN() } ?: spare
                val m = d.monthValue; val hi = pick(mine.hi, near.hi, (sum[0][m] / count[m]).toFloat()); val lo = pick(mine.lo, near.lo, (sum[1][m] / count[m]).toFloat())
                val fell = (if (own) mine.rain.getOrNull(j)?.takeIf { !it.isNaN() } ?: radar[day] else null) ?: near.rain.getOrNull(k)?.takeIf { !it.isNaN() }
                if (own) { guessed[i] = fell == null; rains[i] = fell ?: 0f }
                s = min(full, s + (fell ?: 0f)); s = max(0f, s - thirst(hi, lo, lat, d.dayOfYear) * min(1f, s / (full / 2))); s } }
        fun smooth(v: FloatArray): FloatArray { var t = 0.0; return FloatArray(v.size) { i -> t += v[i]; if (i >= MEAN) t -= v[i - MEAN]; (t / min(i + 1, MEAN)).toFloat() } }
        // the first year only settles how full the bucket is
        val past = smooth(go(false, n)); val on = Array(366) { ArrayList<Float>() }
        for (i in 365 until n) on[slot(near.on[i + skip], false)] += past[i]
        val pool = Array(366) { k -> (-7..7).flatMap { on[(k + it + 366) % 366] }.toFloatArray().also { it.sort() } }
        val water = go(true, all); val mean = smooth(water); val low = FloatArray(all); val mid = FloatArray(all); val high = FloatArray(all)
        val share = FloatArray(all) { i -> val d = LocalDate.ofEpochDay(first + i); val p = pool[slot(d.year * 10000 + d.monthValue * 100 + d.dayOfMonth, false)]
            low[i] = quantile(p, 0.1f); mid[i] = quantile(p, 0.5f); high[i] = quantile(p, 0.9f)
            if (i < 365) Float.NaN else (front(p) { it < mean[i] } + front(p) { it <= mean[i] }) * 50f / p.size }
        return Run(first, water, mean, share, low, mid, high, guessed, rains, n / 365 - 1, full)
    }
    /** How many at the front of a sorted list pass. */
    private inline fun front(v: FloatArray, pass: (Float) -> Boolean): Int { var a = 0; var b = v.size; while (a < b) { val m = (a + b) / 2; if (pass(v[m])) a = m + 1 else b = m }; return a }
}
