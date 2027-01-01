package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.sql.DriverManager
import java.time.*
import kotlin.test.*

/** The five-minute wind and pressure of a large airport beside the user's station. The made-up airport reports at 55 minutes past, with 10 knots; between those, every five minutes, with 20. */
class FastTest {
    private val now = 1_785_600_000L          // on an hour
    private val asked = ArrayList<Pair<Long, Long>>(); private var hourly = 0; private var down = false; private var large = true
    private fun stamp(t: Long) = LocalDateTime.ofEpochSecond(t, 0, ZoneOffset.UTC).toString().replace('T', ' ').take(16)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val q = x.requestURI.rawQuery.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }; val a = Instant.parse(q["sts"]).epochSecond; val b = minOf(now + 7200, Instant.parse(q["ets"]).epochSecond)
            val five = q["report_type"] == "1"; if (five) asked += a to b else hourly++
            val rows = if (five) (if (large) (a / 300 * 300 until b step 300).filter { it >= a }.map { "XYZ,${stamp(it)},86.00,80.60,80.00,180.00,20.00,,,29.50" } else emptyList()) else (a / 3600 * 3600 + 3300 until b step 3600).filter { it >= a }.map { "XYZ,${stamp(it)},50.00,41.00,71.00,180.00,10.00,,,30.00" }
            val text = (listOf("station,valid,tmpf,dwpf,relh,drct,sknt,gust,mslp,alti") + rows).joinToString("\n").toByteArray()
            if (five && down) x.sendResponseHeaders(429, -1) else x.sendResponseHeaders(200, text.size.toLong()); x.responseBody.use { if (!(five && down)) it.write(text) } }
        start() }
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "f.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
        .also { it.put("meta", "REPLACE", "k" to "airport_server", "v" to "http://127.0.0.1:${server.address.port}"); Elsewhere.load(it) }
    private fun site(rain: Boolean = true) = Airport.Site("XYZ", "Made Up", 40.0, -100.0, rain, LocalDate.of(2026, 1, 1))
    @AfterTest fun end() { Elsewhere.choose(db, null); server.stop(0) }
    private fun times(f: Field) = Elsewhere.lines[f]!!.first.toList()
    private fun steps(f: Field) = times(f).zipWithNext { a, b -> b - a }.toSet()

    @Test fun windAndPressureComeEveryFiveMinutes() = runBlocking { Elsewhere.choose(db, site()); Elsewhere.fetch(db, now - 86400, now, now, close = true); assertEquals(1, asked.size); assertEquals(1, hourly)
        for (f in listOf(Field.WIND, Field.PRES)) { assertEquals(setOf(300L), steps(f)); assertTrue(times(f).size >= 300) } }
    @Test fun temperatureStaysThatOfTheRegularReports() = runBlocking { Elsewhere.choose(db, site()); Elsewhere.fetch(db, now - 86400, now, now, close = true)
        for (f in listOf(Field.TEMP, Field.DEW, Field.RH)) assertEquals(setOf(3600L), steps(f)); assertEquals(setOf(50f), Elsewhere.lines[Field.TEMP]!!.second.toSet()) }
    @Test fun aRegularReportGoesBeforeOneOfTheSameTime() = runBlocking { Elsewhere.choose(db, site()); Elsewhere.fetch(db, now - 86400, now, now, close = true); val (t, v) = Elsewhere.lines[Field.WIND]!!
        for (i in t.indices) assertEquals(if (t[i] % 3600 == 3300L) 11.5f else 23f, v[i], 0.1f) }
    @Test fun theyAreOnlyAskedForWhenWanted() = runBlocking { Elsewhere.choose(db, site()); Elsewhere.fetch(db, now - 86400, now, now); assertTrue(asked.isEmpty()); assertEquals(setOf(3600L), steps(Field.WIND))
        Elsewhere.fetch(db, now - 86400, now, now, close = true); assertEquals(1, asked.size); assertEquals(1, hourly, "the regular ones were here"); assertEquals(setOf(300L), steps(Field.WIND)) }
    @Test fun historyStaysHourly() = runBlocking { Elsewhere.choose(db, site()); Elsewhere.fetch(db, now - 30 * 86400, now, now, close = true); Elsewhere.fetch(db, now - 9 * 86400, now - 8 * 86400, now, close = true); assertTrue(asked.isEmpty()); assertEquals(setOf(3600L), steps(Field.WIND)) }
    @Test fun onlyWhatCameSinceIsAskedFor() = runBlocking { Elsewhere.choose(db, site()); Elsewhere.fetch(db, now - 86400, now, now, close = true); Elsewhere.fetch(db, now - 86100, now + 300, now + 300, close = true); assertEquals(1, asked.size, "within ten minutes")
        Elsewhere.fetch(db, now - 85000, now + 1400, now + 1400, close = true); assertEquals(2, asked.size); assertTrue(asked[1].second - asked[1].first <= 3 * 3600, "${asked[1]}"); assertEquals(setOf(300L), steps(Field.WIND)) }
    @Test fun withoutThemTheGraphIsAsBefore() = runBlocking { down = true; Elsewhere.choose(db, site()); Elsewhere.fetch(db, now - 86400, now, now, close = true); assertEquals(1, asked.size, "tried once"); assertEquals("", Elsewhere.said); assertEquals(setOf(3600L), steps(Field.WIND))
        down = false; Elsewhere.fetch(db, now - 86400 + 700, now + 700, now + 700, close = true); assertEquals(setOf(300L), steps(Field.WIND)) }
    @Test fun afterAFailureItWaits() = runBlocking { down = true; Elsewhere.choose(db, site()); repeat(3) { Elsewhere.fetch(db, now - 86400 + it * 60, now + it * 60, now + it * 60, close = true) }; assertEquals(1, asked.size) }
    @Test fun aSmallAirportIsAskedOnce() = runBlocking { large = false; Elsewhere.choose(db, site()); Elsewhere.fetch(db, now - 86400, now, now, close = true); Elsewhere.fetch(db, now - 80000, now + 3600, now + 3600, close = true); assertEquals(1, asked.size); assertEquals(setOf(3600L), steps(Field.WIND)) }
    @Test fun elsewhereInTheWorldThereAreNone() = runBlocking { Elsewhere.choose(db, site(rain = false)); Elsewhere.fetch(db, now - 86400, now, now, close = true); assertTrue(asked.isEmpty()); assertEquals("", Elsewhere.said) }
}
