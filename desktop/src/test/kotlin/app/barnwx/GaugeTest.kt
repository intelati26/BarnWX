package app.barnwx

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.sql.DriverManager
import java.time.LocalDate
import kotlin.io.path.createTempDirectory
import kotlin.test.*

/** Dates marked as the rain gauge not working, and the guess that it does not. */
class GaugeTest {
    private val today = LocalDate.of(2026, 7, 30)
    private fun d(s: String) = LocalDate.parse(s)
    /** Rain by day before [today]: 1 is yesterday. Every other day of the last 40 is dry. */
    private fun past(vararg rain: Pair<Int, Float>, gone: IntRange = IntRange.EMPTY): Past { val n = 40; val v = FloatArray(n); rain.forEach { (ago, x) -> v[n - ago] = x }; gone.forEach { v[n - it] = Float.NaN }; val none = FloatArray(n) { Float.NaN }
        return Past("", "x", today.toEpochDay() - n, none, none, v, none) }
    private fun radar(vararg r: Pair<Int, Float>) = r.associate { (ago, x) -> today.toEpochDay() - ago to x }

    @Test fun datesAreJoinedAndRead() {
        val a = Gauge.parse("2026-08-01..2026-08-14,nonsense,2026-06-28..2026-07-31,2025-01-05..2025-01-05,2026-03-09..2026-03-01")
        assertEquals(listOf(d("2025-01-05")..d("2025-01-05"), d("2026-06-28")..d("2026-08-14")), Gauge.merge(a)) }

    @Test fun rainOnlyThereRaisesDoubtAndRadarSettlesIt() {
        val near = past(1 to 0.91f, 11 to 0.08f, 13 to 0.07f); val mine = past(); val x = assertNotNull(Gauge.doubt(mine, near, emptyMap(), null, today))
        assertNull(x.radar); assertFalse(x.sure); assertEquals(listOf(today.minusDays(1)), x.ask)
        assertTrue(assertNotNull(Gauge.doubt(mine, near, radar(1 to 0.8f), null, today)).sure); assertNull(Gauge.doubt(mine, near, radar(1 to 0.05f), null, today), "the storm passed by")
        assertNull(Gauge.doubt(mine, near, emptyMap(), today.minusDays(1), today), "the user said it is fine")
        assertNull(Gauge.doubt(past(1 to 0.5f), near, emptyMap(), null, today)); assertNull(Gauge.doubt(mine, past(1 to 0.4f), emptyMap(), null, today)); assertNull(Gauge.doubt(past(gone = 1..14), near, emptyMap(), null, today), "marked already") }

    @Test fun markedDaysAreUnknownAndComeBack() {
        val dir = createTempDirectory("gauge").toFile(); try {
            fun place(name: String) = object : Place { override val db = File(dir, name); override val scratch = File(dir, "$name.seed"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:${f.path}")) }
            val db = Store.open(place("a.db")); val t0 = d("2026-07-01").atStartOfDay(zone).toEpochSecond()
            Store.add(db, (0 until 288 * 3).map { i -> t0 + i * 300L to arrayOfNulls<Long>(Field.entries.size).also { it[Field.TEMP.ordinal] = 700; it[Field.RDAY.ordinal] = (if (i % 288 >= 100) 25 else 0).toLong() } })
            fun rain(s: Sql) = s.query("SELECT day, rain FROM daily ORDER BY day") { c -> buildList { while (c.next()) add(c.getInt(0) to c.getFloat(1)) } }
            val before = rain(db); Gauge.mark(db, d("2026-07-02"), d("2026-07-02")); assertEquals(listOf(d("2026-07-02")..d("2026-07-02")), Gauge.stored(db)); assertEquals(before, rain(db), "what is stored stays")
            val o = ByteArrayOutputStream(); Store.export(db, o); val b = Store.open(place("b.db")); Store.import(b, ByteArrayInputStream(o.toByteArray())); assertEquals(Gauge.stored(db), Gauge.stored(b), "the marks are in the backup"); assertEquals(before, rain(b))
            Gauge.unmark(db, Gauge.stored(db)[0]); assertEquals(emptyList(), Gauge.stored(db))
        } finally { dir.deleteRecursively() } }

    @Test fun totalsSayAtLeast() {
        fun day(n: Int, rain: Float, off: Boolean) = Day(n, 0, 1, 288, 1f, 0, 2f, 0, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 0, 1f, 1f, 1f, 1f, 1f, 0, rain, 0, 1f, 1f, 0f, 1f, 1f, 0, false, false, off)
        assertEquals("1.25", rainSum(listOf(day(20260701, 1.25f, false)))); assertEquals("\u22651.25", rainSum(listOf(day(20260701, 1.25f, false), day(20260702, Float.NaN, true)))); assertEquals("-", rainSum(listOf(day(20260702, Float.NaN, true)))) }
}
