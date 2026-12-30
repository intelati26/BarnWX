package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.sql.DriverManager
import java.time.*
import kotlin.test.*

/** The front card with the user's temperature beside other places, all made up. The airport reports 48 at each full hour, the nearby station 52 and then 53. */
class BesideTest {
    private val hour = System.currentTimeMillis() / 1000 / 3600 * 3600; private val end = hour + 1500
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x -> val q = x.requestURI.query.orEmpty()
            val text = if (x.requestURI.path.endsWith("asos.py")) { fun at(k: String) = Instant.parse(Regex("$k=([^&]+)").find(q)!!.groupValues[1]).epochSecond
                    (listOf("station,valid,tmpf,dwpf,relh,drct,sknt,gust,mslp,alti,p01i") + (at("sts") / 3600 * 3600..minOf(at("ets"), hour) step 3600).map { "XYZ,${LocalDateTime.ofEpochSecond(it, 0, ZoneOffset.UTC).toString().replace('T', ' ').take(16)},48.00,41.00,71.00,180.00,10.00,,1013.00,30.00," }).joinToString("\n") }
                else """{"observations":[{"epoch":${end - 600},"qcStatus":1,"imperial":{"tempAvg":52}},{"epoch":$end,"qcStatus":1,"imperial":{"tempAvg":53}}]}"""
            val b = text.toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b); x.close() }
        start() }
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "b.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
        .also { for (k in listOf("neighbors_server", "airport_server")) it.put("meta", "REPLACE", "k" to k, "v" to "http://127.0.0.1:${server.address.port}"); Elsewhere.load(it); Neighbors.load(it) }
    private val site = Airport.Site("XYZ", "Made Up", 40.0, -100.0, true, LocalDate.of(2000, 1, 1)); private val seen = setOf(Field.TEMP)
    @AfterTest fun close() { Elsewhere.choose(db, null); Neighbors.removeKey(db); server.stop(0) }
    /** 50 degrees through the day, and 60 after the last full hour. */
    private fun mine(): Readings { val n = 288; val t = LongArray(n) { end - (n - 1 - it) * 300L }; return Readings(end - 86400 + 1, end + 1, t, Array(Field.entries.size) { f -> FloatArray(n) { if (Field.entries[f] != Field.TEMP) Float.NaN else if (t[it] > hour) 60f else 50f } }) }

    @Test fun noPlaceNoCard() { assertFalse(compared(seen)); assertTrue(beside(mine()).isEmpty()); Elsewhere.choose(db, site); assertTrue(compared(seen)); assertFalse(compared(setOf(Field.TIN))) }
    @Test fun anAirportIsHeldAgainstTheReadingOfItsOwnTime() = runBlocking { Elsewhere.choose(db, site); val r = mine(); Elsewhere.fetch(db, r.from, r.to, end); val p = beside(r).single()
        assertEquals("Made Up", p.name); assertEquals(hour, p.t); assertEquals(48f, p.temp); assertEquals(2f, p.apart); assertTrue(p.mean!! in 2.05f..2.3f, "${p.mean}") }
    @Test fun aNearbyStationIsHeldAgainstTheNewest() = runBlocking { Neighbors.setKey(db, "secret1"); Neighbors.pick(db, Neighbor("KXX2", "Creek", 1f, 1f, true)); Neighbors.graphs(db); Elsewhere.choose(db, site); val all = beside(mine())
        assertEquals(listOf("Creek", "Made Up"), all.map { it.name }); assertEquals(53f, all[0].temp); assertEquals(7f, all[0].apart); assertNull(all[0].mean, "three values are no average") }
    @Test fun withoutReportsNothingIsClaimed() { Elsewhere.choose(db, site); val p = beside(mine()).single(); assertTrue(p.temp.isNaN() && p.apart.isNaN()); assertNull(p.mean); assertEquals(0L, p.t) }
    @Test fun theCardKeepsItsPlaceAndSizes() { assertEquals(listOf(3, 4), Cards.sizes(Cards.OTHERS).map { it.first }); assertEquals(listOf(Cards.GRAPH, Cards.OTHERS, "wind"), Cards.order(listOf(Cards.One(Cards.GRAPH, 3), Cards.One("wind", 1)), listOf(Cards.GRAPH, Cards.OTHERS, "wind")).map { it.key }) }
}
