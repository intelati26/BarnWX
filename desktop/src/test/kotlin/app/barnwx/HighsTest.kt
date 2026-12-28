package app.barnwx

import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.time.LocalDate
import kotlin.math.*
import kotlin.test.*

/** Lows and highs by period, against readings made up for it. */
class HighsTest {
    private val place = Files.createTempDirectory("barnwx").toFile().let { dir -> object : Place { override val db = File(dir, "h.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) } }
    private val db = Store.open(place); private val first = LocalDate.of(2026, 1, 20)
    private fun at(d: LocalDate, h: Double) = d.atStartOfDay(zone).toEpochSecond() + (h * 3600).toLong()
    private fun put(d: LocalDate, hours: IntRange, of: (Int) -> Map<Field, Double>) = Store.add(db, hours.map { h -> at(d, h.toDouble()) to arrayOfNulls<Long>(Field.entries.size).also { r -> of(h).forEach { (f, v) -> r[f.ordinal] = Math.round(v * f.scale) } } })
    private fun sense(k: String) = Highs.senses(Field.entries.toSet()).first { it.key == k }

    @Test fun periodsHoldTheirDays() {
        for (k in 0..40) put(first.plusDays(k.toLong()), 0..23) { h -> mapOf(Field.TIN to 60.0 + k + if (h == 15) 10.0 else if (h == 4) -10.0 else 0.0) }
        val days = Highs.days(db, sense("tin"), emptyList()); assertEquals(41, days.size); val d = days[3]; assertEquals(53f, d.lo); assertEquals(73f, d.hi); assertEquals(at(d.from, 4.0), d.loT); assertEquals(at(d.from, 15.0), d.hiT); assertEquals(63f, d.mean, 0.01f); assertTrue(d.whole)
        val m = Highs.by(days, Highs.Per.MONTH); assertEquals(listOf(12, 28, 1), m.map { it.days }); assertEquals(50f, m[0].lo); assertEquals(81f, m[0].hi); assertEquals(1, Highs.by(days, Highs.Per.YEAR).size); assertEquals(41, Highs.by(days, Highs.Per.WEEK).sumOf { it.days }); assertTrue(Highs.by(days, Highs.Per.WEEK).drop(1).dropLast(1).all { it.days == 7 })
        val now = first.plusDays(40); assertEquals("12 of 31 days", Highs.note(m[0], Highs.Per.MONTH, now)); assertEquals("", Highs.note(m[1], Highs.Per.MONTH, now)); assertEquals("so far", Highs.note(m[2], Highs.Per.MONTH, now)) }
    @Test fun aDayWithHoursMissingSaysSo() { put(first, 0..9) { mapOf(Field.RH to 50.0) }; put(first.plusDays(1), 0..23) { mapOf(Field.RH to 50.0) }; val d = Highs.days(db, sense("rh"), emptyList()); assertEquals("hours missing", Highs.note(d[0], Highs.Per.DAY, first.plusDays(1))); assertEquals("so far", Highs.note(d[1], Highs.Per.DAY, first.plusDays(1))) }
    @Test fun feelsLikeIsTheFrontPages() {
        Store.add(db, (0..200).map { k -> at(first, 0.0) + k * 300L to arrayOfNulls<Long>(Field.entries.size).also { it[Field.TEMP.ordinal] = 200 + k % 7L; it[Field.RH.ordinal] = 60; it[Field.WIND.ordinal] = (k * 37 % 200).toLong() } })
        val a = Highs.days(db, sense("feels"), emptyList()).single(); val want = ArrayList<Float>(); for (k in 0..200) { val w = (max(0, k - 2)..k).map { (it * 37 % 200) / 10f }.average().toFloat(); want += feelsLike((200 + k % 7) / 10f, 60f, w) }; assertEquals(want.min(), a.lo, 0.01f); assertEquals(want.max(), a.hi, 0.01f)
        val late = ArrayList<Float>(); sense("feels").each(db, at(first, 0.0) + 100 * 300L) { _, v -> late += v }; assertEquals(100, late.size); assertEquals(want[101], late[0], 0.01f) }
    @Test fun everySensorHasAShape() { for (s in Highs.senses(Field.entries.toSet())) { Highs.shape(s); assertNull(s.words) }; assertEquals(Highs.Shape.RANGE, Highs.shape(sense("tin"))); assertEquals(Highs.Shape.TOP, Highs.shape(sense("gust"))); assertEquals(Highs.Shape.SUM, Highs.shape(sense("rday"))); assertEquals(Highs.Shape.NEAR, Highs.shape(sense("ldist"))) }
}
