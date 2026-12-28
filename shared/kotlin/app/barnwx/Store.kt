package app.barnwx

import java.io.*
import java.time.LocalDate
import java.util.TreeSet
import java.util.zip.GZIPInputStream
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZInputStream
import org.tukaani.xz.XZOutputStream
import kotlin.math.abs

/**
 * The readings are the user's own: the packaged database only seeds them. An app update adds whatever is new in its seed and
 * never replaces what is stored. A backup is an .xz file: one "#set name=value" line per changed setting, then every reading as CSV (column names first).
 * It holds no keys.
 */
object Store {
    private fun meta(db: Sql, k: String): String? = db.query("SELECT v FROM meta WHERE k = ?", k) { if (it.next()) it.getString(0) else null }
    private fun setMeta(db: Sql, k: String, v: String) = db.put("meta", "REPLACE", "k" to k, "v" to v)

    private fun unpack(place: Place, to: File) {
        val tmp = File(to.path + ".new")
        place.seed(tmp)
        check(tmp.renameTo(to)) { "could not put the database in place" }
    }

    /** Raised when the daily table changes; also in prep_db.py. */
    private const val DAILY = "3"

    private const val META = "meta (k TEXT PRIMARY KEY, v TEXT)"
    // The same tables tools/prep_db.py makes, for a start without a packaged database (a backup can then fill them).
    private val TABLES = listOf(
        "obs (t INTEGER PRIMARY KEY, ${Field.core.joinToString(", ") { "${it.col} INTEGER" }})",
        "daily (day INTEGER PRIMARY KEY, start_t INTEGER, end_t INTEGER, n INTEGER, tmin REAL, tmin_t INTEGER, tmax REAL, tmax_t INTEGER, tmean REAL, " +
            "dmin REAL, dmax REAL, rhmin REAL, rhmax REAL, vp REAL, gust REAL, gust_t INTEGER, wmean REAL, wdir REAL, pmin REAL, pmax REAL, dp3 REAL, dp3_t INTEGER, " +
            "rain REAL, wet INTEGER, solar REAL, uv REAL, strikes INTEGER, near REAL, d24 REAL, d24_t INTEGER, low_open INTEGER, high_open INTEGER)",
        "airport (station TEXT, t INTEGER, temp REAL, dew REAL, rh REAL, wind REAL, gust REAL, pres REAL, PRIMARY KEY (station, t)) WITHOUT ROWID",
        META, "settings (k TEXT PRIMARY KEY, v TEXT)",
        "urma (t INTEGER PRIMARY KEY, temp INTEGER, dew INTEGER)")          // NOAA's hourly estimate for the area, tenths F (see Area)

    fun open(place: Place): Sql {
        val f = place.db; val stamp = place.stamp
        val fresh = !f.exists()
        if (fresh && stamp != null) unpack(place, f)
        val db = place.connect(f)
        return try { ready(db, place, fresh, stamp); db } catch (e: Throwable) { runCatching { db.close() }; throw e }          // an open file could not be set aside
    }

    private fun ready(db: Sql, place: Place, fresh: Boolean, stamp: String?) {
        db.exec("CREATE TABLE IF NOT EXISTS $META")          // a first start that was cut short leaves an empty file
        if (!fresh && meta(db, "daily") != DAILY) db.exec("DROP TABLE IF EXISTS daily")      // an older version's; redone below
        TABLES.forEach { db.exec("CREATE TABLE IF NOT EXISTS $it") }
        if ("dew" !in columns(db, table = "urma")) db.exec("ALTER TABLE urma ADD COLUMN dew INTEGER")          // made before it was fetched
        addColumns(db, Field.core)
        if (!fresh && stamp != null && meta(db, "seed") != stamp) {
            val seed = place.scratch
            unpack(place, seed)
            db.exec("ATTACH DATABASE ? AS seed", seed.path)
            try {
                val theirs = columns(db, "seed."); val shared = Field.entries.filter { it.col in theirs }
                val cols = (listOf("t") + shared.map { it.col }).joinToString(",")
                val added = change(db) { touched ->
                    // sensors this database did not keep until now: the stored readings get them too
                    val more = addColumns(db, shared).joinToString(",") { it.col }
                    if (more.isNotEmpty()) db.exec("UPDATE obs SET ($more) = (SELECT $more FROM seed.obs s WHERE s.t = obs.t)")
                    db.query("SELECT t FROM seed.obs WHERE t NOT IN (SELECT t FROM main.obs)") { c -> while (c.next()) touched(c.getLong(0)) }
                    db.exec("INSERT OR IGNORE INTO obs ($cols) SELECT $cols FROM seed.obs")
                    db.exec("INSERT OR IGNORE INTO airport SELECT * FROM seed.airport")
                    if (db.query("SELECT 1 FROM seed.sqlite_master WHERE name = 'settings'") { it.next() }) db.exec("INSERT OR IGNORE INTO settings SELECT k, v FROM seed.settings")
                }
                logBench("update: $added new readings from the packaged database")
            } finally {
                db.exec("DETACH DATABASE seed")
                seed.delete()
            }
        }
        if (stamp != null) setMeta(db, "seed", stamp)
        cut(db)
    }

