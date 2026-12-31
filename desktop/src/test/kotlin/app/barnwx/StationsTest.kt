package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.sql.DriverManager
import java.util.Collections
import kotlin.test.*

/** Accounts with one station and with several, all made up. */
class StationsTest {
    private val now = 1_798_000_200L; private val asked = Collections.synchronizedList(ArrayList<String>())
    private fun device(id: String, name: String, lat: Double, temp: Double) = """{"macAddress":"$id","info":{"name":"$name","coords":{"coords":{"lat":$lat,"lon":-100.0},"location":"Town $id"}},"lastData":{"dateutc":${now}000,"tempf":$temp}}"""
    private val barn = device("AA", "Barn", 40.0, 41.5); private val lake = device("BB", "Lake  house", 45.0, 28.0); private var account = listOf(barn)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/v1/devices") { x -> val id = x.requestURI.path.removePrefix("/v1/devices").removePrefix("/"); if (id.isNotEmpty()) asked += id
            val b = (if (id.isEmpty()) account.joinToString(",", "[", "]") else """[{"dateutc":${now}000,"tempf":${if (id == "AA") 41.5 else 28.0}}]""").toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b); x.close() }
        start() }
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "m.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
        .also { it.put("meta", "REPLACE", "k" to "ambient_server", "v" to "http://127.0.0.1:${server.address.port}"); Live.setKeys(it, "a", "b") }
    @AfterTest fun end() { Live.forgetKeys(db); server.stop(0) }
    private fun temp() = db.query("SELECT temp FROM obs ORDER BY t DESC LIMIT 1") { if (it.next()) it.getInt(0) else null }

    @Test fun oneStationNeedsNoChoice() = runBlocking { assertEquals(1, Live.refresh(db, now)); assertTrue(Live.choices.isEmpty()); assertNull(Live.stationName(db)); assertEquals(listOf("AA"), asked.distinct()); assertEquals(40.0 to -100.0, Live.position(db)) }
    @Test fun ofSeveralNothingIsTakenUntilTheUserSays() = runBlocking { account = listOf(barn, lake); val e = assertFailsWith<IOException> { Live.refresh(db, now) }; assertTrue("2 stations" in e.message!!); assertTrue(asked.isEmpty()); assertNull(temp()); assertNull(Live.position(db))
        val c = Live.choices; assertEquals(listOf("Barn", "Lake house"), c.map { it.name }); assertEquals("Town BB", c[1].town); assertEquals(28f, c[1].temp); assertEquals(now, c[1].t)
        Live.choose(db, c[1]); assertTrue(Live.choices.isEmpty()); assertEquals("Lake house", Live.stationName(db)); assertEquals(1, Live.refresh(db, now)); assertEquals(280, temp()); assertEquals(listOf("BB"), asked.distinct()); assertEquals(45.0 to -100.0, Live.position(db)) }
    /** The position was lost as soon as the account had a second station. */
    @Test fun aStationAddedLaterChangesNothing() = runBlocking { Live.refresh(db, now); account = listOf(lake, barn); Live.refresh(db, now + 300); assertTrue(Live.choices.isEmpty()); assertEquals(listOf("AA"), asked.distinct()); assertEquals(40.0 to -100.0, Live.position(db)) }
    @Test fun theSameKeysAgainFindTheStationOfTheReadings() = runBlocking { Live.refresh(db, now); Live.forgetKeys(db); account = listOf(lake, barn); Live.setKeys(db, "a", "b"); Live.refresh(db, now + 300); assertEquals(listOf("AA"), asked.distinct()) }
    @Test fun withoutReadingsTheChoiceIsOpenAgain() = runBlocking { account = listOf(barn, lake); assertFails { Live.refresh(db, now) }; Live.choose(db, Live.choices[1]); Live.forgetKeys(db); Live.setKeys(db, "a", "b"); assertFails { Live.refresh(db, now) }; assertEquals(2, Live.choices.size) }
    @Test fun whichStationStaysOutOfBackups() = runBlocking { account = listOf(barn, lake); assertFails { Live.refresh(db, now) }; Live.choose(db, Live.choices[1]); assertTrue(Settings.forBackup(db).none { "BB" in it.second || "Lake" in it.second }) }
    @Test fun aStationThatNeverReportedCanBeListed() = runBlocking { account = listOf(barn, """{"macAddress":"CC","info":{}}""", "7"); assertFails { Live.refresh(db, now) }; val c = Live.choices[1]; assertEquals("Unnamed station", c.name); assertNull(c.t); assertTrue(c.temp.isNaN()) }
}
