package app.barnwx

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What the light sensor would read under a cloudless sky, after calibrate_clearsky.py of StationComparisonScripts: the Haurwitz formula for the sun's height,
 * corrected by the station's own clear days, so that haze, the sensor and a tree in the way are in it. The sun's height is worked out for the climate station
 * nearest the user, which is close enough and already in the app; the user's position is not needed.
 */
class Sky(private val lat: Double, private val lon: Double, private val mid: FloatArray, private val factor: FloatArray, /** By day of the year: how much more or less clear days gave than [factor] says. */ private val season: FloatArray, val days: Int) {
    fun clear(t: Long): Float {
        val e = Sun.height(t, lat, lon); val raw = Sun.haurwitz(e); if (raw <= 0f) return 0f
        return raw * plain(e) * season[yearDay(Math.floorDiv(t + (lon * 240).toLong(), 86400L))]
    }
    internal fun plain(e: Double): Float { val k = mid.indexOfFirst { it >= e }; return if (k == 0) factor[0] else if (k < 0) factor.last() else factor[k - 1] + (factor[k] - factor[k - 1]) * (e.toFloat() - mid[k - 1]) / (mid[k] - mid[k - 1]) }
    fun line(t: LongArray) = FloatArray(t.size) { clear(t[it]) }
    /** The sun that came through from [from] to [to], in percent of a clear sky's; NaN when readings are missing for more than a tenth of it, or at night. */
    fun share(r: Readings, from: Long, to: Long): Float {
        val s = r[Field.SOLAR]; var got = 0.0; var seen = 0.0; var all = 0.0
        var t = from; while (t < to) { all += clear(t + 300) * 600.0; t += 600 }
        for (i in 1 until r.size) { if (r.t[i - 1] < from || r.t[i] > to || s[i].isNaN() || s[i - 1].isNaN()) continue; val dt = r.t[i] - r.t[i - 1]; if (dt > 900) continue
            got += (s[i] + s[i - 1]) / 2.0 * dt; seen += (clear(r.t[i]) + clear(r.t[i - 1])) / 2.0 * dt }
        return if (all < 50_000 || seen < all * 0.9) Float.NaN else min(100.0, 100 * got / seen).toFloat()
    }
}

private fun yearDay(day: Long) = java.time.LocalDate.ofEpochDay(day).dayOfYear - 1

object Sun {
    var sky by mutableStateOf<Sky?>(null)
        private set
    private var done: Any? = null

    /** Where it stands along its yearly path, in radians from the spring point. */
    internal fun along(t: Long): Double {
        val c = (t / 86400.0 + 2440587.5 - 2451545.0) / 36525.0; val m = Math.toRadians(357.52911 + c * (35999.05029 - 0.0001537 * c))
        return Math.toRadians((280.46646 + c * (36000.76983 + c * 0.0003032)) % 360 + sin(m) * (1.914602 - c * 0.004817) + sin(2 * m) * (0.019993 - 0.000101 * c) + sin(3 * m) * 0.000289 - 0.00569 - 0.00478 * sin(Math.toRadians(125.04 - 1934.136 * c)))
    }
    /** The sun's height above the horizon in degrees (NOAA's short formulas, good to about a tenth of a degree). */
    fun height(t: Long, lat: Double, lon: Double): Double {
        val c = (t / 86400.0 + 2440587.5 - 2451545.0) / 36525.0
        val l = Math.toRadians((280.46646 + c * (36000.76983 + c * 0.0003032)) % 360); val m = Math.toRadians(357.52911 + c * (35999.05029 - 0.0001537 * c)); val e = 0.016708634 - c * 0.000042037
        val o = Math.toRadians(125.04 - 1934.136 * c)
        val lam = along(t)
        val ob = Math.toRadians(23.439291 - 0.0130042 * c + 0.00256 * cos(o)); val dec = asin(sin(ob) * sin(lam)); val y = tan(ob / 2).pow(2)
        val eq = 4 * Math.toDegrees(y * sin(2 * l) - 2 * e * sin(m) + 4 * e * y * sin(m) * cos(2 * l) - 0.5 * y * y * sin(4 * l) - 1.25 * e * e * sin(2 * m))
        val minutes = Math.floorMod(t, 86400L) / 60.0 + eq + 4 * lon; val ha = Math.toRadians(minutes / 4 - 180); val p = Math.toRadians(lat)
        return Math.toDegrees(asin((sin(p) * sin(dec) + cos(p) * cos(dec) * cos(ha)).coerceIn(-1.0, 1.0)))
    }
    fun haurwitz(e: Double): Float { if (e <= 0) return 0f; val z = sin(Math.toRadians(e)); return (1098 * z * exp(-0.059 / z)).toFloat() }

