package app.barnwx

import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.time.LocalDate
import kotlin.test.*
import kotlinx.coroutines.runBlocking

/** The charts made from daily records, with made-up records whose answers can be told beforehand. */
class RecordTest {
    private fun past(from: LocalDate, to: LocalDate, of: (LocalDate) -> List<Float>): Past { val n = (to.toEpochDay() - from.toEpochDay()).toInt() + 1; val v = Array(4) { FloatArray(n) }
        for (i in 0 until n) of(from.plusDays(i.toLong())).forEachIndexed { k, x -> v[k][i] = x }; return Past("X", "X", from.toEpochDay(), v[0], v[1], v[2], v[3]) }
    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d)

    @Test fun aWarmMonthShowsLately() {
        val p = past(day(1990, 1, 1), day(2026, 6, 30)) { d -> listOf(if (d >= day(2026, 6, 1)) 80f else 70f, 50f, if (d >= day(2026, 6, 1)) 0.3f else 0.1f, 0f) }; val u = Record.normal(p, Value.HIGH)!!; assertTrue(u.all { it == 70f })
        val a = Record.lately(p, Value.HIGH, u, 30, day(2026, 6, 30), 100); assertEquals(100, a.size); assertEquals(10f, a[99], 0.001f); assertEquals(5f, a[84], 0.001f); assertEquals(0f, a[69], 0.001f)
        assertEquals(6f, Record.lately(p, Value.RAIN, Record.normal(p, Value.RAIN)!!, 30, day(2026, 6, 30), 10)[9], 0.01f)
        assertTrue(Record.lately(p, Value.HIGH, u, 30, day(2026, 7, 30), 40)[39].isNaN()); assertNull(Record.normal(past(day(2025, 1, 1), day(2026, 1, 1)) { listOf(1f, 1f, 1f, 1f) }, Value.HIGH)) }
    @Test fun monthsOfYears() {
        val p = past(day(2020, 1, 1), day(2022, 6, 15)) { d -> listOf(if (d.year == 2021) 60f else 50f, 40f, if (d == day(2021, 3, 9)) Float.NaN else 0.1f, 0f) }; val g = Record.grid(p, Value.HIGH)
        assertEquals(2020, g.first); assertEquals(3, g.month.size); assertEquals(60f, g.month[1][0]); assertTrue(g.month[2][5].isNaN()); assertEquals(160f / 3, g.mean[0], 0.01f); assertEquals(3.1f, Record.grid(p, Value.RAIN).month[0][0], 0.001f); assertEquals(3.0f, Record.grid(p, Value.RAIN).month[1][2], 0.001f) }
    @Test fun highsMeetLows() {
        val p = past(day(2026, 1, 1), day(2026, 1, 10)) { d -> if (d.dayOfMonth == 5) listOf(71f, 20f, 0f, 0f) else listOf(50f, 44f, 0f, 0f) }; val r = Record.pairs(p, emptySet())
        assertEquals(20f, r.low); assertEquals(50f, r.high); assertEquals(9, r.n[4][0]); assertEquals(1, r.n[0][4]); assertEquals(day(2026, 1, 5), p.date(r.wide[0])); assertEquals(5, r.narrow.size); assertEquals(0, Record.pairs(p, setOf(7)).days) }
    @Test fun dayToDay() {
        val p = past(day(2026, 1, 1), day(2026, 1, 31)) { d -> listOf(if (d.dayOfMonth % 2 == 0) 60f else if (d.dayOfMonth == 21) 20f else 50f, 40f, 0f, 0f) }; val r = Record.steps(p, Value.HIGH)
        assertEquals(40f, r.most[0]); assertEquals(-40f, r.least[0]); assertEquals(day(2026, 1, 22), p.date(r.up[0])); assertEquals(day(2026, 1, 21), p.date(r.down[0])); assertEquals(12f, r.mean[0], 0.01f); assertTrue(r.mean[1].isNaN()) }
    @Test fun thenAndNowNeverShareAYear() {
        val p = past(day(1981, 1, 1), day(2026, 12, 31)) { d -> listOf(if (d.year < 2004) 50f else 55f, 40f, 0f, 0f) }; val (a, b) = Record.halves(p)!!; assertEquals(1981..2003, a); assertEquals(2004..2026, b)
        assertTrue(Record.only(p, a).hi.filter { !it.isNaN() }.all { it == 50f }); assertNull(Record.halves(past(day(2000, 1, 1), day(2026, 1, 1)) { listOf(1f, 1f, 1f, 1f) })) }
    @Test fun stretchesShareNoDay() {
        val p = past(day(2026, 1, 1), day(2026, 3, 31)) { d -> listOf(if (d in day(2026, 2, 1)..day(2026, 2, 3)) 90f else if (d == day(2026, 3, 1)) Float.NaN else 50f, 40f, if (d.dayOfYear == 40) 2f else 0f, 0f) }
        val r = Record.stretches(p, Value.HIGH, 3, true); assertEquals(day(2026, 2, 1), r[0].from); assertEquals(90f, r[0].v, 0.001f); assertEquals(50f, r[1].v, 0.001f)
        for (x in r) for (y in r) if (x !== y) assertTrue(Math.abs(x.from.toEpochDay() - y.from.toEpochDay()) >= 3); assertTrue(r.none { it.from in day(2026, 2, 27)..day(2026, 3, 1) }); assertEquals(1, Record.stretches(p, Value.RAIN, 7, true).size) }
    @Test fun recordsBelongToTheLatestYear() {
        val p = past(day(2010, 1, 1), day(2021, 12, 31)) { d -> listOf(if (d.year == 2012 && d.monthValue == 7) 100f else 50f, if (d.year == 2015 && d.monthValue == 1) 0f else 30f, 0f, 0f) }
        val h = Record.sets(p, Value.HIGH); assertEquals(31, h.high[2]); assertEquals(366, h.high.sum()); assertEquals(31, Record.sets(p, Value.LOW).low[5]); assertEquals(0, Record.sets(p, Value.RAIN).high.sum()) }
    @Test fun halfTheRainOnFewDays() {
        val p = past(day(2023, 1, 1), day(2025, 12, 31)) { d -> listOf(50f, 40f, if (d.dayOfMonth == 1) 3f else if (d.dayOfMonth <= 11) 0.1f else 0f, 0f) }; val f = Record.fifths(p)!!
        assertEquals(48f, f.total, 0.2f); assertEquals(132f, f.wet, 0.5f); assertEquals(8f, f.half, 0.2f); assertEquals(3f, f.ends[4]); assertEquals(0.1f, f.ends[0]); assertEquals(2025, f.year); assertEquals(132, f.now.sum()); assertEquals(132f, f.days.sum(), 0.5f) }
    @Test fun trends() { assertEquals(0.5f, Record.trend((1..40).map { Study.Year(1980 + it, 50 + it * 0.05f, 365, false) }), 0.001f); assertTrue(Record.trend((1..20).map { Study.Year(it, 1f, 365, false) }).isNaN()) }
    @Test fun aDrySpell() {
        val p = past(day(2026, 1, 1), day(2026, 3, 1)) { d -> listOf(50f, 40f, if (d.dayOfYear == 10 || d.dayOfYear == 31) 0.01f else 0f, 0f) }; val s = Study.spells(p, Ask(Value.RAIN, Way.DAYS, false, 0.01f)); assertEquals(listOf(9, 20, 29), s.map { it.days }) }
    @Test fun anyStationCanBeAdded() = runBlocking {
        val dir = Files.createTempDirectory("barnwx").toFile(); val db = Db.shared(object : Place { override val db = File(dir, "r.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) });
        val had = Settings.get(db.sql, Climate.CHOSEN); val near = Settings.get(db.sql, Climate.NEAR); Settings.remove(db.sql, Climate.CHOSEN); Settings.remove(db.sql, Climate.NEAR); Climate.load(db.sql)
        val all = Climate.sites(); val s = all.like("chicago IL").first(); assertTrue("Chicago" in s.name); assertTrue(all.like("zzzz").isEmpty())
        Nearby.load(db); assertTrue(Nearby.sites.isEmpty()); Nearby.add(db.sql, s); Nearby.add(db.sql, s); assertEquals(listOf(s.id), Nearby.sites.map { it.first }); Nearby.load(db); assertEquals(listOf(s.id to s.name), Nearby.sites)
        Climate.choose(db.sql, s.id); Nearby.load(db); assertEquals(1, Nearby.sites.size); assertEquals(s.id, Climate.around(all)[0].id)
        Settings.remove(db.sql, Climate.CHOSEN); Climate.load(db.sql); Nearby.remove(db.sql, s.id); Nearby.load(db); assertTrue(Nearby.sites.isEmpty())
        had?.let { Climate.choose(db.sql, it) }; near?.let { Settings.set(db.sql, Climate.NEAR, it) }; Unit }
}