    /** Days are cut in the device's time zone: redoes them all if it is not the one they were cut in, as after a journey, or if the daily table has gained something. */
    fun cut(db: Sql) {
        if (meta(db, "zone") != zone.id || meta(db, "daily") != DAILY) {
            db.transaction {
                db.exec("DELETE FROM daily")
                val span = db.query("SELECT MIN(t), MAX(t) FROM obs") { it.next(); if (it.isNull(0)) null else it.getLong(0) to it.getLong(1) }
                if (span != null) {
                    val first = Daily.dayOf(span.first, zone); val last = Daily.dayOf(span.second, zone)
                    Daily.rebuild(db, generateSequence(first) { it.plusDays(1) }.takeWhile { it <= last }.toList(), zone)
                }
                setMeta(db, "zone", zone.id); setMeta(db, "daily", DAILY)
            }
            logBench("daily table redone, time zone ${zone.id}")
        }
    }

    /** A time a reading can have: from 2000 to a day from now, as clocks differ. One in the future would pass for the newest for good. */
    fun possible(t: Long) = t in 946_684_800L..System.currentTimeMillis() / 1000 + 86400

    /** The file is damaged: trying again cannot help. */
    fun damaged(e: Throwable) = "Corrupt" in e.javaClass.name || e.message.orEmpty().let { m -> listOf("NOTADB", "CORRUPT", "not a database", "malformed").any { it in m } }

    /** Puts a database that cannot be read out of the way, for a new one to take its place. Nothing is deleted; what SQLite keeps beside it goes along, as it must never meet the new one. Returns its new name. */
    fun aside(f: File): String {
        val to = File("${f.path}.damaged-${System.currentTimeMillis() / 1000}")
        java.nio.file.Files.move(f.toPath(), to.toPath())
        for (end in listOf("-journal", "-wal", "-shm")) File(f.path + end).let { if (it.exists()) java.nio.file.Files.move(it.toPath(), File(to.path + end).toPath()) }
        return to.name
    }

    /** The columns obs has now: the core ones and those of every other sensor that has reported. [of] is "" or an attached database's "name.". */
    fun columns(db: Sql, of: String = "", table: String = "obs"): Set<String> = db.query("PRAGMA ${of}table_info($table)") { c -> buildSet { while (c.next()) add(c.getString(1)) } }

    /** Makes room for [fields]; returns those that were new. Adding a column leaves the stored rows as they are. */
    private fun addColumns(db: Sql, fields: List<Field>): List<Field> {
        val have = columns(db)
        return fields.filter { it.col !in have }.onEach { db.exec("ALTER TABLE obs ADD COLUMN ${it.col} INTEGER") }
    }

    /** Runs [add] in one transaction and redoes the days its readings touch. Returns how many readings it reported as new. */
    private fun change(db: Sql, add: ((Long) -> Unit) -> Unit): Int = db.transaction {
        var n = 0
        val days = TreeSet<LocalDate>()
        add { t -> n++; days.add(Daily.dayOf(t, zone)) }
        // and the nearest days with readings, past any outage: the next one's 24-hour change and counters look back into this one,
        // and both may have a gap that reaches this day
        days.toList().forEach { d ->
            val end = d.plusDays(1).atStartOfDay(zone).toEpochSecond()
            val start = d.atStartOfDay(zone).toEpochSecond()
            db.query("SELECT MAX(t) FROM obs WHERE t < ?", start) { it.next(); if (it.isNull(0)) null else it.getLong(0) }?.let { days.add(Daily.dayOf(it, zone)) }
            db.query("SELECT MIN(t) FROM obs WHERE t >= ?", end) { it.next(); if (it.isNull(0)) null else it.getLong(0) }?.let { days.add(Daily.dayOf(it, zone)) }
        }
        Daily.rebuild(db, days.toList(), zone)
        n
    }

