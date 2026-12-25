package app.barnwx


/** Every stored sensor column, its name in Ambient's records and the scale prep_db.py used (stored whole number / scale = value). Units: F, %, mph, degrees, hPa, in, W/m2, mi, ug/m3, ppm. */
enum class Field(val col: String, val ambient: String, val scale: Float) {
    TEMP("temp", "tempf", 10f), DEW("dew", "dewPoint", 10f), FEELS("feels", "feelsLike", 10f), RH("rh", "humidity", 1f),
    WIND("wind", "windspeedmph", 10f), GUST("gust", "windgustmph", 10f), DIR("dir", "winddir", 1f), DIR10("dir10", "winddir_avg10m", 1f), PRES("pres", "baromrelin", 10f), PABS("pabs", "baromabsin", 10f),
    RRATE("rrate", "hourlyrainin", 100f), RDAY("rday", "dailyrainin", 100f), REVENT("revent", "eventrainin", 100f), RWEEK("rweek", "weeklyrainin", 100f), RMONTH("rmonth", "monthlyrainin", 100f), RYEAR("ryear", "yearlyrainin", 100f),
    SOLAR("solar", "solarradiation", 1f), UV("uv", "uv", 1f), LHOUR("lhour", "lightning_hour", 1f), LDAY("lday", "lightning_day", 1f), LDIST("ldist", "lightning_distance", 10f),
    TIN("tin", "tempinf", 10f), RHIN("rhin", "humidityin", 1f), DEWIN("dewin", "dewPointin", 10f), FEELSIN("feelsin", "feelsLikein", 10f), T1("t1", "temp1f", 10f), RH1("rh1", "humidity1", 1f), DEW1("dew1", "dewPoint1", 10f), FEELS1("feels1", "feelsLike1", 10f),
    PM25("pm25", "pm25", 10f), PM25D("pm25d", "pm25_24h", 10f), AQI("aqi", "aqi_pm25", 1f), PM25IN("pm25in", "pm25_in_aqin", 10f), PM10IN("pm10in", "pm10_in_aqin", 10f), CO2("co2", "co2_in_aqin", 1f),
    BOUT("bout", "battout", 1f), BIN("bin", "battin", 1f), B1("b1", "batt1", 1f), B25("b25", "batt_25", 1f), BCO2("bco2", "batt_co2", 1f), BLIGHT("blight", "batt_lightning", 1f)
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
    val strikes: Float, val near: Float, val d24: Float, val d24T: Long,
    /** Readings are missing where the real low, or high, may have been. */
    val lowOpen: Boolean, val highOpen: Boolean
) {
    /** Enough readings to compare with other days (a full day has 288). */
    val whole get() = n >= 200
    fun low(dec: Int = 0) = (if (lowOpen) "\u2264" else "") + num(tmin, dec) + "\u00B0"
    fun high(dec: Int = 0) = (if (highOpen) "\u2265" else "") + num(tmax, dec) + "\u00B0"
    val midnightHigh get() = tmaxT - start < 3600 || (whole && end - tmaxT <= 3600)
    val date: java.time.LocalDate get() = java.time.LocalDate.of(day / 10000, day / 100 % 100, day % 100)
}

/** The stored readings (see Store), with every query timed into the log (tag BENCH). */
class Db private constructor(place: Place) {
    val sql: Sql

    init {
        val t0 = System.nanoTime()
        sql = Store.open(place)
        logBench("database ready: ${(System.nanoTime() - t0) / 1_000_000} ms")
    }

    companion object {
        private var one: Db? = null
        /** The one database of this process: the screens, the widget and the background update must not each open their own. */
        @Synchronized
        fun shared(place: Place): Db = one ?: Db(place).also { one = it }
    }

    fun rainOn(day: java.time.LocalDate): Float = sql.query("SELECT rain FROM daily WHERE day = ?", day.year * 10000 + day.monthValue * 100 + day.dayOfMonth) {
        if (it.next() && !it.isNull(0)) it.getFloat(0) else Float.NaN
    }

    fun count(): Long = sql.query("SELECT COUNT(*) FROM obs") { it.next(); it.getLong(0) }

    private inline fun <T> timed(what: String, block: () -> T): T {
        val t0 = System.nanoTime()
        val r = block()
        logBench("$what: ${(System.nanoTime() - t0) / 1000} us")
        return r
    }

    fun lastTime(): Long? = timed("last reading time") {
        sql.query("SELECT MAX(t) FROM obs") { if (it.next() && !it.isNull(0)) it.getLong(0) else null }
    }

    /** Readings in [from, to); only [fields] are read, the rest stay NaN. */
    fun readings(from: Long, to: Long, label: String, fields: List<Field> = Field.entries): Readings = timed(label) {
        sql.query("SELECT t,${fields.joinToString(",") { it.col }} FROM obs WHERE t >= ? AND t < ? ORDER BY t", from, to) { c ->
            val n = c.count
            val empty = FloatArray(n) { Float.NaN }
            val v = Array(Field.entries.size) { empty }
            fields.forEach { v[it.ordinal] = FloatArray(n) }
            val t = LongArray(n)
            var i = -1
            while (c.next()) {
                i++
                t[i] = c.getLong(0)
                fields.forEachIndexed { k, f -> v[f.ordinal][i] = if (c.isNull(k + 1)) Float.NaN else c.getInt(k + 1) / f.scale }
            }
            Readings(from, to, t, v)
        }
    }

    /** Temperature at the reading nearest [t], within 10 minutes. */
    fun tempNear(t: Long): Float? = timed("temperature 24 h earlier") {
        sql.query("SELECT temp FROM obs WHERE t BETWEEN ? AND ? AND temp IS NOT NULL ORDER BY ABS(t - ?) LIMIT 1", t - 600, t + 600, t) {
            if (it.next()) it.getInt(0) / Field.TEMP.scale else null
        }
    }

    fun days(): List<Day> = timed("daily table, newest first") {
        val out = ArrayList<Day>(800)
        sql.query("SELECT day,start_t,end_t,n,tmin,tmin_t,tmax,tmax_t,tmean,dmin,dmax,rhmin,rhmax,vp,gust,gust_t,wmean,wdir,pmin,pmax,dp3,dp3_t,rain,wet,solar,uv,strikes,near,d24,d24_t,low_open,high_open " +
            "FROM daily ORDER BY day DESC") { c ->
            fun Rows.f(i: Int) = if (isNull(i)) Float.NaN else getFloat(i)
            while (c.next()) out += Day(
                c.getInt(0), c.getLong(1), c.getLong(2), c.getInt(3), c.f(4), c.getLong(5), c.f(6), c.getLong(7), c.f(8), c.f(9), c.f(10), c.f(11), c.f(12), c.f(13),
                c.f(14), c.getLong(15), c.f(16), c.f(17), c.f(18), c.f(19), c.f(20), c.getLong(21), c.f(22), c.getInt(23), c.f(24), c.f(25), c.f(26), c.f(27), c.f(28), c.getLong(29), c.getInt(30) == 1, c.getInt(31) == 1)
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
