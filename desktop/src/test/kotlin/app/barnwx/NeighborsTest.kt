package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.sql.DriverManager
import java.util.Collections
import java.util.zip.GZIPOutputStream
import kotlin.test.*

/** Stations around a made-up place, on a made-up Weather Underground. */
class NeighborsTest {
    private val now = System.currentTimeMillis() / 1000
    private val asked = Collections.synchronizedList(ArrayList<String>()); private var code = 200
    private val near = """{"location":{"stationName":["Far  Hill","Barn",null,"Roof","Creek"],"stationId":["KXX5","KXX1","KXX2","KXX3","KXX4"],"qcStatus":[1,1,-1,0,null],"updateTimeUtc":[1,2,null,4,5],
        "latitude":["40.223","40.123",40.133,40.103,40.123],"longitude":["-100.456","-100.456",-100.456,-100.456,-100.406],"distanceMi":[1,2,3,4,5]}}"""
    private fun current(id: String) = """{"observations":[{"stationID":"$id","epoch":${now - 120},"humidity":50,"imperial":{"temp":${mapOf("KXX1" to 50.1, "KXX2" to 51.0, "KXX3" to 71.5, "KXX5" to 49.0)[id]},"dewpt":null,"windSpeed":1,"windGust":4.5,"precipTotal":0.02}}]}"""
    private fun day() = (0..24).joinToString(",", """{"observations":[""", "]}") { """{"epoch":${now - 7200 + it * 300},"qcStatus":${if (it == 3) 0 else 1},"imperial":{"tempAvg":${if (it == 3) 150 else 40 + it}}}""" }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x -> val q = x.requestURI.query; val p = x.requestURI.path; if (!p.startsWith("/v1/devices")) asked += "$p?$q"; val id = Regex("stationId=(\\w+)").find(q)?.groupValues?.get(1)
            val text = when { p.startsWith("/v1/devices") -> """[{"info":{"coords":{"coords":{"lat":40.123,"lon":-100.456}}}}]"""; "near" in p -> near; "1day" in p -> day(); else -> current(id!!) }
            val b = ByteArrayOutputStream().also { o -> if (x.requestHeaders.getFirst("Accept-encoding") == "gzip") { x.responseHeaders.add("Content-Encoding", "gzip"); GZIPOutputStream(o).use { it.write(text.toByteArray()) } } else o.write(text.toByteArray()) }.toByteArray()
            if (p.startsWith("/v1/devices") || code == 200 && id != "KXX4") { x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b) } else x.sendResponseHeaders(if (code == 200) 204 else code, -1); x.close() }
        start() }
    private val url = "http://127.0.0.1:${server.address.port}"
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "l.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
        .also { it.put("meta", "REPLACE", "k" to "ambient_server", "v" to url); it.put("meta", "REPLACE", "k" to "neighbors_server", "v" to url); Neighbors.setKey(it, " secret1 ") }
    @AfterTest fun end() { Neighbors.removeKey(db); server.stop(0) }

    @Test fun theStationsAroundAndWhatTheyRead() = runBlocking { Neighbors.update(db)
        assertEquals("", Neighbors.said); assertEquals(listOf("KXX1", "KXX2", "KXX3", "KXX4", "KXX5"), Neighbors.stations.map { it.id })
        val (own, north, south, east, far) = Neighbors.stations; assertTrue(own.own); assertFalse(north.own); assertEquals("KXX2", north.name); assertEquals("Far Hill", far.name); assertFalse(south.sound); assertTrue(east.sound)
        assertEquals(0.69f, north.miles, 0.01f); assertEquals("N", compass(north.way)); assertEquals("S", compass(south.way)); assertEquals("E", compass(east.way)); assertEquals(2.65f, east.miles, 0.03f)
        assertEquals(setOf("KXX1", "KXX2", "KXX3", "KXX5"), Neighbors.reports.keys); val r = Neighbors.reports["KXX1"]!!; assertEquals(50.1f, r.temp); assertTrue(r.dew.isNaN()); assertEquals(4.5f, r.gust)
        // only the rounded place is told, and a second look right after asks for nothing
        assertEquals(6, asked.size); assertTrue("geocode=40.1,-100.5&" in asked[0]); assertTrue(asked.none { "40.12" in it || "100.45" in it }); assertTrue(asked.all { "apiKey=secret1" in it })
        Neighbors.update(db); assertEquals(6, asked.size) }
    @Test fun pickedOnesAreDrawn() = runBlocking { Neighbors.update(db); val n = asked.size; Neighbors.stations.forEach { Neighbors.pick(db, it) }; assertEquals(3, Neighbors.picks.size)
        Neighbors.graphs(db); Neighbors.graphs(db); assertEquals(n + 3, asked.size)
        val a = now - 7200; val v = Neighbors.line("KXX2", longArrayOf(a - 60, a, a + 150, a + 900, a + 7200, a + 7500, a + 9000)); assertTrue(v[0].isNaN()); assertEquals(40f, v[1]); assertEquals(40.5f, v[2]); assertEquals(43f, v[3], 0.01f); assertEquals(64f, v[4]); assertEquals(64f, v[5]); assertTrue(v[6].isNaN())
        // kept for the next start, and out of backups with the key
        Neighbors.load(db); assertEquals(3, Neighbors.picks.size); assertTrue(Settings.forBackup(db).none { "KXX" in it.second || "secret1" in it.second })
        Neighbors.pick(db, Neighbors.stations[0]); assertEquals(listOf("KXX2", "KXX3"), Neighbors.picks.map { it.id }) }
    @Test fun aWrongKeyIsSaidAndNotShown() = runBlocking { code = 401; Neighbors.update(db); assertEquals("Not updated: Weather Underground did not accept the key", Neighbors.said); assertEquals(1, asked.size) }
    @Test fun aServerInTroubleIsSaid() = runBlocking { code = 500; Neighbors.update(db); assertEquals("Not updated: Weather Underground answered with error 500", Neighbors.said) }
    @Test fun theOddOneOut() { assertEquals(setOf("d"), Neighbors.odd(mapOf("a" to 50f, "b" to 51f, "c" to 49f, "d" to 71f, "e" to Float.NaN))); assertEquals(emptySet(), Neighbors.odd(mapOf("a" to 50f, "b" to 51f, "d" to 71f)))
        assertEquals(emptySet(), Neighbors.odd(mapOf("a" to 50f, "b" to 54f, "c" to 46f, "d" to 57f, "e" to 43f))) }
    @Test fun nothingFoundIsNoError() { assertEquals(emptyList(), Neighbors.near(Json.parseToJsonElement("{}").jsonObject, 40.0, -100.0)); assertNull(Neighbors.report(Json.parseToJsonElement("""{"observations":[]}""").jsonObject)) }
}
