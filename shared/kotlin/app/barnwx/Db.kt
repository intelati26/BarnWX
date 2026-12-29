package app.barnwx


/** Readings over [from, to) as one array per sensor; NaN where a sensor reported nothing. */
class Readings(val from: Long, val to: Long, val t: LongArray, private val v: Array<FloatArray>, private val whole: Map<Field, Long> = emptyMap(),
               /** When these are hourly values (Db.hourly): every reading of a few sensors, for what cannot be worked out from an hour's mean. */
               val raw: Readings? = null) {
    /** Readings further apart than this, in seconds, have a gap between them. */
    val gap get() = if (raw == null) 1200L else 7200L
    /** One value for each hour from every reading's; NaN for an hour with none. What is read at 5:00 fell before it, so it is the 4 o'clock hour's if that has readings. */
    private fun hours(a: FloatArray, join: (Float, Float) -> Float): FloatArray { val out = FloatArray(size) { Float.NaN }; val at = raw!!.t; var i = 0
        for (k in a.indices) { if (a[k].isNaN()) continue; while (i < size && hourAt(t[i]) < hourAt(at[k] - 1)) i++; if (i < size && hourAt(t[i]) <= hourAt(at[k])) out[i] = if (out[i].isNaN()) a[k] else join(out[i], a[k]) }
        return out }
    val size get() = t.size
    /** Temperature against 24 hours before, filled in where it is shown (Db.change24). */
    var change: FloatArray? = null
    operator fun get(f: Field): FloatArray = v[f.ordinal]
    /** The sensors that reported anything. */
    val seen: Set<Field> by lazy { Field.entries.filterTo(HashSet()) { !last(it).isNaN() } }
    /** These readings with one more after them, as whole numbers in Field order. */
    fun plus(at: Long, row: Array<Long?>) = Readings(at - 86400 + 1, at + 1, t + at, Array(v.size) { i -> FloatArray(size + 1) { k -> if (k < size) v[i][k] else row[i]?.let { x -> x / Field.entries[i].scale } ?: Float.NaN } },
        whole + listOf(Field.RLAST, Field.LTIME).mapNotNull { f -> row[f.ordinal]?.let { f to it } }).let { r -> if (r.t[0] >= r.from) r else r.from(r.from) }
    private fun from(start: Long): Readings { val k = t.indexOfFirst { it >= start }; return Readings(start, to, t.copyOfRange(k, size), Array(v.size) { v[it].copyOfRange(k, size) }, whole) }
    /** Only those from [start] on. */
    fun since(start: Long): Readings { if (start <= from) return this; val k = t.indexOfFirst { it >= start }.let { if (it < 0) size else it }; return Readings(start, to, t.copyOfRange(k, size), Array(v.size) { v[it].copyOfRange(k, size) }, whole).also { it.change = change?.copyOfRange(k, size) } }
    /** The last value of a time, which a Float is too coarse to hold. */
    fun lastWhole(f: Field): Long = whole[f] ?: 0
    fun last(f: Field): Float = v[f.ordinal].lastOrNull { !it.isNaN() } ?: Float.NaN

    /** The mean wind of the last 10 minutes; NaN without any. */
    private val wind10: FloatArray by lazy {
        val w = get(Field.WIND)
        FloatArray(size) { i ->
            var s = 0f; var n = 0; var j = i
            while (j >= 0 && t[i] - t[j] <= 600) { if (!w[j].isNaN()) { s += w[j]; n++ }; j-- }
            if (n == 0) Float.NaN else s / n
        }
    }
    /** Feels-like from the mean wind of the last 10 minutes: Ambient's own value follows each raw wind reading, so it saws up and down. */
    val feels10: FloatArray by lazy { FloatArray(size) { i -> feelsLike(get(Field.TEMP)[i], get(Field.RH)[i], wind10[i].let { if (it.isNaN()) 0f else it }) } }
    /** The fewest minutes in which skin could freeze at any of these readings; null when it never would within 30. */
    val frostbite: Int? by lazy { t.indices.mapNotNull { frostbite(get(Field.TEMP)[it], wind10[it]) }.minOrNull() }

    /** Heat stress (WBGT) worked out from the other sensors (Heat). */
    val heat: FloatArray by lazy { Heat.line(this) }
    /** Heat stress now: the station's own, or the estimate. */
    val stress: Float get() = last(Field.WBGT).let { if (it.isNaN()) heat.lastOrNull { x -> !x.isNaN() } ?: Float.NaN else it }

    /** Counter increases between readings (the counters fall back to 0 at midnight; see Daily.Counter). */
    private fun increments(f: Field, early: BooleanArray? = null): FloatArray {
        if (raw != null) return hours(raw.increments(f)) { a, b -> a + b }
        val c = get(f); val n = Daily.Counter(zone)
        return FloatArray(size) { i -> if (c[i].isNaN()) Float.NaN else n.next(c[i].toDouble(), t[i]).toFloat().also { early?.set(i, n.early) } }
    }
    /** The readings just after midnight whose rain is the day's before. */
    val rainEarly: BooleanArray by lazy { BooleanArray(size).also { increments(Field.RDAY, it) } }
    /** Water in the air, hPa, from the dew point: the same formula as the day's mean in Daily.kt. Unlike humidity it does not swing with the temperature. */
    val vapor: FloatArray by lazy { val d = get(Field.DEW); FloatArray(size) { val c = (d[it] - 32) / 1.8f; if (d[it].isNaN()) Float.NaN else 6.112f * kotlin.math.exp(17.67f * c / (c + 243.5f)) } }
    val strikes: FloatArray by lazy { increments(Field.LDAY) }
    val strikeDist: FloatArray by lazy { if (raw != null) return@lazy hours(raw.strikeDist) { a, b -> minOf(a, b) }; val d = get(Field.LDIST); FloatArray(size) { if (strikes[it] > 0f) d[it] else Float.NaN } }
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
    val lowOpen: Boolean, val highOpen: Boolean,
    /** The user says that the rain gauge did not work: [rain] is unknown. */
    val gaugeOff: Boolean = false,
    /** Readings in a full day: 288, or fewer from a station that reports less often. */
    val full: Int = 288
) {
    /** Enough readings to compare with other days: 200 of 288, 34 of 48, 17 of 24. */
    val whole get() = n * 288 >= 200 * full
    fun low(dec: Int = 0) = (if (lowOpen) "\u2264" else "") + Show.TEMP(tmin, dec)
    fun high(dec: Int = 0) = (if (highOpen) "\u2265" else "") + Show.TEMP(tmax, dec)
    val midnightHigh get() = tmaxT - start < 3600 || (whole && end - tmaxT <= 3600)
    val date: java.time.LocalDate get() = java.time.LocalDate.of(day / 10000, day / 100 % 100, day % 100)
}

