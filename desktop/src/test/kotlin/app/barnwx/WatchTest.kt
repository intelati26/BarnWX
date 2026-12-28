package app.barnwx

import app.barnwx.Sense.Kind
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.*

/** The user's own alerts, with made-up readings every 5 minutes. */
class WatchTest {
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "w.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
    private val t0 = 1_782_000_000L
    private var last = t0
    private val seen = HashSet<Field>()
    /** One reading 5 minutes after the last. */
    private fun put(vararg v: Pair<Field, Double>) { last += 300; seen += v.map { it.first }; Store.add(db, listOf(last to arrayOfNulls<Long>(Field.entries.size).also { r -> v.forEach { (f, x) -> r[f.ordinal] = Math.round(x * f.scale) } })) }
    private fun temp(vararg v: Double) = v.forEach { put(Field.TEMP to it) }
    private fun look(now: Long = last + 60, low: List<String> = emptyList()) = Watch.check(db, Sense.all(seen), last, now) { low }
    private fun rule(sense: String, kind: Kind, limit: Float = 0f, hours: Int = 1) = Watch.put(db, Watch.Rule(0, sense, kind, limit, hours))
    @AfterTest fun back() { Units.groups.forEach { it.set(db, it.all[0]) }; Watch.rules.toList().forEach { Watch.remove(db, it.id) } }

