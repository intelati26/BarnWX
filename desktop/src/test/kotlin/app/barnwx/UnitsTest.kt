package app.barnwx

import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.*

class UnitsTest {
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "u.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
    private fun use(vararg keys: String) = Units.groups.forEach { g -> g.set(db, g.all.firstOrNull { it.key in keys } ?: g.all[0]) }
    @AfterTest fun back() = use()

    @Test fun asStoredWhenNothingIsChosen() {
        use(); assertEquals("71.3\u00B0", Show.TEMP(71.3f, 1)); assertEquals("0.25 in", Show.RAIN(0.25f, 2)); assertEquals("12 mph", Show.WIND(12f)); assertEquals("7 miles", Show.FAR.words(7f)); assertEquals("\u00B0F", Show.TEMP.short)
        assertEquals("+2.5\u00B0", Show.GAP.off(2.5f, 1)); assertEquals("\u22123\u00B0", Show.GAP.off(-3f)); assertEquals("-", Show.GAP.n(Float.NaN))
    }
    @Test fun metric() {
        use("c", "mm", "kmh", "km"); assertEquals("0.0\u00B0", Show.TEMP(32f, 1)); assertEquals("-40\u00B0", Show.TEMP(-40f)); assertEquals("5.0\u00B0", Show.GAP(9f, 1)); assertEquals("+0.6\u00B0", Show.GAP.off(1f, 1))          // a difference has no 32 in it
        assertEquals("12.7 mm", Show.RAIN(0.5f, 2)); assertEquals("0.3 mm", Show.RAIN(0.01f, 2)); assertEquals("25.4 cm", Show.SNOW(10f, 1)); assertEquals("16 km/h", Show.WIND(10f)); assertEquals("40 km", Show.FAR(25f))
        use("ms"); assertEquals("4.5 m/s", Show.WIND(10f)); use("kn"); assertEquals("9 kn", Show.WIND(10f))
    }
    @Test fun thereAndBack() { for (k in listOf(emptyArray(), arrayOf("c", "mm", "kmh", "km"), arrayOf("ms"), arrayOf("kn"))) { use(*k); for (s in Show.entries) for (v in listOf(-31.4f, 0f, 0.01f, 55f, 104.9f)) assertEquals(v, s.back(s.to(v)), 1e-4f) } }

    @Test fun marksAreRoundInTheUnitShown() {
        use("c"); val s = fitted(47.5f, 82.7f, Show.TEMP); assertTrue(s.lo <= 47.5f && s.hi >= 82.7f); assertEquals(listOf("10", "20", "30"), s.marks.map(s::say))
        assertEquals(0f, fitted(0f, 1.2f, Show.RAIN, true).lo); use("mm"); assertEquals(listOf("0", "10", "20", "30"), fitted(0f, 1.2f, Show.RAIN, true).let { it.marks.map(it::say) })
        use(); val f = fitted(47.5f, 82.7f, Show.TEMP); assertEquals(listOf(50f, 60f, 70f, 80f), f.marks)
    }
    /** A limit of 0 °C has to count a day of exactly 32.0 °F, and one of 20 °C a reading of 68.0. */
    @Test fun aLimitCountsTheDayThatIsExactlyThere() {
        use("c"); for (d in Units.limits) { val f = Units.ofDegree(d); assertEquals(d, Units.degree(f)); assertEquals((d * 18 + 320) / 10f, f) }
        use(); for (d in Units.limits) assertEquals(d.toFloat(), Units.ofDegree(d))
    }
    @Test fun theLimitOfNearFollowsTheUnit() { use(); assertEquals(3f, Climate.close); assertEquals("3\u00B0", closeText(Climate.close)); use("c"); assertEquals("1.5\u00B0", closeText(Climate.close)) }
    @Test fun keptAndReadAgain() { use("c"); Settings.set(db, "unit_rain", "mm"); Units.load(db); assertTrue(Units.celsius && Units.metric && !Units.km); Settings.set(db, "unit_temp", "unknown"); Units.load(db); assertFalse(Units.celsius) }
    @Test fun pressure() { use(); assertEquals("1013.2 hPa", Show.PRESS(1013.2f, 1)); assertEquals("1013", Show.PRESS.n(1013.2f)); use("inhg"); assertEquals("29.92 inHg", Show.PRESS(1013.2f, 1)); assertEquals("29.92", Show.PRESS.n(1013.2f)); assertEquals("0.10", Show.PRESS.n(3.5f, 1))
        val s = fitted(1003f, 1021f, Show.PRESS); assertEquals(listOf("29.8", "30.0"), s.marks.map(s::say).filter { it in listOf("29.8", "30.0") }) }
    @Test fun clocks() { val t = java.time.LocalDate.of(2026, 7, 1).atTime(15, 5).atZone(zone).toEpochSecond(); use(); assertEquals("3:05 PM", clockTime(t)); assertEquals("3 PM", hourName(t - 300)); assertEquals("12 AM", hourOf(0))
        use("24"); assertEquals("15:05", clockTime(t)); assertEquals("15:00", hourName(t - 300)); assertEquals("00:00", hourOf(0)) }
    @Test fun restInTheHeat() { assertNull(rest(79.9f)); assertNull(rest(Float.NaN)); assertEquals(listOf(15, 30, 40, 45), listOf(80f, 85f, 88f, 90f).map(::rest)) }
    /** An inch is 25.4 mm by definition, so odd quarters of an inch end in exactly half a tenth of a mm, which rounds up. */
    @Test fun halvesRoundUp() { use("mm"); assertEquals(listOf("6.4 mm", "19.1 mm", "31.8 mm", "44.5 mm"), listOf(0.25f, 0.75f, 1.25f, 1.75f).map { Show.RAIN(it, 2) }) }
}
