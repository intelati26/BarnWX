package app.ambienttest

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import android.util.Log
import java.io.File

/** Every stored sensor column with the scale prep_db.py used (stored whole number / scale = value). Units: F, %, mph, degrees, hPa, in, W/m2, mi, ug/m3, ppm. */
enum class Field(val col: String, val scale: Float) {
    TEMP("temp", 10f), DEW("dew", 10f), FEELS("feels", 10f), RH("rh", 1f),
    WIND("wind", 10f), GUST("gust", 10f), DIR("dir", 1f), DIR10("dir10", 1f), PRES("pres", 10f), PABS("pabs", 10f),
    RRATE("rrate", 100f), RDAY("rday", 100f), REVENT("revent", 100f), RWEEK("rweek", 100f), RMONTH("rmonth", 100f), RYEAR("ryear", 100f),
    SOLAR("solar", 1f), UV("uv", 1f), LHOUR("lhour", 1f), LDAY("lday", 1f), LDIST("ldist", 10f),
    TIN("tin", 10f), RHIN("rhin", 1f), DEWIN("dewin", 10f), FEELSIN("feelsin", 10f), T1("t1", 10f), RH1("rh1", 1f), DEW1("dew1", 10f), FEELS1("feels1", 10f),
    PM25("pm25", 10f), PM25D("pm25d", 10f), AQI("aqi", 1f), PM25IN("pm25in", 10f), PM10IN("pm10in", 10f), CO2("co2", 1f),
    BOUT("bout", 1f), BIN("bin", 1f), B1("b1", 1f), B25("b25", 1f), BCO2("bco2", 1f), BLIGHT("blight", 1f)
}

/** Readings over [from, to) as one array per sensor; NaN where a sensor reported nothing. */
class Readings(val from: Long, val to: Long, val t: LongArray, private val v: Array<FloatArray>) {
    val size get() = t.size
    operator fun get(f: Field): FloatArray = v[f.ordinal]
    fun last(f: Field): Float = v[f.ordinal].lastOrNull { !it.isNaN() } ?: Float.NaN

    /** Feels-like from the mean wind of the last 10 minutes: Ambient's own value follows each raw wind reading, so it saws up and down. */
    val feels10: FloatArray by lazy {
        val w = get(Field.WIND)
        FloatArray(size) { i ->
            var s = 0f; var n = 0; var j = i
            while (j >= 0 && t[i] - t[j] <= 600) { if (!w[j].isNaN()) { s += w[j]; n++ }; j-- }
            feelsLike(get(Field.TEMP)[i], get(Field.RH)[i], if (n == 0) 0f else s / n)
        }
    }

    /** Counter increases between readings (the counters fall back to 0 at midnight). */
    private fun increments(f: Field): FloatArray {
        val c = get(f); var prev = Float.NaN
        return FloatArray(size) { i ->
            val x = c[i]
            if (x.isNaN()) Float.NaN else { val d = if (prev.isNaN()) 0f else if (x < prev) x else x - prev; prev = x; d }
        }
    }
    val strikes: FloatArray by lazy { increments(Field.LDAY) }
    val strikeDist: FloatArray by lazy { val d = get(Field.LDIST); FloatArray(size) { if (strikes[it] > 0f) d[it] else Float.NaN } }
    val rainTotal: FloatArray by lazy { var s = 0f; val r = increments(Field.RDAY); FloatArray(size) { if (r[it].isNaN()) Float.NaN else { s += r[it]; s } } }
}

class Span(val lo: Float, val mean: Float, val hi: Float)

/** One calendar day (local clock time). Missing values are NaN; times are epoch seconds. */
class Day(
    val day: Int, val start: Long, val end: Long, val n: Int, val tmin: Float, val tminT: Long, val tmax: Float, val tmaxT: Long, val tmean: Float,
    val dmin: Float, val dmax: Float, val rhmin: Float, val rhmax: Float, val vapor: Float, val gust: Float, val gustT: Long, val wmean: Float, val wdir: Float,
    val pmin: Float, val pmax: Float, val dp3: Float, val dp3T: Long, val rain: Float, val wet: Int, val solar: Float, val uv: Float,
    val strikes: Float, val near: Float, val d24: Float, val d24T: Long
) {
    /** Enough readings to compare with other days (a full day has 288). */
    val whole get() = n >= 200
    val midnightHigh get() = tmaxT - start < 3600 || (whole && end - tmaxT <= 3600)
    val date: java.time.LocalDate get() = java.time.LocalDate.of(day / 10000, day / 100 % 100, day % 100)
}

/** Read-only access to the packaged database, with every query timed into logcat (tag BENCH). */
class Db(context: Context) {
    private val db: SQLiteDatabase

