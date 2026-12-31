package app.barnwx

import app.barnwx.Sense.Kind
import app.barnwx.Watch.Often
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.*

/** How often an alert speaks: once, once an hour, or for every reading. Made-up gusts and temperatures every 5 minutes. */
class OftenTest {
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "o.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
    private val t0 = 1_782_000_000L
    private var last = t0
    private fun put(f: Field, v: Double) { last += 300; Store.add(db, listOf(last to arrayOfNulls<Long>(Field.entries.size).also { it[f.ordinal] = Math.round(v * f.scale) })) }
    private fun look(now: Long = last + 60) = Watch.check(db, Sense.all(setOf(Field.TEMP, Field.GUST, Field.RDAY)), last, now) { emptyList() }
    /** The readings that were told of, by their number from 1, when each is looked at as it comes. */
    private fun told(f: Field, vararg v: Double): List<Int> { val a = last; return v.flatMap { put(f, it); look().map { n -> ((n.t - a) / 300).toInt() } } }
    private fun rule(sense: String, kind: Kind, limit: Float, often: Often) = Watch.put(db, Watch.Rule(0, sense, kind, limit, 1, often))
    @AfterTest fun back() { Watch.rules.toList().forEach { Watch.remove(db, it.id) }; db.close() }

    @Test fun everyReadingPastTheLimitIsTold() { put(Field.GUST, 5.0); rule("gust", Kind.ABOVE, 30f, Often.EACH); look(); assertEquals(listOf(1, 2, 4, 6), told(Field.GUST, 31.0, 35.0, 12.0, 30.0, 29.0, 44.0)) }
    /** The station sends the highest wind of 10 minutes, so the next reading can hold the same gust; the one after that cannot. */
    @Test fun oneGustInTwoReadingsCountsOnce() { put(Field.GUST, 5.0); rule("gust", Kind.ABOVE, 30f, Often.EACH); look(); assertEquals(listOf(1, 4, 5), told(Field.GUST, 33.0, 33.0, 10.0, 33.0, 34.0)) }
    @Test fun theSameTemperatureTwiceIsTwoReadings() { put(Field.TEMP, 40.0); rule("temp", Kind.BELOW, 32f, Often.EACH); look(); assertEquals(listOf(1, 2, 3), told(Field.TEMP, 31.0, 31.0, 31.0)) }
    /** Gusts past the limit for two and a half hours: at once, and an hour after each time it was told. */
    @Test fun onceAnHourWhileItLasts() { put(Field.GUST, 5.0); rule("gust", Kind.ABOVE, 20f, Often.HOURLY); look(); assertEquals(listOf(1, 13, 25), told(Field.GUST, *DoubleArray(30) { 21.0 + it % 7 })) }
    @Test fun theHourCountsFromTheLastTold() { put(Field.GUST, 5.0); rule("gust", Kind.ABOVE, 20f, Often.HOURLY); look(); assertEquals(listOf(1, 14), told(Field.GUST, *DoubleArray(20) { if (it in listOf(0, 5, 13, 19)) 25.0 else 8.0 })) }
    @Test fun onceStaysOnce() { put(Field.GUST, 5.0); rule("gust", Kind.ABOVE, 20f, Often.ONCE); look(); assertEquals(listOf(1), told(Field.GUST, *DoubleArray(30) { if (it % 4 == 0) 25.0 else 8.0 })) }
    /** With the app closed the phone looks every 15 minutes: one notification that names them all. */
    @Test fun severalSinceTheLastLookAreAllNamed() { put(Field.GUST, 5.0); rule("gust", Kind.ABOVE, 30f, Often.EACH); look(); put(Field.GUST, 34.0); put(Field.GUST, 41.0); put(Field.GUST, 36.0); val n = look().single()
        assertTrue(n.title.startsWith("Wind gust: 36") && n.title.endsWith(", and 2 more"), n.title); assertTrue(n.text.indexOf("36") < n.text.indexOf("41") && n.text.indexOf("41") < n.text.indexOf("34"), n.text); assertEquals(last, n.t); assertTrue(look().isEmpty()) }
    @Test fun oldOnesAreLeftOut() { put(Field.GUST, 5.0); rule("gust", Kind.ABOVE, 30f, Often.EACH); look(); put(Field.GUST, 47.0); repeat(36) { put(Field.GUST, 4.0) }; put(Field.GUST, 33.0); val n = look().single(); assertFalse("47" in n.title + n.text, n.text) }
    /** A day's rain stays past its limit until midnight. */
    @Test fun aTotalIsToldOnce() { put(Field.RDAY, 0.0); rule("rday", Kind.ABOVE, 1f, Often.EACH); look(); assertEquals(listOf(2), told(Field.RDAY, 0.8, 1.1, 1.2, 1.2)) }
    @Test fun theChoiceIsKeptAndOldAlertsAreOnce() { rule("gust", Kind.ABOVE, 30f, Often.EACH); rule("temp", Kind.BELOW, 32f, Often.ONCE); Watch.load(db); assertEquals(listOf(Often.EACH, Often.ONCE), Watch.rules.map { it.often })
        Settings.set(db, "own_alerts", "3|gust|ABOVE|50.0|1;4|gust|ABOVE|20.0|1|HOURLY;5|gust|ABOVE|20.0|1|LATER"); Watch.load(db); assertEquals(listOf(Often.ONCE, Often.HOURLY, Often.ONCE), Watch.rules.map { it.often }) }
}
