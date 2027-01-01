package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.*
import java.net.InetSocketAddress
import java.nio.file.Files
import java.sql.DriverManager
import java.time.LocalDate
import kotlin.test.*

/** The download of older readings remembers where the record begins. A made-up station with readings every 5 minutes since [first], but for an outage. */
class StartTest {
    private val now = 1_798_000_200L; private val first = now - 40 * 86400; private val out = now - 30 * 86400..now - 20 * 86400
    private var begin = first; private val asked = ArrayList<Long>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/v1/devices") { x -> val end = Regex("endDate=(\\d+)").find(x.requestURI.query)!!.groupValues[1].toLong() / 1000; asked += end; val top = end / 300 * 300
            val b = (0 until 288).map { top - it * 300L }.filter { it in begin..now && it !in out }.joinToString(",", "[", "]") { "{\"dateutc\":${it}000,\"tempf\":50.5}" }.toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b); x.close() }
        start() }
    private fun open() = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "h.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:${f.path}")) }) }
        .also { it.put("meta", "REPLACE", "k" to "ambient_server", "v" to "http://127.0.0.1:${server.address.port}"); Settings.set(it, "ambient_station_key", "00:00") }
    private val db = open()
    @AfterTest fun end() = server.stop(0)
    private fun oldest(d: Sql = db) = d.query("SELECT MIN(t) FROM obs") { it.next(); it.getLong(0) }
    private suspend fun all(back: LocalDate? = null, d: Sql = db): String { asked.clear(); return Live.history(d, back, now) { } }

    @Test fun theStartIsFoundOnceAndNotLookedForAgain() = runBlocking { assertNull(Live.end(db)); val said = all(); assertTrue("nothing before" in said, said); assertEquals(oldest(), Live.end(db)); assertTrue(oldest() - first < 300)
        assertTrue(asked.any { it < first - 300 * 86400 }, "it looks a year past the silence the first time"); val was = asked.size
        val again = all(); assertTrue(asked.none { it < first - 86400 }, "$asked"); assertTrue(asked.size < was - 30, "${asked.size} of $was"); assertTrue(again.startsWith("Done: 0 readings added"), again); assertEquals(oldest(), Live.end(db)) }
    @Test fun missingDaysAreStillLookedFor() = runBlocking { all(); db.exec("DELETE FROM obs WHERE t > ${now - 10 * 86400} AND t < ${now - 7 * 86400}"); assertTrue(all().startsWith("Done: 8"), "three days of 288"); assertEquals(0, db.query("SELECT COUNT(*) FROM obs WHERE t > ${now - 10 * 86400} AND t < ${now - 7 * 86400}") { it.next(); it.getInt(0) } - 863) }
    @Test fun aTimeBeforeTheStartCanStillBeAskedFor() = runBlocking { all(); begin = now - 60 * 86400; all(Daily.dayOf(now - 55 * 86400, zone)); assertTrue(oldest() < now - 54 * 86400); assertEquals(oldest(), Live.end(db)) }
    @Test fun aDownloadToADayDoesNotClaimTheStart() = runBlocking { all(Daily.dayOf(now - 15 * 86400, zone)); assertNull(Live.end(db)); assertTrue(all().contains("nothing before")) }
    @Test fun aBackupTakesItAlong() = runBlocking { all(); val file = ByteArrayOutputStream().also { Store.export(db, it) }.toByteArray(); val other = open(); assertNull(Live.end(other)); Store.import(other, file.inputStream()); assertEquals(Live.end(db), Live.end(other))
        all(d = other); assertTrue(asked.none { it < first - 86400 }) }
    @Test fun itIsForgottenWithTheOldReadings() = runBlocking { all(); db.exec("DELETE FROM obs WHERE t < ${now - 5 * 86400}"); assertNull(Live.end(db)); all(); assertTrue(oldest() - first < 300); assertNotNull(Live.end(db)); Unit }
    @Test fun anAirportRemembersToo() = runBlocking { val d = open(); val s = Airport.Site("XYZ", "Made Up", 40.0, -100.0, true, Daily.dayOf(now - 90 * 86400, zone)); var n = 0
        val iem = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> n++; val q = x.requestURI.query; fun at(k: String) = java.time.Instant.parse(Regex("$k=([^&]+)").find(q)!!.groupValues[1]).epochSecond          // its record begins 30 days after the day it names
            val b = (listOf("station,valid,tmpf,dwpf,relh,drct,sknt,gust,mslp,alti,p01i") + (at("sts") / 3600 * 3600 + 3180 until at("ets") step 3600).filter { it in now - 60 * 86400..now }.map { "XYZ,${java.time.LocalDateTime.ofEpochSecond(it, 0, java.time.ZoneOffset.UTC).toString().replace('T', ' ').take(16)},50.00,41.00,71.00,180.00,10.00,,,30.00,0.01" }).joinToString("\n").toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b); x.close() }; start() }
        try { d.put("meta", "REPLACE", "k" to "airport_server", "v" to "http://127.0.0.1:${iem.address.port}"); Airport.choose(d, s); Live.refresh(d, now); Airport.history(d, s, oldest(d), null, { }, { it() }) { }; assertEquals(oldest(d), Live.end(d)); val was = n
            Airport.history(d, s, oldest(d), null, { }, { it() }) { }; assertEquals(was, n) } finally { iem.stop(0) } }
}
