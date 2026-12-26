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
                t to arrayOfNulls<Long>(Field.entries.size).also { v -> v[Field.TEMP.ordinal] = 500 + r.nextLong(100); v[Field.WIND.ordinal] = r.nextLong(80); v[Field.GUST.ordinal] = r.nextLong(200); v[Field.DIR.ordinal] = (350 + r.nextLong(21)) % 360; v[Field.RDAY.ordinal] = rain; v[Field.LDAY.ordinal] = strikes; v[Field.LDIST.ordinal] = r.nextLong(10, 200) } }) } }
        val backup: ByteArray by lazy { ByteArrayOutputStream().also { Store.export(db.sql, it) }.toByteArray() }
        fun rows(d: Sql) = d.query("SELECT COUNT(*), SUM(temp) FROM obs") { it.next(); it.getLong(0) to it.getLong(1) }
    }
    private fun FloatArray.last1() = last { !it.isNaN() }

    @Test fun hourlyValuesKeepTotalsAndPeaks() { val h = db.hourly(FROM + 1234, TO); val r = db.readings(FROM + 1234, TO, "every one")
        assertTrue(h.size < r.size / 10); assertEquals(r.rainTotal.last1(), h.rainTotal.last1(), 0.01f); assertEquals(r.strikes.filter { !it.isNaN() }.sum(), h.strikes.filter { !it.isNaN() }.sum()); assertTrue(h.rainTotal.last1() > 1f)
        assertEquals(r[Field.GUST].filter { !it.isNaN() }.max(), h[Field.GUST].filter { !it.isNaN() }.max()); assertEquals(r.strikeDist.filter { !it.isNaN() }.min(), h.strikeDist.filter { !it.isNaN() }.min())
        assertTrue(h[Field.DIR].filter { !it.isNaN() }.all { min(it, 360 - it) < 12 }, "directions about north average to north"); assertTrue(h.change!!.filter { !it.isNaN() }.all { abs(it) < 10 }) }
    @Test fun aBackupComesBackWhole() { val d = Store.open(place("whole.db")); val got = Store.import(d, ByteArrayInputStream(backup)); assertNull(got.cut); assertEquals(rows(db.sql), rows(d)); assertEquals(0, Store.import(d, ByteArrayInputStream(backup)).new) }
    @Test fun aCutBackupGivesWhatItHasAndTheRestLater() { val d = Store.open(place("cut.db")); val got = Store.import(d, ByteArrayInputStream(backup.copyOf(backup.size * 7 / 10)))
        assertNotNull(got.cut); assertTrue(got.new in 1 until rows(db.sql).first.toInt()); assertEquals(rows(db.sql).first.toInt() - got.new, Store.import(d, ByteArrayInputStream(backup)).new); assertEquals(rows(db.sql), rows(d)) }
    @Test fun aBadFileAddsNothingAndSaysWhy() { val d = Store.open(place("bad.db")); val bad = backup.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        for (b in listOf(bad, ByteArray(0), backup.copyOf(30), "hello\n1,2".toByteArray())) { val e = assertFailsWith<IOException> { Store.import(d, ByteArrayInputStream(b)) }; assertTrue(e.why.length > 10); assertEquals(0, rows(d).first) } }
}
