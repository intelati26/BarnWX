package app.barnwx

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.*

/**
 * The daily table worked out on the phone, for days that gain readings from an update or an import.
 * The same arithmetic as tools/prep_db.py, which builds it on the computer: change one, change the other.
 */
object Daily {
    private val USED = listOf(Field.TEMP, Field.DEW, Field.RH, Field.WIND, Field.GUST, Field.DIR, Field.PRES, Field.RDAY, Field.SOLAR, Field.UV, Field.LDAY, Field.LDIST)

    fun dayOf(t: Long, zone: ZoneId): LocalDate = Instant.ofEpochSecond(t).atZone(zone).toLocalDate()
    private fun midnight(d: LocalDate, zone: ZoneId) = d.atStartOfDay(zone).toEpochSecond()
    private fun key(d: LocalDate) = d.year * 10000 + d.monthValue * 100 + d.dayOfMonth

    /** Rows for [days], sorted. Call inside a transaction. */
    fun rebuild(db: SQLiteDatabase, days: List<LocalDate>, zone: ZoneId) {
        var i = 0
        while (i < days.size) {                        // one query per run of nearby days, at most 60 at a time
            var j = i
            while (j + 1 < days.size && j - i < 59 && days[j + 1].toEpochDay() - days[j].toEpochDay() <= 2) j++
            run(db, days.subList(i, j + 1), zone)
            i = j + 1
        }
    }

    private class Raw(val t: LongArray, val v: Array<IntArray?>) {
        fun has(f: Field, i: Int) = v[f.ordinal]!![i] != Int.MIN_VALUE
        fun raw(f: Field, i: Int) = v[f.ordinal]!![i]
        operator fun get(f: Field, i: Int): Double = raw(f, i) / f.scale.toDouble()
    }

    private fun load(db: SQLiteDatabase, from: Long, to: Long): Raw =
        db.rawQuery("SELECT t,${USED.joinToString(",") { it.col }} FROM obs WHERE t >= ? AND t < ? ORDER BY t", arrayOf("$from", "$to")).use { c ->
            val n = c.count
            val v = arrayOfNulls<IntArray>(Field.entries.size)
            USED.forEach { v[it.ordinal] = IntArray(n) }
            val t = LongArray(n)
            while (c.moveToNext()) {
                val i = c.position
                t[i] = c.getLong(0)
                USED.forEachIndexed { k, f -> v[f.ordinal]!![i] = if (c.isNull(k + 1)) Int.MIN_VALUE else c.getInt(k + 1) }
            }
            Raw(t, v)
        }

    /** The counter's last value before [t], for the first increase of the window. */
    private fun before(db: SQLiteDatabase, f: Field, t: Long): Double? =
        db.rawQuery("SELECT ${f.col} FROM obs WHERE t < ? AND ${f.col} IS NOT NULL ORDER BY t DESC LIMIT 1", arrayOf("$t"))
            .use { if (it.moveToFirst()) it.getInt(0) / f.scale.toDouble() else null }

    private fun run(db: SQLiteDatabase, days: List<LocalDate>, zone: ZoneId) {
        val from = midnight(days.first(), zone); val to = midnight(days.last().plusDays(1), zone)
        val r = load(db, from - 90000, to)             // a day and an hour earlier, for the 3 h and 24 h changes
        fun index(t: Long) = r.t.binarySearch(t).let { if (it >= 0) it else -it - 1 }
        // value per 5-minute slot; a later reading in the same slot wins
        fun slots(f: Field) = HashMap<Long, Double?>(r.t.size * 2).also { m -> for (i in r.t.indices) m[r.t[i] / 300] = if (r.has(f, i)) r[f, i] else null }
        val tempAt = slots(Field.TEMP); val presAt = slots(Field.PRES)

        for (day in days) {
            val start = midnight(day, zone); val end = midnight(day.plusDays(1), zone)
            val a = index(start); val b = index(end)
            fun rows(f: Field) = (a until b).filter { r.has(f, it) }
            val temps = rows(Field.TEMP)
            if (temps.isEmpty()) { db.delete("daily", "day = ?", arrayOf("${key(day)}")); continue }

            var rain = 0.0; var strikes = 0.0; var near: Double? = null; var wet = 0L; var spell = 0L; var lastWet: Long? = null; var lightning = false
            var prevRain = before(db, Field.RDAY, start); var prevStrike = before(db, Field.LDAY, start)
            for (i in a until b) {
                if (r.has(Field.RDAY, i)) {
                    val v = r[Field.RDAY, i]; val p = prevRain
                    val inc = if (p == null) 0.0 else if (v < p) v else v - p
                    prevRain = v; rain += inc
                    if (inc > 0) {                      // a wet spell: rain tips no more than 30 minutes apart
                        val last = lastWet
                        if (last == null || r.t[i] - last > 1800) spell = r.t[i]
                        lastWet = r.t[i]; wet = max(wet, (r.t[i] - spell) / 60 + 5)
                    }
                }
                if (r.has(Field.LDAY, i)) {
                    lightning = true
                    val v = r[Field.LDAY, i]; val p = prevStrike
                    val inc = if (p == null) 0.0 else if (v < p) v else v - p
                    prevStrike = v; strikes += inc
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
            val d3 = change(presAt, Field.PRES, 10800); val d24 = change(tempAt, Field.TEMP, 86400)

            db.insertWithOnConflict("daily", null, ContentValues().apply {
                put("day", key(day)); put("start_t", start); put("end_t", end); put("n", temps.size)
                put("tmin", r[Field.TEMP, lo]); put("tmin_t", r.t[lo]); put("tmax", r[Field.TEMP, hi]); put("tmax_t", r.t[hi]); put("tmean", mean(Field.TEMP))
                put("dmin", low(Field.DEW)); put("dmax", high(Field.DEW)); put("rhmin", low(Field.RH)); put("rhmax", high(Field.RH)); put("vp", vapor)
                put("gust", gust?.let { r[Field.GUST, it] }); put("gust_t", gust?.let { r.t[it] }); put("wmean", mean(Field.WIND))
                put("wdir", if (blown) (Math.toDegrees(atan2(x, y)) + 360) % 360 else null)
                put("pmin", low(Field.PRES)); put("pmax", high(Field.PRES)); put("dp3", d3.first); put("dp3_t", d3.second)
                put("rain", Math.round(rain * 100) / 100.0); put("wet", wet); put("solar", high(Field.SOLAR)); put("uv", high(Field.UV))
                put("strikes", if (lightning) strikes.toInt() else null); put("near", near); put("d24", d24.first); put("d24_t", d24.second)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }
}