    init {
        val f = File(context.filesDir, "ambient_test.db")
        val t0 = SystemClock.elapsedRealtime()
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val copy = !f.exists() || f.lastModified() < installed            // a new install may bring a new database
        if (copy) {
            val tmp = File(context.filesDir, "ambient_test.db.new")
            context.assets.open("ambient_test.db").use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
            check(tmp.renameTo(f)) { "could not put the database in place" }
        }
        db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
        Log.i("BENCH", "database ready: ${if (copy) "copied" else "already there"}, ${SystemClock.elapsedRealtime() - t0} ms, ${f.length() / 1024} KB")
    }

    private inline fun <T> timed(what: String, block: () -> T): T {
        val t0 = SystemClock.elapsedRealtimeNanos()
        val r = block()
        Log.i("BENCH", "$what: ${(SystemClock.elapsedRealtimeNanos() - t0) / 1000} us")
        return r
    }

    fun lastTime(): Long? = timed("last reading time") {
        db.rawQuery("SELECT MAX(t) FROM obs", null).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
    }

    /** Readings in [from, to); only [fields] are read, the rest stay NaN. */
    fun readings(from: Long, to: Long, label: String, fields: List<Field> = Field.entries): Readings = timed(label) {
        db.rawQuery("SELECT t,${fields.joinToString(",") { it.col }} FROM obs WHERE t >= ? AND t < ? ORDER BY t", arrayOf(from.toString(), to.toString())).use { c ->
            val n = c.count
            val empty = FloatArray(n) { Float.NaN }
            val v = Array(Field.entries.size) { empty }
            fields.forEach { v[it.ordinal] = FloatArray(n) }
            val t = LongArray(n)
            while (c.moveToNext()) {
                val i = c.position
                t[i] = c.getLong(0)
                fields.forEachIndexed { k, f -> v[f.ordinal][i] = if (c.isNull(k + 1)) Float.NaN else c.getInt(k + 1) / f.scale }
            }
            Readings(from, to, t, v)
        }
    }

    /** Temperature at the reading nearest [t], within 10 minutes. */
    fun tempNear(t: Long): Float? = timed("temperature 24 h earlier") {
        db.rawQuery("SELECT temp FROM obs WHERE t BETWEEN ? AND ? AND temp IS NOT NULL ORDER BY ABS(t - ?) LIMIT 1", arrayOf("${t - 600}", "${t + 600}", "$t"))
            .use { if (it.moveToFirst()) it.getInt(0) / Field.TEMP.scale else null }
    }

    fun days(): List<Day> = timed("daily table, newest first") {
        val out = ArrayList<Day>(800)
        db.rawQuery("SELECT day,start_t,end_t,n,tmin,tmin_t,tmax,tmax_t,tmean,dmin,dmax,rhmin,rhmax,vp,gust,gust_t,wmean,wdir,pmin,pmax,dp3,dp3_t,rain,wet,solar,uv,strikes,near,d24,d24_t " +
            "FROM daily ORDER BY day DESC", null).use { c ->
            fun Cursor.f(i: Int) = if (isNull(i)) Float.NaN else getFloat(i)
            while (c.moveToNext()) out += Day(
                c.getInt(0), c.getLong(1), c.getLong(2), c.getInt(3), c.f(4), c.getLong(5), c.f(6), c.getLong(7), c.f(8), c.f(9), c.f(10), c.f(11), c.f(12), c.f(13),
                c.f(14), c.getLong(15), c.f(16), c.f(17), c.f(18), c.f(19), c.f(20), c.getLong(21), c.f(22), c.getInt(23), c.f(24), c.f(25), c.f(26), c.f(27), c.f(28), c.getLong(29))
        }
        out
    }
}

/** NWS wind chill at 50 F or below with wind of 3 mph or more, NWS (Rothfusz) heat index at 80 F or above, else the air temperature. F, %, mph. */
fun feelsLike(t: Float, rh: Float, wind: Float): Float {
    if (t <= 50f && wind >= 3f) { val v = Math.pow(wind.toDouble(), 0.16); return (35.74 + 0.6215 * t - 35.75 * v + 0.4275 * t * v).toFloat() }
    if (t >= 80f && !rh.isNaN()) {
        val r = rh.toDouble(); val x = t.toDouble()
        return (-42.379 + 2.04901523 * x + 10.14333127 * r - 0.22475541 * x * r - 0.00683783 * x * x - 0.05481717 * r * r + 0.00122874 * x * x * r + 0.00085282 * x * r * r - 0.00000199 * x * x * r * r).toFloat()
    }
    return t
}
