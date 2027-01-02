package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.sql.DriverManager
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Collections
import kotlin.math.abs
import kotlin.test.*

/** The station against nearby ones over weeks, all made up. The expected numbers of the first two tests were worked out by pair_matrix.py and station_compare.py themselves (hourly means) from the same readings. */
class AroundTest {
    private val t0 = 1_790_000_400L / 3600 * 3600
    private fun readings(t: LongArray, temp: FloatArray) = Readings(t.first(), t.last() + 1, t, Array(Field.entries.size) { f -> if (Field.entries[f] == Field.TEMP) temp else FloatArray(t.size) { Float.NaN } })
    private val mine by lazy { val own = (0 until 45 * 288).filter { it !in 2000 until 2100 }; Around.hourly(readings(LongArray(own.size) { t0 + own[it] * 300L }, FloatArray(own.size) { k -> val i = own[k].toLong(); (400 + abs(i % 288 - 144) * 2 + i * i * 3 % 37) / 10f })) }
    private fun station(b: Int, k: Int, q: Int, m: Int) = (0L until 45 * 24).associate { h -> t0 + h * 3600 to floatArrayOf((b + abs(h % 24 - 12) * k + h * h * q % m) / 10f, Float.NaN) }
    private val a = station(410, 21, 7, 41); private val b = station(395, 19, 5, 31); private val c = station(470, 15, 11, 29)
    private fun near(want: Double, got: Float) = assertEquals(want, got.toDouble(), 0.0005)

    @Test fun theNumbersAreThoseOfTheScript() { val f = fit(Around.pair(mine, a)); assertEquals(1072, f.n)
        for ((want, got) in listOf(0.597656 to f.bias, 1.520449 to f.typical, 1.869141 to f.rmse, -2.875154 to f.lo, 4.070466 to f.hi, 0.980881 to f.r, 1.122826 to f.slope)) near(want, got) }
    @Test fun eachStandsAgainstTheMiddleOfTheOthers() { val s = Around.stands(mine, mapOf("A" to a, "B" to b, "C" to c)); assertEquals(listOf(null, "A", "B", "C"), s.map { it.id }); assertEquals(listOf(1072, 1080, 1080, 1080), s.map { it.n })
        for ((x, want) in s.zip(listOf(listOf(0.93497, 1.394642, -0.256015), listOf(0.264213, -0.688396, 0.527253), listOf(-3.956644, -4.157058, -3.778457), listOf(2.259576, 2.753622, 2.291019)))) { near(want[0], x.all); near(want[1], x.night); near(want[2], x.afternoon) } }
    @Test fun withOneOtherThereIsNoMiddle() { assertTrue(Around.stands(mine, mapOf("A" to a)).all { it.all.isNaN() }) }
    @Test fun anHourNeedsReadingsInBothHalves() { val r = readings(longArrayOf(t0, t0 + 1500, t0 + 3600, t0 + 5400, t0 + 7200, t0 + 9000), floatArrayOf(50f, 50f, 50f, 52f, 50f, Float.NaN)); assertEquals(mapOf(t0 + 3600 to 51f), Around.hourly(r).mapValues { it.value.temp }) }
    @Test fun theStampIsTheEndOfTheHour() { val o = Json.parseToJsonElement("""{"observations":[{"epoch":${t0 + 3599},"qcStatus":1,"imperial":{"tempAvg":50.5,"dewptAvg":null}},{"epoch":${t0 + 7140},"qcStatus":0,"imperial":{"tempAvg":150}},{"epoch":${t0 + 10740},"qcStatus":-1,"imperial":{"tempAvg":null}}]}""").jsonObject
        val h = Neighbors.hours(o); assertEquals(setOf(t0), h.keys); assertEquals(50.5f, h.getValue(t0)[0]); assertTrue(h.getValue(t0)[1].isNaN()) }
    @Test fun noDayIsAskedForTwiceOrLeftOut() { val d = LocalDate.of(2026, 6, 30); var h: Around.Held? = null; val seen = ArrayList<LocalDate>()
        fun ask(from: LocalDate, to: LocalDate) = Around.missing(h, from, to).also { l -> l.forEach { p -> assertTrue(p.first.until(p.second, java.time.temporal.ChronoUnit.DAYS) < 31); var x = p.first; while (x <= p.second) { seen += x; x = x.plusDays(1) }; h = Around.joined(h, p, emptyMap()) } }.size
        assertEquals(1, ask(d.minusDays(29), d)); assertEquals(0, ask(d.minusDays(29), d)); assertEquals(3, ask(d.minusDays(119), d)); assertEquals(3, ask(d.minusDays(119), d.plusDays(65))); assertEquals(0, ask(d.minusDays(29), d))
        assertEquals(seen.size, seen.toSet().size); assertEquals(120 + 65, seen.size) }

