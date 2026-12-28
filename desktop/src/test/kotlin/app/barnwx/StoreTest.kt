package app.barnwx

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.math.abs
import kotlin.math.min
import kotlin.random.Random
import kotlin.test.*

/** Sixty made-up days of readings, with counters that fall back at midnight and an outage. */
class StoreTest {
    private companion object {
        val dir: File = Files.createTempDirectory("barnwx").toFile().apply { deleteOnExit() }
        fun place(name: String) = object : Place { override val db = File(dir, name); override val scratch = File(dir, "$name.seed"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:${f.path}")) }
        const val FROM = 1_772_344_800L; const val TO = FROM + 60 * 86400L
        val db: Db by lazy { Db.shared(place("a.db")).also { d -> val r = Random(1); var rain = 0L; var day = 0; var strikes = 0L
            Store.add(d.sql, (FROM until TO step 300).filter { it !in FROM + 20 * 86400..FROM + 22 * 86400 }.map { t -> val at = java.time.Instant.ofEpochSecond(t).atZone(zone); if (at.dayOfYear != day) { day = at.dayOfYear; rain = 0; strikes = 0 }
                if (at.minute > 5) { if (r.nextInt(40) == 0) rain += r.nextLong(1, 9); if (r.nextInt(300) == 0) strikes++ }
                t to arrayOfNulls<Long>(Field.entries.size).also { v -> v[Field.TEMP.ordinal] = 500 + r.nextLong(100); v[Field.WIND.ordinal] = r.nextLong(80); v[Field.GUST.ordinal] = r.nextLong(200); v[Field.DIR.ordinal] = (350 + r.nextLong(21)) % 360; v[Field.RDAY.ordinal] = rain; v[Field.LDAY.ordinal] = strikes; v[Field.LDIST.ordinal] = r.nextLong(10, 200); v[Field.RLAST.ordinal] = t - 600; v[Field.LTIME.ordinal] = t - 900 } }) } }
        val backup: ByteArray by lazy { ByteArrayOutputStream().also { Store.export(db.sql, it) }.toByteArray() }
        fun rows(d: Sql) = d.query("SELECT COUNT(*), SUM(temp) FROM obs") { it.next(); it.getLong(0) to it.getLong(1) }
    }
    private fun FloatArray.last1() = last { !it.isNaN() }

    @Test fun hourlyValuesKeepTotalsAndPeaks() { val h = db.hourly(FROM + 1234, TO); val r = db.readings(FROM + 1234, TO, "every one")
        assertTrue(h.size < r.size / 10); assertEquals(r.rainTotal.last1(), h.rainTotal.last1(), 0.01f); assertEquals(r.strikes.filter { !it.isNaN() }.sum(), h.strikes.filter { !it.isNaN() }.sum()); assertTrue(h.rainTotal.last1() > 1f)
        assertEquals(r[Field.GUST].filter { !it.isNaN() }.max(), h[Field.GUST].filter { !it.isNaN() }.max()); assertEquals(r.strikeDist.filter { !it.isNaN() }.min(), h.strikeDist.filter { !it.isNaN() }.min())
        assertTrue(h[Field.DIR].filter { !it.isNaN() }.all { min(it, 360 - it) < 12 }, "directions about north average to north"); assertTrue(h.change!!.filter { !it.isNaN() }.all { abs(it) < 10 }) }
    @Test fun lowsAndHighsAddUp() { val d = db.days(); fun of(k: String) = Highs.days(db.sql, Highs.senses(db.seen(TO)).first { it.key == k }, d)
        val rain = of("rday"); val year = Highs.by(rain, Highs.Per.YEAR).single(); val on = d.filter { !it.rain.isNaN() }
        assertTrue(year.sum > 1f); assertEquals(on.sumOf { it.rain.toDouble() }.toFloat(), year.sum, 0.01f); assertEquals(on.maxOf { it.rain }, year.hi); assertEquals(year.sum, Highs.by(rain, Highs.Per.WEEK).map { it.sum }.sum(), 0.01f)
        val t = of("temp").associateBy { it.from }; assertEquals(d.size, t.size); for (x in d) { assertEquals(x.tmin, t[x.date]!!.lo); assertEquals(x.tmax, t[x.date]!!.hi) } }
    @Test fun aBackupComesBackWhole() { val d = Store.open(place("whole.db")); val got = Store.import(d, ByteArrayInputStream(backup)); assertNull(got.cut); assertEquals(rows(db.sql), rows(d)); assertEquals(0, Store.import(d, ByteArrayInputStream(backup)).new) }
    @Test fun aCutBackupGivesWhatItHasAndTheRestLater() { val d = Store.open(place("cut.db")); val got = Store.import(d, ByteArrayInputStream(backup.copyOf(backup.size * 7 / 10)))
        assertNotNull(got.cut); assertTrue(got.new in 1 until rows(db.sql).first.toInt()); assertEquals(rows(db.sql).first.toInt() - got.new, Store.import(d, ByteArrayInputStream(backup)).new); assertEquals(rows(db.sql), rows(d)) }
    @Test fun aBadFileAddsNothingAndSaysWhy() { val d = Store.open(place("bad.db")); val bad = backup.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        for (b in listOf(bad, ByteArray(0), backup.copyOf(30), "hello\n1,2".toByteArray())) { val e = assertFailsWith<IOException> { Store.import(d, ByteArrayInputStream(b)) }; assertTrue(e.why.length > 10); assertEquals(0, rows(d).first) } }
    private fun text() = org.tukaani.xz.XZInputStream(ByteArrayInputStream(backup)).use { it.readBytes().decodeToString() }
    @Test fun aSavedBackupIsCheckedToItsEnd() { val n = rows(db.sql).first.toInt(); assertEquals(n, Store.check(ByteArrayInputStream(backup)))
        for (b in listOf(backup.copyOf(backup.size - 1), backup.copyOf(backup.size / 2), text().lines().dropLast(5).joinToString("\n").toByteArray())) assertFailsWith<IOException> { Store.check(ByteArrayInputStream(b)) } }
    @Test fun anExportThatFailsIsNotTakenForWhole() { var left = 40_000; val o = ByteArrayOutputStream(); val full = object : java.io.OutputStream() { override fun write(b: Int) { if (left-- <= 0) throw IOException("no space left"); o.write(b) } }
        assertFailsWith<IOException> { full.use { Store.export(db.sql, it) } }; assertFailsWith<IOException> { Store.check(ByteArrayInputStream(o.toByteArray())) } }
    @Test fun linesLeftOutOrHalfThereAreNoticed() { val t = text(); val all = rows(db.sql).first.toInt()
        for ((k, b) in listOf(t.lines().dropLast(6).joinToString("\n") + "\n", t.dropLast(12), t.take(t.length / 2)).withIndex()) { val d = Store.open(place("part$k.db")); val got = Store.import(d, ByteArrayInputStream(b.toByteArray())); assertNotNull(got.cut); assertTrue(got.new in 1 until all) } }
    @Test fun nonsenseInAFileAddsNothing() { val t = text().lines(); val i = t.indexOfFirst { it.startsWith("t,") } + 100; val d = Store.open(place("nonsense.db")); val c = t[i].split(',')
        for (x in listOf("NaN", "1e300", "Infinity", "abc")) { val b = (t.take(i) + (listOf(c[0], x) + c.drop(2)).joinToString(",") + t.drop(i + 1)).joinToString("\n").toByteArray(); assertFailsWith<IOException> { Store.import(d, ByteArrayInputStream(b)) }; assertEquals(0, rows(d).first) }
        for (b in listOf(byteArrayOf(0x50, 0x4b, 3, 4), ByteArray(5_000_000) { 1 })) assertEquals("this is not a BarnWX backup", assertFailsWith<IOException> { Store.import(d, ByteArrayInputStream(b)) }.message) }
    @Test fun whatIsMissingAfterABackupIsRemembered() { val d = Store.open(place("gap.db")); Store.import(d, ByteArrayInputStream(backup)); val (from, to) = Gaps.all(d).single(); assertEquals(TO - 300, from); assertTrue(to > from + 86400) }
    /** Every sensor there is, at the largest its kind can be, survives a backup: times are far larger than any measurement. */
    @Test fun everyColumnComesBack() { val a = Store.open(place("every.db")); val big = arrayOfNulls<Long>(Field.entries.size).also { v -> Field.entries.forEach { v[it.ordinal] = if (it == Field.RLAST || it == Field.LTIME) 4_000_000_000 else (99_999 * it.scale).toLong() } }
        Store.add(a, listOf(FROM to big)); val o = ByteArrayOutputStream(); Store.export(a, o); val b = Store.open(place("every2.db")); assertEquals(1, Store.import(b, ByteArrayInputStream(o.toByteArray())).new)
        for (f in Field.entries) assertEquals(big[f.ordinal], b.query("SELECT ${f.col} FROM obs") { it.next(); it.getLong(0) }, f.col) }
    @Test fun urmaComesBackAndItsHolesAreFound() { val h = 3600L; val end = FROM / (48 * h) * 48 * h + 20 * 48 * h; val first = end - 10 * 48 * h; val a = Store.open(place("urma.db")); Store.add(a, listOf(FROM to arrayOfNulls<Long>(Field.entries.size).also { it[Field.TEMP.ordinal] = 500 }))
        fun put(from: Long, to: Long, dew: Boolean) = a.transaction { for (t in from until to step h) a.put("urma", "REPLACE", "t" to t, "temp" to 400, "dew" to if (dew) 300 else null) }
        put(first, end, true); assertEquals(emptyList(), Area.missing(a, first, end))
        a.exec("DELETE FROM urma WHERE t = ?", first + 5 * h); assertEquals(emptyList(), Area.missing(a, first, end), "one hour the archive lacks")
        put(first, first + 48 * h, false); a.exec("DELETE FROM urma WHERE t >= ?", end - 60 * h)          // no dew points at first, and stopped before the end
        assertEquals(listOf(end - 48 * h to end, end - 60 * h to end - 48 * h, first to first + 48 * h), Area.missing(a, first, end))
        val o = ByteArrayOutputStream(); Store.export(a, o); val b = Store.open(place("urma2.db")); Store.import(b, ByteArrayInputStream(o.toByteArray()))
        fun all(d: Sql) = d.query("SELECT t, temp, dew FROM urma ORDER BY t") { c -> buildList { while (c.next()) add(Triple(c.getLong(0), c.getInt(1), if (c.isNull(2)) null else c.getInt(2))) } }
        assertEquals(all(a), all(b)); assertTrue(all(b).size > 400) }
}
