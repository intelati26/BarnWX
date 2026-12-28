package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.*
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.file.Files
import java.sql.DriverManager
import java.time.*
import kotlin.test.*

/** An airport as home: IEM's lines, rain added up by the day, late reports, older ones, and one station to a database. Every place here is made up. */
class AirportTest {
    private val now = 1_785_600_000L          // on an hour
    private val asked = ArrayList<Pair<Long, Long>>(); private var missing = 0L; private var down = false
    private val head = "station,valid,tmpf,dwpf,relh,drct,sknt,gust,mslp,alti,p01i"
    private fun stamp(t: Long) = LocalDateTime.ofEpochSecond(t, 0, ZoneOffset.UTC).toString().replace('T', ' ').take(16)
    private fun line(t: Long, rain: String = "0.01") = "XYZ,${stamp(t)},50.00,41.00,71.00,180.00,10.00,,1013.00,30.00,$rain"
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val path = x.requestURI.path; val q = x.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val text = when {
                down -> null
                path == "/geojson/network/QQ_ASOS.geojson" -> """{"features":[{"properties":{"sid":"XYZ","sname":"Made Up","online":true,"country":"US","archive_begin":"2026-01-01"},"geometry":{"coordinates":[-100.0,40.0]}},{"properties":{"sid":"OLD","sname":"Closed","online":false,"country":"US"},"geometry":{"coordinates":[-100.0,40.0]}}]}"""
                path == "/api/1/station/XYZ.json" -> """{"data":[{"id":"XYZ","name":"Summary","network":"NWSCLI","country":"US","latitude":40.0,"longitude":-100.0,"archive_begin":null},{"id":"XYZ","name":"Made Up","network":"QQ_ASOS","country":"US","latitude":40.0,"longitude":-100.0,"archive_begin":"2026-01-01T00:00:00Z"}]}"""
                path == "/cgi-bin/request/asos.py" -> { val a = Instant.parse(q["sts"]).epochSecond; val b = Instant.parse(q["ets"]).epochSecond; asked += a to b
                    (listOf(head) + (a / 3600 * 3600 + 3180 until b step 3600).filter { it >= a && it != missing && it <= now }.map { line(it) }).joinToString("\n") }
                else -> null
            }
            val b = text.orEmpty().toByteArray(); x.sendResponseHeaders(if (text != null) 200 else if (down) 500 else 404, if (b.isEmpty()) -1 else b.size.toLong()); x.responseBody.use { it.write(b) }
        }
        start() }
    private fun open() = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "a.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:${f.path}")) }) }
        .also { it.put("meta", "REPLACE", "k" to "airport_server", "v" to "http://127.0.0.1:${server.address.port}") }
    private val db = open()
    private val site = Airport.Site("XYZ", "Made Up", 40.0, -100.0, true, LocalDate.of(2026, 1, 1))
    @AfterTest fun end() = server.stop(0)
    private fun one(q: String) = db.query(q) { it.next(); if (it.isNull(0)) null else it.getLong(0) }
    private fun widest() = db.query("SELECT t FROM obs ORDER BY t") { c -> var last = 0L; var most = 0L; while (c.next()) { val t = c.getLong(0); if (last > 0) most = maxOf(most, t - last); last = t }; most }

    @Test fun aStateGivesItsAirportsAndACodeGivesOne() = runBlocking {
        assertEquals(listOf("XYZ"), Airport.find(db, " qq ").map { it.id }); val s = Airport.find(db, "kxyz").single()
        assertEquals("Made Up", s.name); assertTrue(s.rain); assertEquals(LocalDate.of(2026, 1, 1), s.begin)
        assertFails { Airport.find(db, "LHR") }; assertFails { Airport.find(db, "../x") }; Unit }
    @Test fun linesBecomeReadings() {
        val z = ZoneId.of("UTC"); val d = 1_785_542_400L          // midnight, UTC
        val r = Airport.parse(listOf(head, line(d - 420, "0.20"), line(d + 3180, "0.05"), line(d + 6780, "0.0001"), line(d + 10380, ""), line(d + 13980, "0.10"), "cut,short"), true, z)
        assertEquals(5, r.size); val v = r[0].second
        assertEquals(500, v[Field.TEMP.ordinal]); assertEquals(180, v[Field.DIR.ordinal]!! / Field.DIR.scale.toLong()); assertEquals(11.5f, v[Field.WIND.ordinal]!! / Field.WIND.scale, 0.06f); assertNull(v[Field.GUST.ordinal]); assertEquals(1015.9f, v[Field.PRES.ordinal]!! / Field.PRES.scale, 0.06f)
        assertEquals(listOf(0.20f, 0.05f, 0.05f, 0.05f, 0.15f), r.map { Math.round(it.second[Field.RDAY.ordinal]!! / Field.RDAY.scale * 100) / 100f })
        assertNull(Airport.parse(listOf(head, line(d)), false, z)[0].second[Field.RDAY.ordinal]); assertFails { Airport.parse(listOf("ERROR: no"), true, z) } }
    @Test fun theNewestMonthComesFirst() = runBlocking {
        Airport.choose(db, site); assertTrue(Live.ready(db)); assertFalse(Live.keyed(db)); assertEquals(40.0 to -100.0, Live.position(db))
        val n = Live.refresh(db, now); assertTrue(n in 720..750, "$n"); assertEquals(3600, widest()); assertFalse(Live.fill(db)); assertEquals(0, Live.refresh(db, now)); assertEquals(2, asked.size) }
    @Test fun aLongPauseIsFilledIn() = runBlocking { Airport.choose(db, site); Live.refresh(db, now - 200 * 86400); val before = asked.size
        Live.refresh(db, now); assertTrue(widest() > 160 * 86400); while (Live.fill(db)) { }; assertEquals(3600, widest()); assertEquals(3, asked.size - before) }
    @Test fun aLateReportCorrectsTheRain() = runBlocking { Airport.choose(db, site); missing = now - 2 * 3600 - 420; Live.refresh(db, now); val day = one("SELECT MAX(day) FROM daily"); val had = db.query("SELECT rain FROM daily WHERE day = ?", day!!) { it.next(); it.getFloat(0) }
        assertEquals(7200, widest()); missing = 0; assertEquals(1, Live.refresh(db, now)); assertEquals(3600, widest()); assertEquals(had + 0.01f, db.query("SELECT rain FROM daily WHERE day = ?", day) { it.next(); it.getFloat(0) }, 0.0011f) }
    @Test fun aRainyDayIsAddedUpAndWhole() = runBlocking { Airport.choose(db, site); Live.refresh(db, now)
        val (n, wet) = db.query("SELECT n, wet FROM daily ORDER BY day DESC LIMIT 1 OFFSET 3") { it.next(); it.getInt(0) to it.getInt(1) }; assertEquals(24, n); assertTrue(wet >= 23 * 60, "$wet")
        assertEquals(0.24f, db.query("SELECT rain FROM daily ORDER BY day DESC LIMIT 1 OFFSET 3") { it.next(); it.getFloat(0) }, 0.001f); assertEquals(0, one("SELECT SUM(low_open + high_open) FROM (SELECT * FROM daily ORDER BY day DESC LIMIT 20)")) }
    @Test fun olderOnesGoBackToTheStart() = runBlocking { Airport.choose(db, site); Live.refresh(db, now); var last = ""
        val said = Airport.history(db, site, one("SELECT MIN(t) FROM obs")!!, null, { last = it }, { it() }) { }; assertTrue("nothing before" in said, said); assertEquals(3600, widest())
        assertEquals(LocalDate.of(2026, 1, 1), Daily.dayOf(one("SELECT MIN(t) FROM obs")!!, zone)) }
    @Test fun aLostConnectionForgetsNothing() = runBlocking { Airport.choose(db, site); Live.refresh(db, now - 90 * 86400); down = true; assertFails { Live.refresh(db, now) }; down = false; Live.refresh(db, now); while (Live.fill(db)) { }; assertEquals(3600, widest()) }
    @Test fun stationsAreNotMixed() = runBlocking {
        Airport.choose(db, site); Live.refresh(db, now); val file = ByteArrayOutputStream().also { Store.export(db, it) }.toByteArray()
        assertFails { Airport.choose(db, site) }
        val empty = open(); assertTrue(Store.import(empty, file.inputStream()).new > 700); assertEquals("XYZ", Airport.home(empty)?.id)
        val own = open(); Store.add(own, listOf(now to arrayOfNulls<Long>(Field.entries.size).also { it[Field.TEMP.ordinal] = 505 })); assertFails { Airport.choose(own, site) }
        assertTrue("not mixed" in assertFailsWith<IOException> { Store.import(own, file.inputStream()) }.message!!); assertNull(Airport.home(own))
        val theirs = ByteArrayOutputStream().also { Store.export(own, it) }.toByteArray(); assertFailsWith<IOException> { Store.import(db, theirs.inputStream()) }; assertEquals(0, Store.import(db, file.inputStream()).new) }
}
