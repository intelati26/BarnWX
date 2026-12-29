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
        val r = Hourly.of(db, Air.TEMP).grid(Hourly.How.AVG); for (h in 0 until 24) assertEquals(65f + h, r[6][h], 0.01f); assertTrue(r[5].all { it.isNaN() }) }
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
        val r = Hours.wet(db, emptyList()); assertEquals(480, r.all); assertEquals(40f, r.wet.toFloat(), 0f); assertEquals(62f, r.month[6], 0.01f); assertTrue(r.day[15] > 99f && r.day[16] > 99f); assertEquals(0f, r.day[3]); assertTrue(r.month[0].isNaN())
        assertEquals(240, Hours.wet(db, listOf(LocalDate.of(2026, 7, 1)..LocalDate.of(2026, 7, 10))).all) }
    @Test fun heatAndChill() {
        put(start, start + 2 * 86400, 300) { t -> mapOf(Field.TEMP to if (hour(t) % 24 in 12..15) 95.0 else 70.0, Field.RH to 50.0, Field.WIND to 0.0) }
        val r = Hours.feel(db, emptySet(), null); assertEquals(48, r.n); assertEquals(48, r.hours.sum()); val h = r.hot.first { it.limit == 105f }; assertEquals(8, h.hours); assertEquals(2, h.days); assertEquals(4, h.run); assertTrue(r.hot.none { it.limit == 115f }); assertTrue(r.cold.isEmpty()) }

    @Test fun everyChangeIsCountedOncePerHour() {
        put(start, start + 4 * 86400, 300) { t -> mapOf(Field.PRES to if (hour(t) < 48) 1010.0 else 1020.0) }
        val r = Hours.changes(db, 6, Sense.all(setOf(Field.PRES))[0]); assertEquals(1, r.rises.size); assertEquals(10f, r.rises[0].by, 0.01f); assertEquals(91, r.all.size, "96 hours, less 5: the sixth has a reading 10 minutes short of 6 hours after the first"); assertEquals(6, r.all.count { it > 9 }); assertTrue(Hours.changes(db, 6).all.isEmpty()) }
    @Test fun aRunOfHoursEndsWithAGap() {
        put(start, start + 5 * 86400, 1800) { t -> mapOf(Field.TEMP to if (hour(t) in 10..39 || hour(t) in 60..69) 95.0 else 70.0) }; put(start + 6 * 86400, start + 7 * 86400, 3600) { mapOf(Field.TEMP to 95.0) }
        val s = Hourly.of(db, Air.TEMP); assertEquals(listOf(30, 24, 10), s.runs(true, 90f).map { it.hours }); val a = s.runs(true, 90f)[0]; assertEquals(10, a.clock); assertEquals(LocalDate.of(2026, 7, 1), a.from); assertTrue(s.runs(true, 96f).isEmpty()); assertEquals(listOf(144 - 40 - 24), listOf(s.runs(false, 70f).sumOf { it.hours })) }
    @Test fun theGridKnowsLimitsAndExtremes() {
        put(start, start + 10 * 86400, 3600) { t -> mapOf(Field.TEMP to if (hour(t) / 24 < 3) 95.0 else 75.0) }; val s = Hourly.of(db, Air.TEMP)
        assertEquals(30f, s.grid(Hourly.How.PAST, true, 90f)[6][12], 0.01f); assertEquals(70f, s.grid(Hourly.How.PAST, false, 75f)[6][12], 0.01f); assertEquals(95f, s.grid(Hourly.How.TOP)[6][5]); assertEquals(75f, s.grid(Hourly.How.BOTTOM)[6][5]); assertEquals(81f, s.grid(Hourly.How.AVG)[6][5], 0.01f) }
    @Test fun drynessIsWhatTheAirCouldTakeUp() {
        assertEquals(0f, Air.DRY.from(77f, 100f, 0f), 0.001f); assertEquals(31.7f / 2, Air.DRY.from(77f, 50f, 0f), 0.1f); assertEquals(6.112f, Air.MOIST.from(32f, 0f, 0f), 0.001f); assertTrue(Air.DRY.from(77f, Float.NaN, 0f).isNaN())
        assertEquals(91f, Air.TEMP.round(90f, 1), 0.01f); assertEquals(75f, Air.RH.round(80f, -1), 0.01f); Units.temp.let { it.set(db, it.all[1]) }; assertEquals("33\u00B0", Air.TEMP.say(Air.TEMP.round(90f, 1), 0)) }
    @Test fun weeksOfTheYear() {
        put(start, start + 21 * 86400, 3600) { t -> mapOf(Field.RH to 50.0 + hour(t) % 24) }; val w = Hourly.of(db, Air.RH).weeks(); val k = slot(715, false) / 7
        assertEquals(2026, w.year); assertEquals(61.5f, w.mid[k], 0.01f); assertEquals(50f, w.low[k]); assertEquals(73f, w.high[k]); assertEquals(61.5f, w.now[k], 0.01f); assertTrue(w.mid[0].isNaN()) }
    @Test fun windByMonthHourAndTemperature() {
        put(start, start + 20 * 86400, 1800) { t -> val day = hour(t) % 24 in 12..17; mapOf(Field.TEMP to if (day) 91.0 else 71.0, Field.WIND to if (day) 12.0 else 4.0, Field.GUST to if (day) 25.0 else 6.0, Field.DIR to if (day) 200.0 else 0.0) }
        val r = Windy.of(db); assertEquals(6f, r.month[6], 0.01f); assertTrue(r.month[0].isNaN()); assertEquals(25f, r.gust[6]); assertEquals(0, r.dir[6]); assertEquals(-1, r.dir[0]); assertEquals(12f, r.day[12][13], 0.01f); assertEquals(4f, r.day[6][3], 0.01f)
        assertEquals(70f, r.from); assertEquals(5, r.some.size); assertEquals(0f, r.some[0]); assertEquals(100f, r.some[4]); assertEquals(0f, r.much[4]); assertTrue(r.some[2].isNaN()) }
    @Test fun rainHasATemperature() {
        put(start, start + 20 * 86400, 300) { t -> val h = (t - start) % 86400 / 3600.0; mapOf(Field.TEMP to if (h >= 15 && h < 17) 61.0 else 82.0, Field.RDAY to if (h < 15) 0.0 else if (h < 17) (h - 15) * 0.6 else 1.2) }
        val r = Hours.wet(db, emptyList()); assertEquals(60f, r.from); assertTrue(r.temp[0] > 99f); assertEquals(0f, r.temp.last()); assertTrue(r.temp[2].isNaN()) }
    /** A reading at 5:00 tells what fell up to 5:00, so its rain is the 4 o'clock hour's; one at 5:05 is the 5 o'clock hour's. */
    @Test fun rainUpToTheHourIsNotTheNextHours() {
        for ((step, last) in listOf(300L to 17 * 3600L, 300L to 17 * 3600L + 300, 3600L to 17 * 3600L)) { db.exec("DELETE FROM obs"); put(start, start + 20 * 86400, step) { t -> mapOf(Field.TEMP to 70.0, Field.RDAY to if ((t - start) % 86400 < last) 0.0 else 0.1) }
            val r = Hours.wet(db, emptyList()); val hour = if (last % 3600 == 0L) 16 else 17; assertEquals(480, r.all); assertEquals(20, r.wet); assertEquals(100f, r.day[hour]); assertEquals(100f, r.day.sum(), "one hour only: $step $last") } }
}
