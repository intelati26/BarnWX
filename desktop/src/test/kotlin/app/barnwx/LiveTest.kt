package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.sql.DriverManager
import java.time.Instant
import kotlin.test.*

/** Catching up with a made-up station on a made-up server. */
class LiveTest {
    private val now = 1_798_000_200L
    private val asked = ArrayList<Long>(); private val sizes = ArrayList<Int>(); private var down = false; private var until = Long.MAX_VALUE
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/v1/devices") { x -> val end = Regex("endDate=(\\d+)").find(x.requestURI.query)?.groupValues?.get(1)?.toLong()?.div(1000)
            val text = if (end == null) "[]" else { asked += end; val most = Regex("limit=(\\d+)").find(x.requestURI.query)!!.groupValues[1].toInt(); sizes += most; val top = end / 300 * 300; (0 until most).map { top - it * 300 }.filter { it <= until }.joinToString(",", "[", "]") { "{\"dateutc\":${it}000,\"tempf\":50.5,\"date\":\"${Instant.ofEpochSecond(it)}\"}" } }
            val b = text.toByteArray(); if (down) x.sendResponseHeaders(500, -1) else { x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b) }; x.close() }
        start() }
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "l.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:${f.path}")) }) }
        .also { it.put("meta", "REPLACE", "k" to "ambient_server", "v" to "http://127.0.0.1:${server.address.port}"); Settings.set(it, "ambient_station_key", "00:00") }
    @AfterTest fun end() = server.stop(0)
    private fun store(from: Long, to: Long) = Store.add(db, (from / 300 * 300..to step 300).map { t -> t to arrayOfNulls<Long>(Field.entries.size).also { it[Field.TEMP.ordinal] = 505 } })
    private fun newest() = db.query("SELECT MAX(t) FROM obs") { it.next(); it.getLong(0) }
    private fun widest() = db.query("SELECT t FROM obs ORDER BY t") { c -> var last = 0L; var most = 0L; while (c.next()) { val t = c.getLong(0); if (last > 0) most = maxOf(most, t - last); last = t }; most }

    @Test fun theNewestHoursComeFirstAndTheRestBehindIt() = runBlocking { store(now - 42 * 86400, now - 40 * 86400); assertEquals(72, Live.refresh(db, now))
        assertEquals(listOf(now), asked); assertTrue(now - newest() < 300); assertTrue(widest() > 38 * 86400)
        assertTrue(Live.fill(db)); assertTrue(Live.left in 37..39)
        // stopped and started again a little later: today first, then on where it was
        assertEquals(1, Live.refresh(db, now + 300)); assertEquals(listOf(72, 288, 12), sizes); while (Live.fill(db)) { }
        assertEquals(300, widest()); assertEquals(0, Live.left); assertTrue(asked.size <= 43, "${asked.size} requests"); assertTrue(asked.drop(3).zipWithNext().all { (a, b) -> b < a }) }
    @Test fun aShortPauseIsOneRequest() = runBlocking { store(now - 86400, now - 3 * 3600); assertEquals(36, Live.refresh(db, now)); assertFalse(Live.fill(db)); assertEquals(300, widest()); assertEquals(1, asked.size) }
    @Test fun aNightAwayIsTwo() = runBlocking { store(now - 86400, now - 10 * 3600); Live.refresh(db, now); while (Live.fill(db)) { }; assertEquals(300, widest()); assertEquals(listOf(72, 288), sizes) }
    @Test fun aLostConnectionForgetsNothing() = runBlocking { store(now - 6 * 86400, now - 5 * 86400); down = true; assertFails { Live.refresh(db, now) }; down = false
        Live.refresh(db, now + 600); down = true; assertFails { Live.fill(db) }; down = false; while (Live.fill(db)) { }; assertEquals(300, widest()) }
    @Test fun daysFromABackupAreNotAskedForAgain() = runBlocking { store(now - 31 * 86400, now - 30 * 86400); Live.refresh(db, now); store(now - 30 * 86400, now - 5 * 86400); while (Live.fill(db)) { }; assertEquals(300, widest()); assertTrue(asked.size < 9, "${asked.size}") }
    @Test fun aStationThatIsOffIsNotAskedAboutOverAndOver() = runBlocking { until = now - 20 * 86400; store(until - 86400, until); Live.refresh(db, now); while (Live.fill(db)) { }; val n = asked.size; Live.refresh(db, now + 300); while (Live.fill(db)) { }; assertEquals(n + 1, asked.size) }
    @Test fun anEmptyAppGetsAWeek() = runBlocking { Live.refresh(db, now); while (Live.fill(db)) { }; assertEquals(300, widest()); assertTrue(asked.size in 7..9, "${asked.size}") }
    @Test fun gapsJoinAndShrink() { assertEquals(listOf(1L to 9L), Gaps.merge(listOf(5L to 9L, 1L to 5L, 2L to 3L))); assertEquals(listOf(1L to 4L, 6L to 9L), Gaps.without(listOf(1L to 9L), 4, 6)); assertEquals(emptyList(), Gaps.without(listOf(4L to 6L), 1, 9)) }
}