/** The stored readings (see Store), with every query timed into the log (tag BENCH). */
class Db internal constructor(place: Place) {
    val sql: Sql
    /** Where it lives; what can be fetched again is kept beside it. */
    val folder: java.io.File = place.db.absoluteFile.parentFile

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
        /** Starts over beside a damaged database; returns the name that one has now (see Store.aside). */
        @Synchronized
        fun again(place: Place): String { one?.let { runCatching { it.sql.close() } }; one = null; return Store.aside(place.db) }
    }

    /** A day as the daily table has it: 20261231. */
    private fun number(d: java.time.LocalDate) = d.year * 10000 + d.monthValue * 100 + d.dayOfMonth
    fun rainOn(day: java.time.LocalDate): Float = if (Gauge.stored(sql).any { day in it }) Float.NaN else sql.query("SELECT rain FROM daily WHERE day = ?", day.year * 10000 + day.monthValue * 100 + day.dayOfMonth) {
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

    /** Readings in [from, to); only the sensors in [only] are read, the rest stay NaN. */
    fun readings(from: Long, to: Long, label: String, only: List<Field> = Field.entries): Readings = timed(label) {
        val have = Store.columns(sql); val fields = only.filter { it.col in have }
        sql.query("SELECT t,${fields.joinToString(",") { it.col }} FROM obs WHERE t >= ? AND t < ? ORDER BY t", from, to) { c ->
            val n = c.count
            val empty = FloatArray(n) { Float.NaN }
            val v = Array(Field.entries.size) { empty }
            fields.forEach { v[it.ordinal] = FloatArray(n) }
            val t = LongArray(n)
            val whole = HashMap<Field, Long>(); val times = listOf(Field.RLAST, Field.LTIME).map { it to fields.indexOf(it) }.filter { it.second >= 0 }
            var i = -1
            while (c.next()) {
                i++
                t[i] = c.getLong(0)
                fields.forEachIndexed { k, f -> v[f.ordinal][i] = if (c.isNull(k + 1)) Float.NaN else c.getInt(k + 1) / f.scale }
                times.forEach { (f, k) -> if (!c.isNull(k + 1)) whole[f] = c.getLong(k + 1) }
            }
            Readings(from, to, t, v, whole)
        }
    }

    /** The same for a long stretch, one value an hour: the mean, or the highest of what is a peak, a count or a state. Rain, strikes and wind direction come from every reading. */
    fun hourly(from: Long, to: Long): Readings = timed("hourly, every sensor") {
        val have = Store.columns(sql); val fields = Field.entries.filter { it.col in have }; val raw = readings(from, to, "rain and wind, every reading", listOf(Field.RDAY, Field.LDAY, Field.LDIST, Field.WIND, Field.GUST, Field.GDIR) + Field.TURNS)
        val t = ArrayList<Long>(); val rows = ArrayList<FloatArray>(); var whole = mapOf<Field, Long>(); val last = listOf(Field.RLAST, Field.LTIME).map { it to fields.indexOf(it) }.filter { it.second >= 0 }
        sql.query("SELECT (MIN(t) + MAX(t)) / 2, ${fields.joinToString(",") { if (it in Field.PEAKS) "MAX(${it.col})" else "CAST(ROUND(AVG(${it.col})) AS INTEGER)" }} FROM obs WHERE t >= ? AND t < ? GROUP BY $HOURS ORDER BY $HOURS", from, to) { c ->
            while (c.next()) { t += c.getLong(0); rows += FloatArray(fields.size) { k -> if (c.isNull(k + 1)) Float.NaN else c.getInt(k + 1) / fields[k].scale }; last.forEach { (f, k) -> if (!c.isNull(k + 1)) whole = whole + (f to c.getLong(k + 1)) } } }
        val v = Array(Field.entries.size) { FloatArray(0) }; val none = FloatArray(rows.size) { Float.NaN }; v.fill(none); fields.forEachIndexed { k, f -> v[f.ordinal] = FloatArray(rows.size) { rows[it][k] } }
        Field.TURNS.filter { it in fields }.forEach { f -> val x = DoubleArray(rows.size); val y = DoubleArray(rows.size); val a = raw[f]; var i = 0          // the mean of directions, not of their numbers: 350 and 10 make 0
            for (k in a.indices) { if (a[k].isNaN()) continue; while (hourAt(t[i]) < hourAt(raw.t[k])) i++; val r = Math.toRadians(a[k].toDouble()); x[i] += kotlin.math.sin(r); y[i] += kotlin.math.cos(r) }
            v[f.ordinal] = FloatArray(rows.size) { if (kotlin.math.hypot(x[it], y[it]) < 1e-6) Float.NaN else ((Math.toDegrees(kotlin.math.atan2(x[it], y[it])) + 360) % 360).toFloat() } }
        val was = HashMap<Long, Float>(); if (Field.TEMP.col in have) sql.query("SELECT $HOURS, AVG(temp) FROM obs WHERE t >= ? AND t < ? AND temp IS NOT NULL GROUP BY 1", hourStart(hourAt(from)) - 86400, to - 86400) { c -> while (c.next()) was[c.getLong(0)] = c.getFloat(1) / Field.TEMP.scale }
        Readings(from, to, t.toLongArray(), v, whole, raw).also { r -> r.change = FloatArray(r.size) { r[Field.TEMP][it] - (was[hourAt(r.t[it]) - 24] ?: Float.NaN) } }
    }

    /** The sensors that reported anything in the month up to [last]: what this station has now. */
    fun seen(last: Long): Set<Field> = timed("which sensors") {
        val have = Store.columns(sql); val fields = Field.entries.filter { it.col in have }
        sql.query("SELECT ${fields.joinToString(",") { "MAX(${it.col})" }} FROM obs WHERE t > ? AND t <= ?", last - 30 * 86400L, last) { c -> c.next(); fields.filterIndexedTo(HashSet()) { i, _ -> !c.isNull(i) } }
    }

    /** Temperature at the reading nearest [t], within 10 minutes. */
    fun tempNear(t: Long): Float? = timed("temperature 24 h earlier") {
        sql.query("SELECT temp FROM obs WHERE t BETWEEN ? AND ? AND temp IS NOT NULL ORDER BY ABS(t - ?) LIMIT 1", t - 600, t + 600, t) {
            if (it.next()) it.getInt(0) / Field.TEMP.scale else null
        }
    }

    /** An airport reports hourly; some stations are kept at Ambient every half hour, which shows once there are a few days and none has more. */
    private fun full(): Int = if (Airport.home(sql) != null) 24 else sql.query("SELECT MAX(n), COUNT(*) FROM daily") { it.next(); if (!it.isNull(0) && it.getInt(1) > 3 && it.getInt(0) in 36..50) 48 else 288 }

    fun days(): List<Day> = timed("daily table, newest first") {
        val out = ArrayList<Day>(800); val full = full(); val off = Gauge.stored(sql).map { s -> number(s.start)..number(s.endInclusive) }
        sql.query("SELECT day,start_t,end_t,n,tmin,tmin_t,tmax,tmax_t,tmean,dmin,dmax,rhmin,rhmax,vp,gust,gust_t,wmean,wdir,pmin,pmax,dp3,dp3_t,rain,wet,solar,uv,strikes,near,d24,d24_t,low_open,high_open " +
            "FROM daily ORDER BY day DESC") { c ->
            fun Rows.f(i: Int) = if (isNull(i)) Float.NaN else getFloat(i)
            while (c.next()) { val none = off.any { c.getInt(0) in it }; out += Day(
                c.getInt(0), c.getLong(1), c.getLong(2), c.getInt(3), c.f(4), c.getLong(5), c.f(6), c.getLong(7), c.f(8), c.f(9), c.f(10), c.f(11), c.f(12), c.f(13),
                c.f(14), c.getLong(15), c.f(16), c.f(17), c.f(18), c.f(19), c.f(20), c.getLong(21), if (none) Float.NaN else c.f(22), if (none) 0 else c.getInt(23), c.f(24), c.f(25), c.f(26), c.f(27), c.f(28), c.getLong(29), c.getInt(30) == 1, c.getInt(31) == 1, none, full) }
        }
        out
    }
}

