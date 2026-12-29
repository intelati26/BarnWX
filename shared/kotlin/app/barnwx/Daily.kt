package app.barnwx

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.*

/**
 * The daily table worked out in the app, for days that gain readings from an update or an import.
 * The same arithmetic as tools/prep_db.py, which builds it on the computer: change one, change the other.
 */
object Daily {
    private val USED = listOf(Field.TEMP, Field.DEW, Field.RH, Field.WIND, Field.GUST, Field.DIR, Field.PRES, Field.RDAY, Field.SOLAR, Field.UV, Field.LDAY, Field.LDIST)

    fun dayOf(t: Long, zone: ZoneId): LocalDate = Instant.ofEpochSecond(t).atZone(zone).toLocalDate()
    private fun midnight(d: LocalDate, zone: ZoneId) = d.atStartOfDay(zone).toEpochSecond()
    private fun key(d: LocalDate) = d.year * 10000 + d.monthValue * 100 + d.dayOfMonth

    /** Rows for [days], sorted. Call inside a transaction. */
    fun rebuild(db: Sql, days: List<LocalDate>, zone: ZoneId) {
        var i = 0
        while (i < days.size) {                        // one query per run of nearby days, at most 60 at a time
            var j = i
            while (j + 1 < days.size && j - i < 59 && days[j + 1].toEpochDay() - days[j].toEpochDay() <= 2) j++
            run(db, days.subList(i, j + 1), zone)
            i = j + 1
        }
    }

    /**
     * How far (F) the temperature can stray beyond the readings on both sides of a gap, by minutes missing: 99% of gaps cut into this
     * station's complete days stayed within it. A shorter gap than the first hardly ever hides a low or high; a longer one than the last always may.
     */
    private val STRAY = listOf(60.0 to 2.0, 120.0 to 3.0, 240.0 to 5.9, 480.0 to 11.5)
    private fun stray(minutes: Double): Double {
        val j = STRAY.indexOfFirst { minutes <= it.first }
        if (j < 0) return Double.POSITIVE_INFINITY
        if (j == 0) return STRAY[0].second
        val (a, x) = STRAY[j - 1]; val (b, y) = STRAY[j]
        return x + (y - x) * (minutes - a) / (b - a)
    }

    /**
     * Whether the day's low, and its high, may lie in a gap: an hour or more of it missing, with a reading beside the gap close enough to the
     * low or high found. The end of the newest day is not a gap yet. The very first day has nothing before it, so its start counts as one.
     */
    private fun open(db: Sql, times: List<Long>, temps: List<Double>, start: Long, end: Long): Pair<Boolean, Boolean> {
        fun beside(where: String, t: Long) = db.query("SELECT t, temp FROM obs WHERE t $where ? AND temp IS NOT NULL ORDER BY t ${if (where == "<") "DESC" else "ASC"} LIMIT 1", t) {
            if (it.next()) it.getLong(0) to it.getInt(1) / Field.TEMP.scale.toDouble() else null
        }
        val all = listOfNotNull(beside("<", start)) + times.zip(temps) + listOfNotNull(beside(">=", end))
        val low = temps.min(); val high = temps.max()
        var l = false; var h = false
        if (all[0].first >= start && all[0].first - start >= 3600) { l = true; h = true }
        for (i in 1 until all.size) {
            val (t0, a) = all[i - 1]; val (t1, b) = all[i]
            if (min(t1, end) - max(t0 + 300, start) < 3600) continue
            val s = stray((t1 - t0 - 300) / 60.0)
            if (min(a, b) - s < low) l = true
            if (max(a, b) + s > high) h = true
        }
        return l to h
    }

    private class Raw(val t: LongArray, val v: Array<IntArray?>) {
        fun has(f: Field, i: Int) = v[f.ordinal]!![i] != Int.MIN_VALUE
        fun raw(f: Field, i: Int) = v[f.ordinal]!![i]
        operator fun get(f: Field, i: Int): Double = raw(f, i) / f.scale.toDouble()
    }

