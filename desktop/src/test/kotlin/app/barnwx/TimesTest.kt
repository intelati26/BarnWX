package app.barnwx

import app.barnwx.Sense.Kind
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.util.Random
import kotlin.math.*
import kotlin.test.*

/** The history of the user's alerts, with made-up readings every 5 minutes. */
class TimesTest {
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "w.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
    private val t0 = 1_782_000_000L
    private val temp = Sense.all(setOf(Field.TEMP)).first { it.key == "temp" }
    private fun store(v: List<Pair<Long, Double>>, f: Field = Field.TEMP) = Store.add(db, v.map { (t, x) -> t to arrayOfNulls<Long>(Field.entries.size).also { it[f.ordinal] = Math.round(x * f.scale) } })
    private fun every5(vararg v: Double) = store(v.mapIndexed { k, x -> t0 + k * 300L to x })
    private fun rule(kind: Kind, limit: Float, hours: Int = 1, sense: String = "temp", id: Int = 1) = Watch.Rule(id, sense, kind, limit, hours)
    @AfterTest fun back() { Watch.rules.toList().forEach { Watch.remove(db, it.id) } }

    @Test fun oneTimeFromItsFirstToItsLastReading() { every5(*DoubleArray(5) { 40.0 }, 31.0, 28.5, 30.0, *DoubleArray(20) { 40.0 }); val x = Times.of(db, temp, rule(Kind.BELOW, 32f)).single()
        assertEquals(t0 + 1500, x.from); assertEquals(600, x.long); assertEquals(28.5f, x.worst); assertFalse(x.on); assertEquals("28.5\u00B0", Times.said(x, temp)) }
    @Test fun backWithinTheHourIsTheSame() { every5(31.0, *DoubleArray(11) { 40.0 }, 31.0, *DoubleArray(13) { 40.0 }, 31.0); val l = Times.of(db, temp, rule(Kind.BELOW, 32f)); assertEquals(listOf(3600L, 0L), l.map { it.long }); assertEquals(listOf(false, true), l.map { it.on }) }
    @Test fun aFallHasItsSizeAndSign() { every5(*DoubleArray(6) { 70.0 }, 45.0, *DoubleArray(30) { 45.0 }); val x = Times.of(db, temp, rule(Kind.FALL, 20f)).single(); assertEquals(-25f, x.worst); assertTrue(Times.said(x, temp).startsWith("Fell 25")); assertTrue(Times.of(db, temp, rule(Kind.RISE, 20f)).isEmpty()) }
    @Test fun silencesAreTheGaps() { store(listOf(0L, 300L, 300 + 7200L, 7800L, 7800 + 7199L).map { t0 + it to 50.0 }); val x = Times.of(db, Sense.SILENT, rule(Kind.ABOVE, 0f, 2, "silent")).single(); assertEquals(t0 + 300, x.from); assertEquals(7200, x.long) }

    /** Whatever the kind, it begins at the readings where the alert itself speaks when it looks after every one of them. */
    @Test fun itIsWhatTheAlertWouldHaveSaid() { val any = Random(7); var x = 50.0; val v = (0..1500).map { k -> x += any.nextGaussian() * 2.2 + (50 - x) * 0.01; t0 + k * 300L to (x + 12 * sin(k / 288.0 * 2 * PI)) }
        for ((kind, limit, hours) in listOf(Triple(Kind.ABOVE, 60f, 1), Triple(Kind.BELOW, 40f, 1), Triple(Kind.RISE, 15f, 3), Triple(Kind.FALL, 15f, 3), Triple(Kind.CHANGE, 20f, 6), Triple(Kind.DAY, 18f, 1))) {
            db.exec("DELETE FROM obs"); store(v.take(1)); Watch.put(db, Watch.Rule(0, "temp", kind, limit, hours)); val told = ArrayList<Long>(); val senses = listOf(temp)
            Watch.check(db, senses, t0, t0) { emptyList() }; for (p in v.drop(1)) { store(listOf(p)); Watch.check(db, senses, p.first, p.first) { emptyList() }.forEach { told += it.t } }
            val r = Watch.rules.single(); val l = Times.of(db, temp, r); assertTrue(told.size > 2, "$kind: only ${told.size}"); assertEquals(told, l.map { it.from }, "$kind"); assertTrue(l.all { if (kind == Kind.BELOW) it.worst <= limit else abs(it.worst) >= limit - 0.01f }); Watch.remove(db, r.id) } }

    private fun time(id: Int, from: Long, long: Long, worst: Float, kind: Kind = Kind.ABOVE) = Times.Time(rule(kind, 0f, id = id), from, from + long, worst, false)
    private val some = listOf(time(1, 100, 50, 90f), time(2, 200, 10, 20f, Kind.BELOW), time(1, 300, 70, 95f), time(2, 400, 60, 5f, Kind.BELOW), time(3, 500, 1, -30f, Kind.CHANGE), time(3, 600, 2, 25f, Kind.CHANGE))
    private fun picked(rule: Int?, since: Long, o: Times.Order) = Times.pick(some, rule, since, o).map { it.from }
    @Test fun sorted() { assertEquals(listOf(600L, 500L, 400L, 300L, 200L, 100L), picked(null, 0, Times.Order.NEW)); assertEquals(listOf(100L, 200L), picked(null, 0, Times.Order.OLD).take(2)); assertEquals(listOf(300L, 400L, 100L), picked(null, 0, Times.Order.LONG).take(3))
        assertEquals(listOf(300L, 100L), picked(1, 0, Times.Order.FAR)); assertEquals(listOf(400L, 200L), picked(2, 0, Times.Order.FAR)); assertEquals(listOf(500L, 600L), picked(3, 0, Times.Order.FAR)) }
    @Test fun filtered() { assertEquals(listOf(400L, 200L), picked(2, 0, Times.Order.NEW)); assertEquals(listOf(600L, 500L, 400L), picked(null, 400, Times.Order.NEW)); assertEquals(emptyList(), picked(1, 301, Times.Order.NEW)) }
    @Test fun lengths() = assertEquals(listOf("one reading", "5 min", "1 h", "3 h 20 min", "47 h 59 min", "2 days", "2 days 4 h"), listOf(0L, 300L, 3600L, 12000L, 172740L, 172800L, 187200L).map(Times::long))
}