/** The warmest air, °F, in which skin freezes in 30, 10 and 5 minutes at a wind of 5, 10, 15 and so on to 60 mph: read off the National Weather Service's wind chill chart, whose columns are 5 degrees apart. */
private val skin = listOf(30 to intArrayOf(-10, -5, 0, 0, 0, 5, 5, 5, 5, 5, 10, 10), 10 to intArrayOf(-35, -25, -20, -15, -10, -10, -5, -5, -5, -5, 0, 0), 5 to intArrayOf(-99, -99, -40, -35, -30, -25, -20, -20, -15, -15, -15, -10))
/** Minutes in which bare skin can freeze, 30, 10 or 5, at an air temperature of [t] °F and a [wind] in mph; null when it takes longer or there is no wind to speak of. It goes by both: the same wind chill freezes faster in a strong wind. */
fun frostbite(t: Float, wind: Float): Int? { if (t.isNaN() || !(wind >= 3f)) return null; val k = (Math.round(wind / 5) - 1).coerceIn(0, 11); return skin.lastOrNull { t <= it.second[k] && it.second[k] > -99 }?.first }

/** NWS wind chill at 50 F or below with wind of 3 mph or more, NWS (Rothfusz) heat index at 80 F or above, else the air temperature. F, %, mph. */
fun feelsLike(t: Float, rh: Float, wind: Float): Float {
    if (t <= 50f && wind >= 3f) { val v = Math.pow(wind.toDouble(), 0.16); return (35.74 + 0.6215 * t - 35.75 * v + 0.4275 * t * v).toFloat() }
    if (t >= 80f && !rh.isNaN()) {
        val r = rh.toDouble(); val x = t.toDouble()
        val fix = if (r < 13 && x <= 112) -(13 - r) / 4 * Math.sqrt((17 - Math.abs(x - 95)) / 17) else if (r > 85 && x <= 87) (r - 85) / 10 * (87 - x) / 5 else 0.0          // NWS's corrections for very dry and very humid air
        return (fix - 42.379 + 2.04901523 * x + 10.14333127 * r - 0.22475541 * x * r - 0.00683783 * x * x - 0.05481717 * r * r + 0.00122874 * x * x * r + 0.00085282 * x * r * r - 0.00000199 * x * x * r * r).toFloat()
    }
    return t
}