    /** Stores the readings of an update that are not already there; returns how many were new. With [over] those that are there are written again. */
    fun add(db: Sql, rows: List<Pair<Long, Array<Long?>>>, over: Boolean = false): Int { var had = 0; return change(db) { touched ->
        val fields = Field.entries.filter { f -> rows.any { it.second[f.ordinal] != null } }
        addColumns(db, fields)
        db.insert("INSERT OR ${if (over) "REPLACE" else "IGNORE"} INTO obs (${(listOf("t") + fields.map { it.col }).joinToString(",")}) VALUES (?${",?".repeat(fields.size)})").use { st ->
            for ((t, v) in rows) {
                if (over && db.query("SELECT 1 FROM obs WHERE t = ?", t) { it.next() }) had++
                st.clear(); st.bind(1, t)
                fields.forEachIndexed { i, f -> v[f.ordinal]?.let { st.bind(i + 2, it) } }
                if (st.run()) touched(t)
            }
        }
    } - had }

    private const val PART = 5000
    /** Writes every reading to [out], which is left open; returns how many. The file is only finished when all of it is there: one that stops halfway is seen to be cut short. */
    fun export(db: Sql, out: OutputStream): Int {
        val have = columns(db); val fields = Field.entries.filter { it.col in have }
        var n = 0
        // level 6 with a 4 MB dictionary: nearly all of the size gain, at half the memory on the phone
        val xz = XZOutputStream(out, LZMA2Options(6).apply { dictSize = 1 shl 22 }); val w = xz.bufferedWriter()
        w.write("#rows ${db.query("SELECT COUNT(*) FROM obs") { it.next(); it.getInt(0) }}\n")          // versions that do not know this line skip it
        Settings.forBackup(db).forEach { (k, v) -> w.write("#set $k=${v.replace("\n", " ")}\n") }
        // one line per hour: time, temperature and, where there is one, dew point; versions that do not know these lines or the last number skip them
        db.query("SELECT t, temp, dew FROM urma WHERE temp IS NOT NULL ORDER BY t") { c -> while (c.next()) w.write("#urma ${c.getLong(0)} ${c.getInt(1)}${if (c.isNull(2)) "" else " ${c.getInt(2)}"}\n") }
        w.write("t," + fields.joinToString(",") { it.col } + "\n")
        // a part at a time: packing takes long, and nothing else can use the database while a query is open
        var last = Long.MIN_VALUE; val line = StringBuilder()
        do { val had = n; db.query("SELECT t,${fields.joinToString(",") { it.col }} FROM obs WHERE t > ? ORDER BY t LIMIT $PART", last) { c ->
            while (c.next()) {
                last = c.getLong(0)
                line.setLength(0); line.append(c.getLong(0))
                fields.forEachIndexed { k, f ->
                    line.append(',')
                    if (!c.isNull(k + 1)) {
                        val v = c.getLong(k + 1); val s = f.scale.toLong()
                        if (s == 1L) line.append(v) else line.append(java.math.BigDecimal.valueOf(v, s.toString().length - 1).toPlainString())
                    }
                }
                w.write(line.append('\n').toString()); n++
            }
        } } while (n - had == PART)
        w.flush(); xz.finish(); out.flush()
        return n
    }

    /** The text of a backup, or an error when the file is something else: that is seen at its first two letters, as a large one may have no lines at all. */
    private fun unpacked(input: InputStream): InputStream {
        fun two(s: InputStream): Int { s.mark(2); val a = s.read(); val b = s.read(); s.reset(); return if (a < 0) -1 else (a shl 8) or (b and 255) }
        val buffered = BufferedInputStream(input)
        val plain = BufferedInputStream(when (two(buffered)) {
            -1 -> throw IOException("the file is empty")
            0xfd37 -> XZInputStream(buffered)
            0x1f8b -> GZIPInputStream(buffered)        // earlier backups
            else -> buffered                           // unpacked by hand
        })
        val a = try { two(plain) } catch (e: EOFException) { throw IOException("the file is cut short, before its first reading") }
        if (a != 0x742c && a shr 8 != '#'.code) throw IOException("this is not a BarnWX backup")          // "t,"
        return plain
    }

    /** Reads a backup just made from beginning to end, checksum included; returns its readings. An error when it is not whole. */
    fun check(input: InputStream): Int = unpacked(input).bufferedReader().use { r -> var rows = -1; var n = -1
        while (true) { val l = r.readLine() ?: break; if (l.startsWith("#rows ")) rows = l.substring(6).toIntOrNull() ?: -1 else if (!l.startsWith("#")) n++ }
        if (n < maxOf(rows, 0)) throw EOFException(); n }

    /** What an import did: how many readings were new and, when the file was cut short, the time of the last one that could be read. */
    class Imported(val new: Int, val cut: Long?)

