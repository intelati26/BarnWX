package app.barnwx

import kotlin.math.abs
import kotlin.test.*

/** Heat stress worked out from the other sensors. */
class HeatTest {
    private fun near(want: Double, got: Double, by: Double, what: String = "") = assertTrue(abs(want - got) <= by, "$what: $want, got $got")
    private fun height(cz: Double) = Math.toDegrees(Math.asin(cz))

    /** A row of the check sheet that came with the published program: 36 °C, dew point 11 °C, 1 m/s, 980 W/m2, 1001 hPa and a globe of 15 cm make 66.01 °C. */
    @Test fun theGlobeIsAsPublished() { val e = 1.004 * 6.1121 * Math.exp(17.502 * 36 / (36 + 240.97)) * 0.22142; near(66.0128, Heat.globe(309.15, e, 1001.0, 1.0, 980.0, 0.6, 1.0, 0.15) - 273.15, 0.05) }
    /** Against the published equations solved in another way (a plain repeated step, in Python). */
    @Test fun sameAsTheEquationsSolvedAnotherWay() {
        listOf(listOf(95.0, 50.0, 5.0, 900.0, 1000.0, 0.9, 91.28), listOf(88.0, 75.0, 3.0, 600.0, 980.0, 0.7, 90.69), listOf(90.0, 40.0, 12.0, 800.0, 1013.0, 0.8, 81.60), listOf(75.0, 95.0, 1.0, 0.0, 1000.0, -0.3, 73.70), listOf(100.0, 20.0, 8.0, 950.0, 900.0, 0.95, 84.01), listOf(85.0, 70.0, 0.0, 300.0, 1000.0, 0.4, 91.21))
            .forEach { x -> near(x[6], Heat.wbgt(x[0].toFloat(), x[1].toFloat(), x[2].toFloat(), x[3].toFloat(), x[4].toFloat(), height(x[5])).toDouble(), 0.05, "$x") } }
    @Test fun eachSensorPullsTheRightWay() { fun w(t: Float = 90f, rh: Float = 50f, v: Float = 5f, s: Float = 700f) = Heat.wbgt(t, rh, v, s, 1000f, 60.0)
        assertTrue(w(t = 95f) > w()); assertTrue(w(rh = 70f) > w()); assertTrue(w(v = 15f) < w()); assertTrue(w(s = 200f) < w()); assertTrue(w(Float.NaN).isNaN()); assertTrue(w(rh = 0f).isNaN())
        assertEquals(Heat.wbgt(90f, 50f, 5f, 700f, 1000f, 60.0), Heat.wbgt(90f, 50f, 5f, 700f, Float.NaN, 60.0)) }
    /** The place is the climate station's, so sunset can be some minutes off: no jump then. */
    @Test fun duskIsSmooth() { for (off in listOf(-1.8, 0.0, 1.8)) { val run = Heat.Run(39.1, -94.6 + off); var was = Float.NaN; val t = 1_782_086_400L          // 21 June, 7 PM; the sun sets at 8:49
        for (i in 0..36) { val sun = Sun.haurwitz(Sun.height(t + i * 300L, 39.1, -94.6)) + if (i < 24) 5f else 0f; val x = run.next(t + i * 300L, 85f, 60f, 3f, sun, 985f); if (!was.isNaN()) assertTrue(abs(x - was) < 1f, "$off, $i: $was to $x"); was = x } } }
    /** Every weather there is has an answer that lies between a wet thermometer's and a hot globe's. */
    @Test fun alwaysSettles() { for (t in -40..130 step 10) for (rh in listOf(1, 20, 60, 100)) for (v in listOf(0, 1, 10, 80)) for (s in listOf(0, 5, 300, 1300)) for (up in listOf(-20.0, 0.6, 3.0, 30.0, 89.0)) {
        val x = Heat.wbgt(t.toFloat(), rh.toFloat(), v.toFloat(), s.toFloat(), 950f, up); assertTrue(x > t - 60 && x < t + 60, "$t $rh $v $s $up: $x") } }
    @Test fun wholeYearsAreQuick() { val run = Heat.Run(35.0, -97.0); val t0 = System.nanoTime(); var n = 0; for (i in 0 until 105_120) if (!run.next(1_750_000_000L + i * 300L, 80f + i % 20, 50f, 5f, 500f, 980f).isNaN()) n++; assertEquals(105_120, n); val ms = (System.nanoTime() - t0) / 1_000_000; println("HEAT YEAR $ms ms"); assertTrue(ms < 5000) }

    private fun store(): Sql { val dir = java.nio.file.Files.createTempDirectory("heat").toFile(); return Store.open(object : Place { override val db = java.io.File(dir, "w.db"); override val scratch = java.io.File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: java.io.File) {}; override fun connect(f: java.io.File): Sql = ComputerSql(java.sql.DriverManager.getConnection("jdbc:sqlite:$f")) }) }
    @AfterTest fun back() = Climate.load(store())          // no place again
    /** From storage, for alerts and highs: the same as the graph's line, and only with a place and all the sensors. */
    @Test fun theStoredReadingsGiveTheSameLine() {
        prepare(); back(); val db = store(); val need = setOf(Field.TEMP, Field.RH, Field.WIND, Field.SOLAR); val noon = 1_782_064_800L; val start = noon - 6 * 3600; val n = 144          // 21 June 2026, 18 UTC
        val rows = (0 until n).map { i -> (start + i * 300L) to arrayOfNulls<Long>(Field.entries.size).also { r -> fun p(f: Field, x: Double) { r[f.ordinal] = Math.round(x * f.scale) }; val up = Math.sin(Math.PI * i / n); p(Field.TEMP, 75 + 20 * up); p(Field.RH, 80 - 35 * up); p(Field.WIND, 4.0 + i % 3); p(Field.SOLAR, 950 * up); p(Field.PABS, 985.0) } }
        Store.add(db, rows); assertFalse(Heat.can(need)); assertTrue(Sense.all(need).none { it.key == Heat.KEY }); Climate.locate(db, 39.1, -94.6); assertTrue(Heat.can(need)); assertFalse(Heat.can(need - Field.SOLAR))
        val sense = Sense.all(need).single { it.key == Heat.KEY }; val got = ArrayList<Pair<Long, Float>>(); sense.each(db, Long.MIN_VALUE) { t, v -> got += t to v }
        val r = Readings(start, start + n * 300L, LongArray(n) { rows[it].first }, Array(Field.entries.size) { f -> FloatArray(n) { rows[it].second[f]?.let { x -> x / Field.entries[f].scale } ?: Float.NaN } })
        assertEquals(n, got.size); got.forEachIndexed { i, (t, v) -> assertEquals(r.t[i], t); near(r.heat[i].toDouble(), v.toDouble(), 0.001) }; assertTrue(got.maxOf { it.second } in 84f..95f, "${got.maxOf { it.second }}")
        val late = ArrayList<Float>(); sense.each(db, r.t[99]) { _, v -> late += v }; assertEquals(44, late.size); near(r.heat[100].toDouble(), late[0].toDouble(), 0.001)          // the 10 minutes before count here too
        assertEquals(1, tiles(r, need).count { it.key == "wbgt" }); assertTrue(condition("wbgt", r, r.t.last()) == null || r.stress >= 80f) }
}