    private const val BIN = 5f
    /** Works out the correction once, from readings a quarter hour apart on the days that were bright and smooth. */
    suspend fun load(db: Sql) {
        val site = Climate.place ?: run { sky = null; done = null; return }
        // again each week, when older readings came in, and each day until there are enough clear days
        val key = withContext(Dispatchers.IO) { db.query("SELECT MIN(t) / 86400, MAX(t) / 86400 FROM obs") { it.next(); Triple(site, it.getLong(0), it.getLong(1).let { d -> if (sky == null) -d else d / 7 }) } }; if (done == key) return
        sky = withContext(Dispatchers.IO) { fit(db, site.first, site.second) }; done = if (sky == null) key else Triple(key.first, key.second, abs(key.third).let { if (key.third < 0) it / 7 else it })
    }
    fun fit(db: Sql, lat: Double, lon: Double): Sky? {
        if (Field.SOLAR.col !in Store.columns(db)) return null
        class Day { val v = ArrayList<Float>(); val e = ArrayList<Float>(); val k = ArrayList<Float>() }
        val days = HashMap<Long, Day>(); var slot = Long.MIN_VALUE
        db.query("SELECT t, ${Field.SOLAR.col} FROM obs WHERE ${Field.SOLAR.col} >= 0 ORDER BY t") { r -> while (r.next()) { val t = r.getLong(0); if (t / 900 == slot) continue; slot = t / 900
            val e = height(t, lat, lon); if (e < 5) continue; val h = haurwitz(e); val v = r.getInt(1) / Field.SOLAR.scale
            days.getOrPut(Math.floorDiv(t + (lon * 240).toLong(), 86400L)) { Day() }.let { it.v += v; it.e += e.toFloat(); it.k += min(1.3f, v / h) } } }
        // clear: bright, and without the jumps clouds make
        val clear = days.filter { (_, d) -> d.v.size >= 14 && d.k.max() >= 0.6f && d.k.average() >= 0.5 && (1 until d.v.size - 1).map { abs(d.v[it + 1] - 2 * d.v[it] + d.v[it - 1]) }.average() / max(1f, d.v.max()) < 0.04 }; val good = clear.values
        if (good.size < 5) return null
        val bins = Array(18) { ArrayList<Float>() }; good.forEach { d -> d.e.forEachIndexed { i, e -> bins[min(17, (e / BIN).toInt())] += d.k[i] } }
        val on = bins.indices.filter { bins[it].size >= 10 }; if (on.isEmpty()) return null
        val mid = FloatArray(on.size) { (on[it] + 0.5f) * BIN }; val factor = FloatArray(on.size) { quantile(bins[on[it]].toFloatArray().also { a -> a.sort() }, 0.5f) }
        // the same height is noon in winter and early morning in summer, with other haze and other trees in the way: each day of the year takes the clear days within 45 of it
        val flat = Sky(lat, lon, mid, factor, FloatArray(366) { 1f }, good.size)
        val ratio = clear.map { (day, d) -> yearDay(day) to (d.v.sum() / d.e.sumOf { (haurwitz(it.toDouble()) * flat.plain(it.toDouble())).toDouble() }).toFloat() }
        val season = FloatArray(366) { k -> ratio.filter { (a, _) -> abs(a - k).let { min(it, 366 - it) } <= 45 }.map { it.second }.toFloatArray().also { it.sort() }.let { if (it.size < 5) 1f else quantile(it, 0.5f) } }
        return Sky(lat, lon, mid, factor, season, good.size)
    }
}
