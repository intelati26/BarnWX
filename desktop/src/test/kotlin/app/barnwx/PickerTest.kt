package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.sql.DriverManager
import java.time.*
import java.util.Collections
import kotlin.test.*

/** The graphs a user picks, and the user's station beside an airport and nearby stations, all made up. */
class PickerTest {
    private val now = System.currentTimeMillis() / 1000 / 3600 * 3600
    private val asked = Collections.synchronizedList(ArrayList<String>()); private var down = false
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x -> val q = x.requestURI.query.orEmpty(); asked += x.requestURI.path
            val text = if (x.requestURI.path.endsWith("asos.py")) { fun at(k: String) = Instant.parse(Regex("$k=([^&]+)").find(q)!!.groupValues[1]).epochSecond
                    (listOf("station,valid,tmpf,dwpf,relh,drct,sknt,gust,mslp,alti,p01i") + (at("sts") / 3600 * 3600 until at("ets") step 3600).map { "XYZ,${LocalDateTime.ofEpochSecond(it, 0, ZoneOffset.UTC).toString().replace('T', ' ').take(16)},48.00,41.00,71.00,180.00,10.00,,1013.00,30.00," }).joinToString("\n") }
                else """{"observations":[{"epoch":${now - 600},"qcStatus":1,"humidityAvg":55,"imperial":{"tempAvg":52,"dewptAvg":36.5,"windspeedAvg":3.1,"windgustHigh":7.5,"pressureMax":30.02,"pressureMin":29.98}},{"epoch":${now - 300},"qcStatus":0,"humidityAvg":99,"imperial":{"tempAvg":152}},{"epoch":$now,"qcStatus":1,"humidityAvg":57,"imperial":{"tempAvg":53,"dewptAvg":null}}]}"""
            val b = text.toByteArray(); if (down) x.sendResponseHeaders(404, -1) else { x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b) }; x.close() }
        start() }
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "p.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
        .also { for (k in listOf("neighbors_server", "airport_server")) it.put("meta", "REPLACE", "k" to k, "v" to "http://127.0.0.1:${server.address.port}"); GraphPicks.load(it); Elsewhere.load(it) }
    private val site = Airport.Site("XYZ", "Made Up", 40.0, -100.0, true, LocalDate.of(2000, 1, 1))
    private val seen = setOf(Field.TEMP, Field.DEW, Field.RH, Field.WIND, Field.GUST, Field.PRES)
    @AfterTest fun end() { Elsewhere.choose(db, null); Neighbors.removeKey(db); GraphPicks.ids.forEach { GraphPicks.toggle(db, it) }; GraphPicks.only(db, false); server.stop(0) }
    private fun readings(from: Long, to: Long, temp: Float = 50f): Readings { val n = ((to - from) / 300).toInt(); return Readings(from, to, LongArray(n) { from + it * 300L }, Array(Field.entries.size) { f -> FloatArray(n) { if (Field.entries[f] == Field.TEMP) temp else Float.NaN } }) }

    @Test fun pickedGraphsKeepTheirOrder() { for (id in listOf("co2", "tin", "temp")) GraphPicks.toggle(db, id); val all = panels(setOf(Field.TEMP, Field.RH, Field.TIN, Field.CO2)); assertEquals(listOf("co2", "tin", "temp"), GraphPicks.shown(all).map { it.id })
        GraphPicks.toggle(db, "tin"); GraphPicks.toggle(db, "tin"); assertEquals(listOf("co2", "temp", "tin"), GraphPicks.shown(all).map { it.id }) }
    @Test fun theyAreKeptAndInBackups() { GraphPicks.toggle(db, "co2"); GraphPicks.toggle(db, "tin"); GraphPicks.only(db, true); val kept = Settings.forBackup(db); GraphPicks.load(db); assertEquals(listOf("co2", "tin"), GraphPicks.ids); assertTrue(GraphPicks.on); assertTrue(kept.any { it.second == "co2,tin" }) }
    /** A sensor that is silent for now is not shown, and is back in its place when it returns. */
    @Test fun aSilentSensorKeepsItsPlace() { GraphPicks.toggle(db, "co2"); GraphPicks.toggle(db, "temp"); assertEquals(listOf("temp"), GraphPicks.shown(panels(setOf(Field.TEMP))).map { it.id }); assertEquals(listOf("co2", "temp"), GraphPicks.shown(panels(setOf(Field.TEMP, Field.CO2))).map { it.id }) }
    @Test fun nothingElsewhereNothingToCompare() { assertEquals(emptyList(), besides(seen)); val all = panels(seen); assertEquals(all.map { it.id }, offered(all, seen).map { it.id }) }
    @Test fun anAirportBesideYours() = runBlocking { Elsewhere.choose(db, site); val r = readings(now - 86400, now); Elsewhere.fetch(db, r.from, r.to, now); assertEquals("", Elsewhere.said)
        val all = besides(seen); assertEquals(listOf("beside_temp", "beside_dew", "beside_rh", "beside_wind", "beside_pres"), all.map { it.id }); val p = all[0]
        assertEquals(listOf("Yours", "Made Up"), p.series.map { it.label }); assertTrue(p.series[1].get(r).all { it == 48f }); assertEquals("yours 2.0 higher on average", p.note(r))
        assertEquals(11.5f, all[3].series[1].get(r)[100], 0.05f); assertEquals(1015.9f, all[4].series[1].get(r)[100], 0.1f) }
    /** Moving to a time that is already here asks for nothing, and the newest only after ten minutes. */
    @Test fun itIsNotAskedTwice() = runBlocking { Elsewhere.choose(db, site); Elsewhere.fetch(db, now - 86400, now, now); Elsewhere.fetch(db, now - 40000, now - 9000, now); Elsewhere.fetch(db, now - 86100, now + 300, now + 300); assertEquals(1, asked.size)
        Elsewhere.fetch(db, now - 85000, now + 900, now + 900); assertEquals(2, asked.size); Elsewhere.fetch(db, now - 400 * 86400, now, now); assertEquals(2, asked.size); assertTrue("120 days" in Elsewhere.said) }
    @Test fun aFailureIsSaid() = runBlocking { down = true; Elsewhere.choose(db, site); Elsewhere.fetch(db, now - 86400, now, now); assertTrue(Elsewhere.said.startsWith("Made Up not fetched"), Elsewhere.said); assertTrue(besides(seen).first().series[1].get(readings(now - 86400, now)).all { it.isNaN() }) }
    /** Which airport it is says about where the user lives. It is not mixed with the readings either. */
    @Test fun theAirportStaysOutOfBackupsAndReadings() = runBlocking { Elsewhere.choose(db, site); Elsewhere.fetch(db, now - 86400, now, now); assertTrue(Settings.forBackup(db).none { "XYZ" in it.second }); assertEquals(0L, db.query("SELECT COUNT(*) FROM obs") { it.next(); it.getLong(0) })
        Elsewhere.load(db); assertEquals("XYZ", Elsewhere.site?.id); Elsewhere.choose(db, null); assertNull(Elsewhere.site); assertTrue(Elsewhere.lines.isEmpty()) }
    @Test fun nearbyStationsJoinIn() = runBlocking { Neighbors.setKey(db, "secret1"); Neighbors.pick(db, Neighbor("KXX2", "Creek", 1f, 1f, true)); Neighbors.graphs(db); Elsewhere.choose(db, site); val r = readings(now - 600, now + 300)
        val all = besides(seen).associateBy { it.id }; assertEquals(listOf("Yours", "Creek", "Made Up"), all.getValue("beside_temp").series.map { it.label }); assertEquals(listOf("Yours", "Creek"), all.getValue("beside_gust").series.map { it.label })
        fun creek(id: String) = all.getValue(id).series[1].get(r)[0]
        assertEquals(listOf(52f, 36.5f, 55f, 3.1f, 7.5f), listOf("temp", "dew", "rh", "wind", "gust").map { creek("beside_$it") }); assertEquals(1015.9f, creek("beside_pres"), 0.1f)
        assertEquals(56f, all.getValue("beside_rh").series[1].get(r)[1]) }          // the reading marked as wrong is passed over
    @Test fun theAverageDifference() { val a = floatArrayOf(1f, 2f, 3f, Float.NaN, 5f, 6f, 7f); assertEquals(1f, apart(a, FloatArray(7) { a[it] - 1 })); assertNull(apart(a, FloatArray(7) { if (it < 2) Float.NaN else 1f })) }
}