    private fun load(db: Sql, from: Long, to: Long): Raw =
        db.query("SELECT t,${USED.joinToString(",") { it.col }} FROM obs WHERE t >= ? AND t < ? ORDER BY t", from, to) { c ->
            val n = c.count
            val v = arrayOfNulls<IntArray>(Field.entries.size)
            USED.forEach { v[it.ordinal] = IntArray(n) }
            val t = LongArray(n)
            var i = -1
            while (c.next()) {
                i++
                t[i] = c.getLong(0)
                USED.forEachIndexed { k, f -> v[f.ordinal]!![i] = if (c.isNull(k + 1)) Int.MIN_VALUE else c.getInt(k + 1) }
            }
            Raw(t, v)
        }

    /**
     * Rain and strikes are counters that fall back to 0 at midnight, which shows as a lower value. After an outage past midnight the new day's count can already be
     * higher than the old one's, and then nothing shows it. A few minutes past midnight a station may still send the old count.
     */
    fun restarted(before: Long, now: Long, zone: ZoneId): Boolean = now - before > 900 && dayOf(now - 600, zone) > dayOf(before, zone)

    /** Follows a day counter from reading to reading, in the order of time; [p] is its value before the first and the time of it. */
    class Counter(private val zone: ZoneId, p: Pair<Double, Long>? = null) {
        private var was = p?.first ?: Double.NaN; private var at = p?.second ?: 0L; private var start = 0L; private var end = 0L
        private var old = false          // the last reading was past midnight and still had the old day's count
        /** What the last reading added fell before midnight, all or most of it: it is the day's before the reading's. */
        var early = false; private set
        /** How much the counter, now at [v], has gone up since the reading before. */
        fun next(v: Double, t: Long): Double {
            if (t !in start until end) { val d = dayOf(t, zone); start = midnight(d, zone); end = midnight(d.plusDays(1), zone) }
            val known = !was.isNaN(); val soon = t - start <= 600
            val again = known && (v < was || restarted(at, t, zone) || old && !soon && t - at > 900)
            early = known && !again && at < start && start - at > t - start
            old = soon && !again && if (known) (at < start || old) && (was > 0 || early) else t == start && v > 0
            val by = if (!known) 0.0 else if (again) v else v - was
            was = v; at = t; return by
        }
    }

    /** The counter's last value before [t] and its time, for the first increase of the window. */
    private fun before(db: Sql, f: Field, t: Long): Pair<Double, Long>? =
        db.query("SELECT ${f.col}, t FROM obs WHERE t < ? AND ${f.col} IS NOT NULL ORDER BY t DESC LIMIT 1", t) { if (it.next()) it.getInt(0) / f.scale.toDouble() to it.getLong(1) else null }