    /** A made-up Weather Underground, asked through the app's own way. */
    @Test fun fetchedByTheMonthAndKept() = runBlocking {
        val today = LocalDate.of(2026, 12, 20); val asked = Collections.synchronizedList(ArrayList<String>()); var left = 100
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> val q = x.requestURI.query; asked += x.requestURI.path + "?" + q
            fun at(k: String) = LocalDate.parse(Regex("$k=(\\d+)").find(q)!!.groupValues[1], DateTimeFormatter.BASIC_ISO_DATE)
            if (left-- <= 0) x.sendResponseHeaders(429, -1) else { val text = (at("startDate").atStartOfDay(zone).toEpochSecond() until at("endDate").plusDays(1).atStartOfDay(zone).toEpochSecond() step 3600).joinToString(",", """{"observations":[""", "]}") { """{"epoch":${it + 3540},"qcStatus":1,"imperial":{"tempAvg":${if ("KXX1" in q) 48 else 51},"dewptAvg":40}}""" }.toByteArray()
                x.sendResponseHeaders(200, text.size.toLong()); x.responseBody.write(text) }; x.close() }; start() }
        val dir = Files.createTempDirectory("barnwx").toFile(); val db = Db(object : Place { override val db = File(dir, "g.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) })
        val was = Around.pause
        try { db.sql.put("meta", "REPLACE", "k" to "neighbors_server", "v" to "http://127.0.0.1:${server.address.port}"); Neighbors.setKey(db.sql, "secret1"); Around.pause = 0
            val first = today.minusDays(200).atStartOfDay(zone).toEpochSecond(); Store.add(db.sql, (first until today.atStartOfDay(zone).toEpochSecond() + 40_000 step 1800).map { t -> t to arrayOfNulls<Long>(Field.entries.size).also { it[Field.TEMP.ordinal] = 500; it[Field.DEW.ordinal] = 410 } })
            Around.days = 30; Around.fetch(db, today); assertEquals(0, asked.size)          // nothing picked, nothing asked
            listOf("KXX1", "KXX2").forEach { Neighbors.pick(db.sql, Neighbor(it, "Roof $it", 1f, 0f, true)) }
            Around.fetch(db, today); assertEquals("", Around.said); assertEquals(2, asked.size); assertTrue("startDate=20261120&endDate=20261219" in asked[0], asked[0])
            val p = Around.pair(Around.shown!!.mine, Around.shown!!.theirs.getValue("KXX1")); assertEquals(30 * 24, p.size); assertTrue(p.all { it.gap == 2f && it.dew == 1f }); assertEquals(listOf(0.5f, -2.5f, 2f), Around.stands(Around.shown!!.mine, Around.shown!!.theirs).map { it.all })
            Around.fetch(db, today); assertEquals(2, asked.size)
            // a year, of which the user has 200 days: 170 more, in six parts for each
            Around.days = 365; Around.fetch(db, today); assertEquals(2 + 12, asked.size); assertEquals(200 * 24 + 1, Around.shown!!.theirs.getValue("KXX2").size, "one more for the clocks set back in November")
            // the next day asks for that day alone, and a refusal leaves what was there
            left = 1; Around.fetch(db, today.plusDays(1)); assertEquals(16, asked.size); assertTrue("startDate=20261220&endDate=20261220" in asked[14]); assertEquals("Not all fetched: Weather Underground allows no more requests for now", Around.said); assertTrue(Around.shown!!.theirs.getValue("KXX2").size > 199 * 24)
            left = 9; Around.fetch(db, today.plusDays(1)); assertEquals(17, asked.size); assertEquals("", Around.said)
            assertTrue(Settings.forBackup(db.sql).none { "KXX" in it.second }); Neighbors.removeKey(db.sql); assertNull(Around.shown)
        } finally { Neighbors.removeKey(db.sql); Around.pause = was; Around.days = 30; server.stop(0) } }
}