    /**
     * Adds the readings of a backup that are not already stored (stored ones are kept). A file with a damaged line adds nothing. One that was cut short,
     * such as by an unfinished copy, adds what comes before the break: the readings are in order of time, and the rest can come from a whole file later.
     */
    fun import(db: Sql, input: InputStream): Imported {
        return unpacked(input).bufferedReader().use { r ->
            val settings = ArrayList<Pair<String, String>>()
            val area = ArrayList<Triple<Long, Int, Int?>>(); var cut = false; var last = 0L; var rows = 0; var seen = 0; var number = 1
            fun next(): String? = try { r.readLine() } catch (e: EOFException) { cut = true; null }          // from the unpacker: the end of the file is missing
            var first = next()
            while (first != null && first.startsWith("#")) {
                if (first.startsWith("#set ") && '=' in first) first.substring(5).let { settings.add(it.substringBefore('=') to it.substringAfter('=')) }
                if (first.startsWith("#rows ")) rows = first.substring(6).toIntOrNull() ?: 0
                if (first.startsWith("#urma ")) first.split(' ').let { p -> val t = p.getOrNull(1)?.toLongOrNull(); val v = p.getOrNull(2)?.toIntOrNull(); if (t != null && v != null) area.add(Triple(t, v, p.getOrNull(3)?.toIntOrNull())) }
                first = next(); number++
            }
            val head = first?.split(',') ?: throw IOException(if (cut) "the file is cut short, before its first reading" else "the file is empty")
            if (head.firstOrNull() != "t" || head.none { it == Field.TEMP.col }) throw IOException("this is not a BarnWX backup")
            val cols = head.mapIndexedNotNull { i, name -> Field.entries.firstOrNull { it.col == name }?.let { i to it } }
            // one database holds one station
            val mine = Airport.home(db)?.id; val theirs = Airport.named(settings)
            if (mine != theirs && (mine != null || Live.keyed(db) || db.query("SELECT 1 FROM obs LIMIT 1") { it.next() })) throw IOException("this backup is " + (if (theirs == null) "from a weather station" else "of the airport $theirs") + ", and here are readings of " + (if (mine == null) "your own station" else "the airport $mine; choose Change station first") + ". They are not mixed")
            val sql = "INSERT OR IGNORE INTO obs (t,${cols.joinToString(",") { it.second.col }}) VALUES (?${",?".repeat(cols.size)})"
            Unused.report(db, head.drop(1).filter { n -> Field.entries.none { it.col == n } }.map { Issue(it.take(60), "", "this version of BarnWX does not know that column of the backup", System.currentTimeMillis() / 1000) })
            val new = change(db) { touched ->
                settings.forEach { (k, v) -> Settings.restore(db, k, v) }
                area.forEach { (t, v, dew) -> db.put("urma", "IGNORE", "t" to t, "temp" to v); if (dew != null) db.exec("UPDATE urma SET dew = ? WHERE t = ? AND dew IS NULL", dew, t) }
                addColumns(db, cols.map { it.second })
                db.insert(sql).use { st ->
                    while (true) {
                        val line = next() ?: break
                        number++
                        if (line.isEmpty()) continue
                        val p = line.split(','); val t = p[0].toLongOrNull()?.takeIf { it in 946_684_800L..4_102_444_800L }
                        val v = if (p.size != head.size || t == null) null else cols.map { (i, _) -> if (p[i].isEmpty()) Double.NaN else p[i].toDoubleOrNull()?.takeIf { abs(it) < 1e10 } }          // times, in seconds, are the largest there are
                        if (v == null || null in v) { if (next() == null) { cut = true; break }; throw IOException("line $number is damaged; nothing was imported") }          // a last line can be half of one
                        seen++; if (!possible(t!!)) continue
                        st.clear(); st.bind(1, t)
                        cols.forEachIndexed { k, (_, f) -> if (!v[k]!!.isNaN()) st.bind(k + 2, Math.round(v[k]!! * f.scale)) }
                        if (st.run()) touched(t); last = t
                    }
                }
                if (seen < rows) cut = true
                if (cut && last == 0L) throw IOException("the file is cut short, before its first reading")
            }
            // from the end of this file to the next stored reading, or to now, Ambient may have more
            if (new > 0) { val next = db.query("SELECT MIN(t) FROM obs WHERE t > ?", last) { it.next(); if (it.isNull(0)) null else it.getLong(0) } ?: (System.currentTimeMillis() / 1000); if (next - last > 86400) Gaps.add(db, last, next) }
            Imported(new, last.takeIf { cut })
        }
    }
}