    @Test fun aLimitIsToldOnceAndAgainAfterAnHourOff() {
        temp(40.0); rule("temp", Kind.BELOW, 32f); assertTrue(look().isEmpty()); temp(33.0, 31.5); val n = look().single(); assertEquals("Temperature: 31.5\u00B0", n.title); assertEquals(last, n.t); assertTrue("at most 32\u00B0" in n.text)
        temp(31.0); assertTrue(look().isEmpty()); temp(33.0, 31.0); assertTrue(look().isEmpty(), "back within the hour"); repeat(13) { temp(35.0) }; assertTrue(look().isEmpty()); assertFalse(Watch.states.values.single().on); temp(32.0); assertEquals(1, look().size) }
    @Test fun whatIsTrueAlreadyIsNoNews() { temp(20.0); rule("temp", Kind.BELOW, 32f); assertTrue(look().isEmpty()); assertTrue(Watch.states.values.single().on); temp(19.0); assertTrue(look().isEmpty()) }
    @Test fun aGustBetweenTwoLooksCounts() { put(Field.GUST to 5.0); rule("gust", Kind.ABOVE, 40f); look(); put(Field.GUST to 44.0); put(Field.GUST to 6.0); put(Field.GUST to 5.0); val n = look().single(); assertTrue(n.title.startsWith("Wind gust: 44")); assertEquals(last - 600, n.t) }
    @Test fun aFallWithinHoursHasItsEnds() {
        temp(70.0); rule("temp", Kind.FALL, 20f, 1); rule("temp", Kind.RISE, 20f, 1); look(); for (k in 1..24) temp(70.0 - k); assertTrue(look().isEmpty(), "a degree every 5 minutes is 12 in an hour"); temp(40.0); assertTrue(look().isEmpty(), "17 in an hour"); temp(36.0); val n = look().single()
        assertEquals("Temperature fell ${Show.GAP(20f, 1)}", n.title); assertTrue(n.text.startsWith("From 56"), n.text) }
    /** Every ping of a rule of 30 degrees over some days of 5-minute readings, looked at after each: whole hours since the start. */
    private fun pings(kind: Kind, days: Int, f: (Double) -> Double): List<Pair<Int, String>> { temp(f(0.0)); rule("temp", kind, 30f, 24); look(); val a = last; return (1..days * 288).flatMap { k -> temp(f(k / 288.0)); look().map { ((last - a) / 3600).toInt() to it.title } } }
    @Test fun aChangeEitherWayIsOneAlert() { val p = pings(Kind.CHANGE, 5) { d -> if (d < 1) 70.0 else if (d < 1.25) 70 - 160 * (d - 1) else if (d < 3) 30.0 else 70.0 }; assertEquals(listOf(28, 72), p.map { it.first }); assertTrue("fell 30" in p[0].second && "rose 40" in p[1].second, p.toString()) }
    @Test fun aDailySwingIsNoDifferenceFromYesterday() { assertTrue(pings(Kind.DAY, 4) { d -> 60 + 17 * kotlin.math.sin(2 * Math.PI * d) }.isEmpty()) }
    @Test fun aFrontDiffersFromYesterday() { val p = pings(Kind.DAY, 5) { d -> (if (d < 2.5) 60 else 25) + 17 * kotlin.math.sin(2 * Math.PI * d) }; assertEquals(listOf(60), p.map { it.first }); assertEquals("Temperature ${Show.GAP(35f, 1)} lower than a day earlier", p[0].second) }
    @Test fun withoutYesterdayThereIsNoDifference() { temp(70.0); rule("temp", Kind.DAY, 30f); look(); last += 80000; temp(20.0); assertTrue(look().isEmpty()) }
    @Test fun oldNewsIsNotTold() { temp(40.0); rule("temp", Kind.BELOW, 32f); look(); temp(30.0); repeat(12) { temp(50.0) }; assertTrue(look(last + 4 * 3600).isEmpty()) }
    @Test fun silenceNeedsALookThatWorked() {
        temp(40.0); rule("silent", Kind.ABOVE, 0f, 2); look(); assertTrue(look(last + 9000).isEmpty(), "offline since"); db.put("meta", "REPLACE", "k" to Watch.LOOKED, "v" to "${last + 9000}"); assertEquals("No readings from your station", look(last + 9000).single().title); assertTrue(look(last + 9300).isEmpty()); temp(40.0); look(); assertFalse(Watch.states.values.single().on) }
    @Test fun batteriesAndLeaks() {
        put(Field.LEAK[1] to 0.0); rule("battery", Kind.ABOVE); rule("leak2", Kind.ABOVE); assertTrue(look().isEmpty()); put(Field.LEAK[1] to 1.0); assertEquals(setOf("Low battery", "Leak 2: leak"), look(low = listOf("outdoor")).map { it.title }.toSet())
        put(Field.LEAK[1] to 2.0); assertTrue(look().isEmpty()) }
    @Test fun strikesEndWithSilence() {
        fun strike(d: Double, ago: Long) = put(Field.LDIST to d, Field.LTIME to (last + 300 - ago).toDouble(), Field.LDAY to 3.0)
        strike(20.0, 60); rule("ldist", Kind.BELOW, 6f); look(); strike(4.0, 60); assertEquals(1, look().size); repeat(20) { strike(4.0, 7200) }; assertTrue(look().isEmpty()); assertFalse(Watch.states.values.single().on); strike(3.0, 60); assertEquals(1, look().size) }
    @Test fun rulesAreKeptAndTheirNumbersNotUsedAgain() {
        temp(40.0); rule("temp", Kind.BELOW, 32f); rule("rh", Kind.ABOVE, 90f); look(); Watch.load(db); assertEquals(listOf("temp", "rh"), Watch.rules.map { it.sense }); val r = Watch.rules[0]; Watch.put(db, Watch.Rule(r.id, "temp", Kind.BELOW, 28f, 1)); assertEquals(28f, Watch.rules[0].limit); assertNull(Watch.states[r.id])
        Settings.set(db, "own_alerts", "x;1|temp|NONE|3|1;2|temp|ABOVE|NaN|1;3|temp|ABOVE|50|1"); Watch.load(db); assertEquals(listOf(3), Watch.rules.map { it.id }) }
    @Test fun everySensorCanBeWatched() {
        val all = Sense.all(Field.entries.toSet()); assertEquals(all.size, all.map { it.key }.toSet().size); assertEquals(all.size, all.map { it.name }.toSet().size, all.groupBy { it.name }.filter { it.value.size > 1 }.keys.toString())
        val had = all.mapNotNull { it.field }.toSet(); val left = Field.entries - had - Field.TURNS.toSet() - setOf(Field.FEELS, Field.RLAST, Field.LTIME, Field.RTOTAL, Field.RYEAR, Field.WIND2, Field.WIND10); assertTrue(left.all { it.col.startsWith("b") }, left.toString())
        for (s in all) for (u in 0..1) { Units.groups.forEach { it.set(db, it.all[u]) }; if (s.words == null) { val a = s.round(s.show.back(20f)); assertTrue(s.round(a, 1) > a, s.name); assertTrue(s.round(0f, -1, true) > 0, s.name) } } }
}
