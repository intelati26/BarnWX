package app.barnwx

import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.time.LocalDate
import kotlin.test.*

/** The charts made from hours: made-up readings with answers that can be told beforehand. */
class HoursTest {
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "h.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
    private val start = LocalDate.of(2026, 7, 1).atStartOfDay(zone).toEpochSecond()
    private fun put(from: Long, to: Long, step: Long, of: (Long) -> Map<Field, Double>) = Store.add(db, (from until to step step).map { t -> t to arrayOfNulls<Long>(Field.entries.size).also { r -> of(t).forEach { (f, v) -> r[f.ordinal] = Math.round(v * f.scale) } } })
    private fun hour(t: Long) = ((t - start) / 3600).toInt()
    @AfterTest fun back() = Units.groups.forEach { it.set(db, it.all[0]) }

    @Test fun anHourCountsOnceHoweverOftenItReports() {
        put(start, start + 6 * 86400, 3600) { t -> mapOf(Field.TEMP to 60.0 + hour(t) % 24) }; put(start + 6 * 86400, start + 12 * 86400, 300) { t -> mapOf(Field.TEMP to 70.0 + hour(t) % 24) }
        val r = Hours.daily(db); for (h in 0 until 24) assertEquals(65f + h, r[6][h], 0.01f); assertTrue(r[5].all { it.isNaN() }) }
    @Test fun aFallIsFoundOnceWithItsEnds() {
        put(start, start + 10 * 86400, 300) { t -> mapOf(Field.TEMP to if (t < start + 5 * 86400 + 43200) 80.0 else 50.0) }
        val r = Hours.changes(db, 3); assertEquals(1, r.falls.size); assertTrue(r.rises.isEmpty()); val f = r.falls[0]; assertEquals(-30f, f.by); assertEquals(80f, f.from); assertEquals(start + 5 * 86400 + 43200, f.t); assertEquals(1, r.of(7).falls.size); assertEquals(0, r.of(8).falls.size) }
    @Test fun aChangeOverMidnightIsOneEvent() { put(start, start + 4 * 86400, 300) { t -> mapOf(Field.TEMP to if (t < start + 2 * 86400 - 1800) 80.0 else 50.0) }; assertEquals(1, Hours.changes(db, 6).falls.size) }
    @Test fun anOutageIsNoChange() { put(start, start + 86400, 300) { mapOf(Field.TEMP to 80.0) }; put(start + 86400 + 40000, start + 2 * 86400, 300) { mapOf(Field.TEMP to 40.0) }; assertTrue(Hours.changes(db, 6).falls.isEmpty()) }
    @Test fun humidAirHasADirection() {
        put(start, start + 4 * 86400, 300) { t -> val s = hour(t) % 2 == 0; mapOf(Field.TEMP to 80.0, Field.WIND to 10.0, Field.DIR to if (s) 180.0 else 0.0, Field.DEW to if (s) 70.0 else 40.0) }; put(start + 4 * 86400, start + 5 * 86400, 300) { mapOf(Field.TEMP to 80.0, Field.WIND to 0.0, Field.DIR to 90.0, Field.DEW to 55.0) }
        val r = Hours.moist(db, emptySet(), null); assertEquals(70f, r.mid[8]); assertEquals(40f, r.mid[0]); assertEquals(50f, r.share[8], 0.1f); assertTrue(r.mid[4].isNaN()); assertEquals(55f, r.calm); assertEquals(0, Hours.moist(db, setOf(1), null).n) }
    @Test fun wetHoursAreCounted() {
        put(start, start + 20 * 86400, 300) { t -> val h = (t - start) % 86400 / 3600.0; mapOf(Field.TEMP to 70.0, Field.RDAY to if (h < 15) 0.0 else if (h < 17) (h - 15) * 0.6 else 1.2) }
        val r = Hours.wet(db, emptyList()); assertEquals(480, r.all); assertEquals(40f, r.wet.toFloat(), 21f); assertEquals(62f, r.month[6], 31.1f); assertTrue(r.day[15] > 99f && r.day[16] > 99f); assertEquals(0f, r.day[3]); assertTrue(r.month[0].isNaN())
        assertEquals(240, Hours.wet(db, listOf(LocalDate.of(2026, 7, 1)..LocalDate.of(2026, 7, 10))).all) }
    @Test fun heatAndChill() {
        put(start, start + 2 * 86400, 300) { t -> mapOf(Field.TEMP to if (hour(t) % 24 in 12..15) 95.0 else 70.0, Field.RH to 50.0, Field.WIND to 0.0) }
        val r = Hours.feel(db, emptySet(), null); assertEquals(48, r.n); assertEquals(48, r.hours.sum()); val h = r.hot.first { it.limit == 105f }; assertEquals(8, h.hours); assertEquals(2, h.days); assertEquals(4, h.run); assertTrue(r.hot.none { it.limit == 115f }); assertTrue(r.cold.isEmpty()) }
}