    private fun run(db: Sql, days: List<LocalDate>, zone: ZoneId) {
        val from = midnight(days.first(), zone); val to = midnight(days.last().plusDays(1), zone)
        val r = load(db, from - 90000, to + 601)       // a day and an hour earlier, for the 3 h and 24 h changes; and what is read just after midnight of the day before
        fun index(t: Long) = r.t.binarySearch(t).let { if (it >= 0) it else -it - 1 }
        // value per 5-minute slot; a later reading in the same slot wins
        fun slots(f: Field) = HashMap<Long, Double?>(r.t.size * 2).also { m -> for (i in r.t.indices) m[r.t[i] / 300] = if (r.has(f, i)) r[f, i] else null }
        val tempAt = slots(Field.TEMP); val presAt = slots(Field.PRES)

        // hourly reports carry the rain of the hour before them
        val (apart, each) = if (Airport.home(db) != null) 4500L to 60 else 1800L to 5
        for (day in days) {
            val start = midnight(day, zone); val end = midnight(day.plusDays(1), zone)
            val a = index(start); val b = index(end)
            fun rows(f: Field) = (a until b).filter { r.has(f, it) }
            val temps = rows(Field.TEMP)
            if (temps.isEmpty()) { db.exec("DELETE FROM daily WHERE day = ?", key(day)); continue }

            var rain = 0.0; var strikes = 0.0; var near: Double? = null; var wet = 0L; var spell = 0L; var lastWet: Long? = null; var lightning = false; var gauge = false
            val rained = Counter(zone, before(db, Field.RDAY, start)); val struck = Counter(zone, before(db, Field.LDAY, start))
            // the first reading of the next day can have the last rain of this one, as this day's first can have that of the day before
            val tail = index(end + 601); var moreRain = true; var moreStrikes = true
            for (i in a until tail) {
                val after = i >= b
                if (r.has(Field.RDAY, i) && moreRain) {
                    if (after) moreRain = false else gauge = true
                    val up = rained.next(r[Field.RDAY, i], r.t[i]); val inc = if (rained.early == after) up else 0.0
                    rain += inc
                    if (inc > 0) {                      // a wet spell: rain tips no more than 30 minutes apart, or hours that follow each other
                        val last = lastWet
                        if (last == null || r.t[i] - last > apart) spell = r.t[i]
                        lastWet = r.t[i]; wet = max(wet, (r.t[i] - spell) / 60 + each)
                    }
                }
                if (r.has(Field.LDAY, i) && moreStrikes) {
                    if (after) moreStrikes = false else lightning = true
                    val up = struck.next(r[Field.LDAY, i], r.t[i]); val inc = if (struck.early == after) up else 0.0
                    strikes += inc
                    if (inc > 0 && r.has(Field.LDIST, i)) near = min(near ?: 99.0, r[Field.LDIST, i])
                }
            }

            /** Largest change over [back] seconds that ends in this day, and when. */
            fun change(at: HashMap<Long, Double?>, f: Field, back: Long): Pair<Double?, Long?> {
                var best: Double? = null; var whenT: Long? = null
                for (i in rows(f)) {
                    val p = at[(r.t[i] - back) / 300] ?: continue
                    val d = r[f, i] - p
                    if (best == null || abs(d) > abs(best)) { best = d; whenT = r.t[i] }
                }
                return best to whenT
            }

            fun low(f: Field) = rows(f).minOfOrNull { r[f, it] }
            fun high(f: Field) = rows(f).maxOfOrNull { r[f, it] }
            fun mean(f: Field) = rows(f).let { q -> if (q.isEmpty()) null else q.sumOf { r[f, it] } / q.size }
            /** First time the largest or smallest value was reached. */
            fun first(q: List<Int>, f: Field, sign: Int): Int? = q.maxWithOrNull(compareBy<Int> { sign * r.raw(f, it) }.thenByDescending { r.t[it] })

            var x = 0.0; var y = 0.0; var blown = false
            for (i in a until b) if (r.has(Field.WIND, i) && r.raw(Field.WIND, i) != 0 && r.has(Field.DIR, i)) {
                blown = true; val w = r[Field.WIND, i]; val d = Math.toRadians(r[Field.DIR, i]); x += w * sin(d); y += w * cos(d)
            }
            val dew = rows(Field.DEW)
            val vapor = if (dew.isEmpty()) null else dew.sumOf { val c = (r[Field.DEW, it] - 32) / 1.8; 6.112 * exp(17.67 * c / (c + 243.5)) } / dew.size
            val lo = first(temps, Field.TEMP, -1)!!; val hi = first(temps, Field.TEMP, 1)!!
            val gust = first(rows(Field.GUST), Field.GUST, 1)
            val (lowOpen, highOpen) = open(db, temps.map { r.t[it] }, temps.map { r[Field.TEMP, it] }, start, end)
            val d3 = change(presAt, Field.PRES, 10800); val d24 = change(tempAt, Field.TEMP, 86400)

            db.put("daily", "REPLACE",
                "day" to key(day), "start_t" to start, "end_t" to end, "n" to temps.size,
                "tmin" to r[Field.TEMP, lo], "tmin_t" to r.t[lo], "tmax" to r[Field.TEMP, hi], "tmax_t" to r.t[hi], "tmean" to mean(Field.TEMP),
                "dmin" to low(Field.DEW), "dmax" to high(Field.DEW), "rhmin" to low(Field.RH), "rhmax" to high(Field.RH), "vp" to vapor,
                "gust" to (gust?.let { r[Field.GUST, it] }), "gust_t" to (gust?.let { r.t[it] }), "wmean" to mean(Field.WIND),
                "wdir" to (if (blown) (Math.toDegrees(atan2(x, y)) + 360) % 360 else null),
                "pmin" to low(Field.PRES), "pmax" to high(Field.PRES), "dp3" to d3.first, "dp3_t" to d3.second,
                "rain" to (if (gauge) Math.round(rain * 100) / 100.0 else null), "wet" to wet, "solar" to high(Field.SOLAR), "uv" to high(Field.UV),
                "strikes" to (if (lightning) strikes.toInt() else null), "near" to near, "d24" to d24.first, "d24_t" to d24.second, "low_open" to (if (lowOpen) 1 else 0), "high_open" to (if (highOpen) 1 else 0))
        }
    }
}
