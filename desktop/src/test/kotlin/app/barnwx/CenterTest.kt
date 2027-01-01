package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.sql.DriverManager
import java.time.*
import kotlin.test.*

/** The newest airport reports from the Aviation Weather Center, with IEM behind it. A made-up airport reports at 15, 35 and 55 minutes past, and its rain counts up within the hour. */
class CenterTest {
    private val now = 1_785_600_000L          // on an hour
    private val iem = ArrayList<Pair<Long, Long>>(); private val center = ArrayList<Int>(); private var down = false; private var until = now
    private fun stamp(t: Long) = LocalDateTime.ofEpochSecond(t, 0, ZoneOffset.UTC).toString().replace('T', ' ').take(16)
    private fun report(t: Long, temp: String = "10", rain: String = "0.01", type: String = "METAR", raw: String = "METAR KXYZ AUTO 18010KT A3000 RMK AO2") =
        """{"icaoId":"KXYZ","obsTime":$t,"temp":$temp,"dewp":5,"wdir":180,"wspd":10,"altim":1016,"precip":$rain,"metarType":"$type","rawOb":"$raw"}"""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val q = x.requestURI.rawQuery.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
            val text = if (x.requestURI.path == "/api/data/metar") { val hours = q["hours"]!!.toInt(); center += hours; assertEquals("KXYZ", q["ids"])
                    if (down) null else (now / 3600 * 3600 - hours * 3600 + 900..minOf(now, until) step 1200).joinToString(",", "[", "]") { report(it) } }
                else { val a = Instant.parse(q["sts"]).epochSecond; val b = Instant.parse(q["ets"]).epochSecond; iem += a to b
                    (listOf("station,valid,tmpf,dwpf,relh,drct,sknt,gust,mslp,alti,p01i") + (a / 3600 * 3600 + 3300 until b step 3600).filter { it in a..now }.map { "XYZ,${stamp(it)},50.00,41.00,71.00,180.00,10.00,,,30.00,0.01" }).joinToString("\n") }
            val b = text.orEmpty().toByteArray(); x.sendResponseHeaders(if (text == null) 500 else 200, if (b.isEmpty()) -1 else b.size.toLong()); x.responseBody.use { it.write(b) } }
        start() }
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "c.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
        .also { for (k in listOf("airport_server", "center_server")) it.put("meta", "REPLACE", "k" to k, "v" to "http://127.0.0.1:${server.address.port}"); Elsewhere.load(it) }
    private val site = Airport.Site("XYZ", "Made Up", 40.0, -100.0, true, LocalDate.of(2026, 1, 1))
    @AfterTest fun end() { Elsewhere.choose(db, null); server.stop(0) }
    private fun apart() = db.query("SELECT t FROM obs ORDER BY t") { c -> val d = HashSet<Long>(); var last = 0L; while (c.next()) { val t = c.getLong(0); if (last > 0) d += t - last; last = t }; d }
    private fun rain(back: Int) = db.query("SELECT rain FROM daily ORDER BY day DESC LIMIT 1 OFFSET $back") { it.next(); it.getFloat(0) }
    private fun read(vararg reports: String, minute: Int? = null) = Airport.parse(Airport.center(reports.joinToString(",", "[", "]"), "KXYZ", minute), true, ZoneId.of("UTC"))
    private fun Pair<Long, Array<Long?>>.of(f: Field) = second[f.ordinal]?.let { it / f.scale }

    @Test fun aReportReadsAsIemsDoes() { val t = now - 300
        val a = Airport.parse(listOf("station,valid,tmpf,dwpf,relh,drct,sknt,gust,mslp,alti,p01i", "XYZ,${stamp(t)},50.00,41.00,71.20,180.00,10.00,,,30.00,0.01"), true, ZoneId.of("UTC")).single()
        val b = read(report(t)).single(); assertEquals(a.first, b.first); assertEquals(a.second.toList(), b.second.toList()) }
    @Test fun tenthsCelsiusBecomeTheWholeDegreesThatWereMeasured() { fun temp(c: String) = read(report(now, c)).single().of(Field.TEMP)!!
        assertEquals(24f, temp("-4.4")); assertEquals(38f, temp("3.3")); assertEquals(51.8f, temp("11"), 0.01f); assertEquals(35.2f, temp("1.8"), 0.01f); assertNull(read(report(now, "null")).single().of(Field.TEMP)) }
    @Test fun anAirportThatMeasuresTenthsKeepsThem() = assertEquals(listOf(351, 352), read(report(now - 3600, "1.7"), report(now, "1.8")).map { Math.round(it.of(Field.TEMP)!! * 10) })
    @Test fun aTraceIsNoRain() { assertEquals(0f, read(report(now, rain = "0.005")).single().of(Field.RDAY)); assertEquals(0.01f, read(report(now, rain = "0.01")).single().of(Field.RDAY)!!, 0.001f) }
    @Test fun onlyTheHourlyReportCountsForAHome() { val t = now - 300          // its usual time; then one between, a special at nearly the same time, and one two minutes late
        assertEquals(listOf(t, t + 3720), read(report(t), report(t + 1200), report(t + 60, type = "SPECI"), report(t + 3720), minute = 55).map { it.first }); assertEquals(4, read(report(t), report(t + 1200), report(t + 60, type = "SPECI"), report(t + 3720)).size) }
    @Test fun anHourlyReportOnTheHourIsFoundOnBothSidesOfIt() = assertEquals(listOf(now - 120, now + 3660), read(report(now - 120), report(now + 3660), report(now + 1800), minute = 0).map { it.first })
    @Test fun oddAnswersAreRefused() { assertFailsWith<java.io.IOException> { Airport.center("<html>", "KXYZ", null) }; assertFailsWith<java.io.IOException> { Airport.center("{}", "KXYZ", null) }; assertEquals(1, Airport.center("[${report(now)}]", "KABC", null).size)
        assertFailsWith<java.io.IOException>("the oldest may be missing") { Airport.center((0..399).joinToString(",", "[", "]") { report(now - it * 1200) }, "KXYZ", null) } }

    @Test fun aHomeAsksIemOnlyForTheFirstMonth() = runBlocking { Airport.choose(db, site); Live.refresh(db, now - 7200); assertEquals(1, iem.size); assertTrue(center.isEmpty())
        assertEquals(2, Live.refresh(db, now)); assertEquals(1, iem.size); assertEquals(1, center.size); assertEquals(setOf(3600L), apart()); assertEquals(0.24f, rain(1), 0.001f) }
    @Test fun aHomeFallsBackToIem() = runBlocking { Airport.choose(db, site); Live.refresh(db, now - 7200)
        down = true; assertEquals(1, Live.refresh(db, now - 3600)); assertEquals(2, iem.size)
        down = false; until = now - 7200; assertEquals(1, Live.refresh(db, now), "the other source has stopped"); assertEquals(3, iem.size); assertEquals(setOf(3600L), apart()) }
    @Test fun aLongerPauseIsIems() = runBlocking { Airport.choose(db, site); Live.refresh(db, now - 10 * 86400); Live.refresh(db, now); assertTrue(center.isEmpty()); assertEquals(setOf(3600L), apart()) }
    @Test fun besideAStationEveryReportIsDrawn() = runBlocking { Elsewhere.choose(db, site); Elsewhere.fetch(db, now - 86400, now, now); assertTrue(iem.isEmpty()); assertEquals(1, center.size)
        val t = Elsewhere.lines[Field.TEMP]!!.first; assertEquals(setOf(1200L), t.toList().zipWithNext { a, b -> b - a }.toSet()); assertTrue(t.size in 72..80, "${t.size}") }
    @Test fun aLongStretchIsAskedForOnce() = runBlocking { Elsewhere.choose(db, site); Elsewhere.fetch(db, now - 30 * 86400, now - 7200, now - 7200); assertEquals(1, iem.size); val first = Elsewhere.lines[Field.TEMP]!!.first.first()
        Elsewhere.fetch(db, now - 30 * 86400 + 7200, now, now); assertEquals(1, iem.size); assertEquals(1, center.size); assertTrue(center[0] <= 6, "${center[0]}")
        val t = Elsewhere.lines[Field.TEMP]!!.first.toList(); assertEquals(first, t.first()); assertTrue(now - t.last() <= 1200); assertTrue(t.zipWithNext { a, b -> b - a }.all { it in 1..3600 }) }
    @Test fun besideAStationIemStepsIn() = runBlocking { down = true; Elsewhere.choose(db, site); Elsewhere.fetch(db, now - 86400, now, now); assertEquals(1, iem.size); assertEquals("", Elsewhere.said); assertTrue(Elsewhere.lines[Field.TEMP]!!.first.size >= 24) }
}
