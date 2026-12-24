package app.barnwx

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.*
import java.time.LocalDate
import java.util.TreeSet
import java.util.zip.GZIPInputStream
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZInputStream
import org.tukaani.xz.XZOutputStream

/**
 * The readings are the user's own: the packaged database only seeds them. An app update adds whatever is new in its seed and
 * never replaces what is stored. A backup is an .xz file: one "#set name=value" line per changed setting, then every reading as CSV (column names first).
 * It holds no keys.
 */
object Store {
    private const val TAG = "BENCH"
    private fun meta(db: SQLiteDatabase, k: String): String? =
        db.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(k)).use { if (it.moveToFirst()) it.getString(0) else null }
    private fun setMeta(db: SQLiteDatabase, k: String, v: String) {
        db.insertWithOnConflict("meta", null, ContentValues().apply { put("k", k); put("v", v) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun unpack(context: Context, to: File) {
        val tmp = File(to.path + ".new")
        context.assets.open("seed.db").use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
        check(tmp.renameTo(to)) { "could not put the database in place" }
    }

    fun open(context: Context): SQLiteDatabase {
        val f = File(context.filesDir, "barnwx.db")
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        val fresh = !f.exists()
        if (fresh) unpack(context, f)
        val db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READWRITE)
        db.execSQL("CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS settings (k TEXT PRIMARY KEY, v TEXT)")
        if (!fresh) addColumns(db)
        if (!fresh && meta(db, "seed") != installed) {
            val seed = File(context.cacheDir, "seed.db")
            unpack(context, seed)
            db.execSQL("ATTACH DATABASE ? AS seed", arrayOf(seed.path))
            try {
                val cols = "t," + Field.entries.joinToString(",") { it.col }
                val added = change(db) { touched ->
                    db.rawQuery("SELECT t FROM seed.obs WHERE t NOT IN (SELECT t FROM main.obs)", null).use { c -> while (c.moveToNext()) touched(c.getLong(0)) }
                    db.execSQL("INSERT OR IGNORE INTO obs ($cols) SELECT $cols FROM seed.obs")
                    db.execSQL("INSERT OR IGNORE INTO airport SELECT * FROM seed.airport")
                }
                Log.i(TAG, "update: $added new readings from the packaged database")
            } finally {
                db.execSQL("DETACH DATABASE seed")
                seed.delete()
            }
        }
        setMeta(db, "seed", installed)
        // days are cut in the phone's time zone; redo them all if it is not the one they were cut in
        if (meta(db, "zone") != zone.id) {
            transaction(db) {
                db.delete("daily", null, null)
                val span = db.rawQuery("SELECT MIN(t), MAX(t) FROM obs", null).use { it.moveToFirst(); it.getLong(0) to it.getLong(1) }
                val first = Daily.dayOf(span.first, zone); val last = Daily.dayOf(span.second, zone)
                Daily.rebuild(db, generateSequence(first) { it.plusDays(1) }.takeWhile { it <= last }.toList(), zone)
                setMeta(db, "zone", zone.id)
            }
            Log.i(TAG, "daily table redone for time zone ${zone.id}")
        }
        return db
    }

    /** A later version may know more sensors than the stored table has columns for. */
    private fun addColumns(db: SQLiteDatabase) {
        val have = db.rawQuery("PRAGMA table_info(obs)", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(1)) } }
        Field.entries.filter { it.col !in have }.forEach { db.execSQL("ALTER TABLE obs ADD COLUMN ${it.col} INTEGER") }
    }

    private fun <T> transaction(db: SQLiteDatabase, block: () -> T): T {
        db.beginTransaction()
        try { return block().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    /** Runs [add] in one transaction and redoes the days its readings touch. Returns how many readings it reported as new. */
    private fun change(db: SQLiteDatabase, add: ((Long) -> Unit) -> Unit): Int = transaction(db) {
        var n = 0
        val days = TreeSet<LocalDate>()
        // the day itself, and the next one: its 24-hour change and counters look back into this one
        add { t -> n++; val d = Daily.dayOf(t, zone); days.add(d); days.add(d.plusDays(1)) }
        Daily.rebuild(db, days.toList(), zone)
        n
    }

    /** Writes every reading to [out]; returns how many. */
    fun export(db: SQLiteDatabase, out: OutputStream): Int {
        val fields = Field.entries
        var n = 0
        // level 6 with a 4 MB dictionary: nearly all of the size gain, at half the memory on the phone
        XZOutputStream(out, LZMA2Options(6).apply { dictSize = 1 shl 22 }).bufferedWriter().use { w ->
            Settings.forBackup(db).forEach { (k, v) -> w.write("#set $k=${v.replace("\n", " ")}\n") }
            w.write("t," + fields.joinToString(",") { it.col } + "\n")
            db.rawQuery("SELECT t,${fields.joinToString(",") { it.col }} FROM obs ORDER BY t", null).use { c ->
                val line = StringBuilder()
                while (c.moveToNext()) {
                    line.setLength(0); line.append(c.getLong(0))
                    fields.forEachIndexed { k, f ->
                        line.append(',')
                        if (!c.isNull(k + 1)) {
                            val v = c.getLong(k + 1); val s = f.scale.toLong()
                            if (s == 1L) line.append(v) else line.append(java.math.BigDecimal.valueOf(v, if (s == 10L) 1 else 2).toPlainString())
                        }
                    }
                    w.write(line.append('\n').toString()); n++
                }
            }
        }
        return n
    }

    /** Adds the readings of a backup that are not already stored (stored ones are kept). All or nothing. Returns how many were new. */
    fun import(db: SQLiteDatabase, input: InputStream): Int {
        val buffered = BufferedInputStream(input)
        buffered.mark(2)
        val a = buffered.read(); val b = buffered.read()
        buffered.reset()
        val plain: InputStream = when {
            a == 0xfd && b == 0x37 -> XZInputStream(buffered)
            a == 0x1f && b == 0x8b -> GZIPInputStream(buffered)        // earlier backups
            else -> buffered                                           // unpacked by hand
        }
        return plain.bufferedReader().use { r ->
            val settings = ArrayList<Pair<String, String>>()
            var first = r.readLine()
            while (first != null && first.startsWith("#")) {
                if (first.startsWith("#set ") && '=' in first) first.substring(5).let { settings.add(it.substringBefore('=') to it.substringAfter('=')) }
                first = r.readLine()
            }
            val head = first?.split(',') ?: throw IOException("The file is empty")
            if (head.firstOrNull() != "t" || head.none { it == Field.TEMP.col }) throw IOException("This is not a BarnWX backup")
            val cols = head.mapIndexedNotNull { i, name -> Field.entries.firstOrNull { it.col == name }?.let { i to it } }
            val sql = "INSERT OR IGNORE INTO obs (t,${cols.joinToString(",") { it.second.col }}) VALUES (?${",?".repeat(cols.size)})"
            change(db) { touched ->
                settings.forEach { (k, v) -> Settings.restore(db, k, v) }
                db.compileStatement(sql).use { st ->
                    var number = settings.size + 1
                    while (true) {
                        val line = r.readLine() ?: break
                        number++
                        if (line.isEmpty()) continue
                        val p = line.split(',')
                        val t = p[0].toLongOrNull()?.takeIf { it in 946_684_800L..4_102_444_800L }
                        if (p.size != head.size || t == null) throw IOException("Line $number is damaged; nothing was imported")
                        st.clearBindings(); st.bindLong(1, t)
                        cols.forEachIndexed { k, (i, f) ->
                            if (p[i].isNotEmpty()) st.bindLong(k + 2, Math.round((p[i].toDoubleOrNull() ?: throw IOException("Line $number is damaged; nothing was imported")) * f.scale))
                        }
                        if (st.executeInsert() != -1L) touched(t)
                    }
                }
            }
        }
    }
}
