package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import java.io.*
import java.net.InetSocketAddress
import java.nio.file.Files
import java.sql.DriverManager
import java.util.TimeZone
import kotlin.concurrent.thread
import kotlin.test.*

/** What must not bring the app down or lose readings: damaged files, odd answers, wrong clocks, a journey. */
class SafeTest {
    private val now = System.currentTimeMillis() / 1000 / 300 * 300
    private fun place(dir: File = Files.createTempDirectory("barnwx").toFile()) = object : Place { override val db = File(dir, "s.db"); override val scratch = File(dir, "x.db"); override val stamp: String? = null; override fun seed(to: File) {}
        override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }
    private fun fill(d: Sql, n: Int) = Store.add(d, (0 until n).map { i -> now - (n - i) * 300L to arrayOfNulls<Long>(Field.entries.size).also { it[Field.TEMP.ordinal] = 500L + i % 100 } })
    private fun count(d: Sql) = d.query("SELECT COUNT(*) FROM obs") { it.next(); it.getInt(0) }

    @Test fun aDamagedDatabaseIsSetAsideNotDeleted() { val p = place(); val junk = ByteArray(9000) { 7 }; p.db.writeBytes(junk); File(p.db.path + "-journal").writeText("old")
        val e = assertFails { Store.open(p) }; assertTrue(Store.damaged(e), "$e"); val name = Store.aside(p.db)
        assertContentEquals(junk, File(p.db.parentFile, name).readBytes()); assertFalse(p.db.exists()); assertFalse(File(p.db.path + "-journal").exists())
        val d = Store.open(p); assertEquals(3, fill(d, 3)); d.close() }
    @Test fun errorsAreSaidInWords() { assertEquals("the storage is full", IOException("No space left on device").why); assertEquals("the storage is full", java.sql.SQLException("[SQLITE_FULL] Insertion failed").why)
        assertEquals("the answer could not be read", IllegalArgumentException("Element class is not a JsonObject").why); assertEquals("it took too long", java.net.SocketTimeoutException().why); assertFalse(Store.damaged(java.sql.SQLException("[SQLITE_BUSY] locked")))
        var said = ""; tried({ said = it }) { throw java.sql.SQLException("[SQLITE_FULL]") }; assertEquals("the storage is full", said); assertFailsWith<kotlin.coroutines.cancellation.CancellationException> { tried({}) { throw kotlin.coroutines.cancellation.CancellationException() } } }
    @Test fun anOddAnswerIsAnErrorThatIsCaught() { var text = "[1]"; val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> val b = text.toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b); x.close() }; start() }
        try { val d = Store.open(place()); d.put("meta", "REPLACE", "k" to "ambient_server", "v" to "http://127.0.0.1:${server.address.port}")
            for (odd in listOf("[1]", "[null]", "{}", "<html>", "", "[{\"macAddress\":{}}]", "[{\"macAddress\":[1]},{}]")) { text = odd; assertFailsWith<IOException>(odd) { runBlocking { Live.refresh(d, now) } } }
            Settings.set(d, "ambient_station_key", "00:00"); for (odd in listOf("[1]", "[null,[]]", "[{\"dateutc\":\"x\"}]", "[{\"dateutc\":{}}]")) { text = odd; assertEquals(0, runBlocking { Live.refresh(d, now) }, odd) } } finally { server.stop(0) } }
    @Test fun aReadingFromTheFutureIsLeftOut() { fun one(t: Long, temp: String = "50") = Live.parse(Json.parseToJsonElement("[{\"dateutc\":${t * 1000},\"tempf\":$temp}]").jsonArray)
        assertEquals(1, one(now).size); assertEquals(0, one(now + 10 * 86400).size); assertEquals(0, one(5).size); assertNull(one(now, "\"NaN\"")[0].second[Field.TEMP.ordinal])
        val d = Store.open(place()); val got = Store.import(d, ByteArrayInputStream("#rows 2\nt,temp\n${now - 300},50.0\n${now + 999 * 86400L},51.0\n".toByteArray())); assertEquals(1, got.new); assertNull(got.cut) }
    @Test fun aBackupHasEveryReadingAndLeavesRoomForOthers() { val d = Store.open(place()); fill(d, 12_345); val out = ByteArrayOutputStream(); var n = 0; val t = thread { n = Store.export(d, out) }
        while (t.isAlive) { Settings.set(d, "theme", "dark"); Thread.sleep(5) }; t.join(); assertEquals(12_345, n); assertEquals(n, Store.check(ByteArrayInputStream(out.toByteArray())))
        val b = Store.open(place()); assertEquals(n, Store.import(b, ByteArrayInputStream(out.toByteArray())).new); assertEquals(n, count(b)); val e = Store.open(place()); fill(e, 10_000); assertEquals(10_000, Store.export(e, ByteArrayOutputStream())) }
    @Test fun daysAreCutAgainInAnotherTimeZone() { val was = TimeZone.getDefault(); try { val d = Store.open(place()); fill(d, 2000); fun starts() = d.query("SELECT start_t FROM daily ORDER BY day") { c -> buildList { while (c.next()) add(c.getLong(0)) } }
        val a = starts(); TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo")); Store.cut(d); val b = starts(); assertNotEquals(a, b); assertTrue(b.all { (it + 9 * 3600) % 86400 == 0L }); TimeZone.setDefault(was); Store.cut(d); assertEquals(a, starts()) } finally { TimeZone.setDefault(was) } }
    @Test fun withoutAnOutdoorThermometerThereIsAnEmptyRecord() { val p = Past.mine(emptyList()); assertEquals(1, p.on.size); assertTrue(p.of(Value.HIGH).all { it.isNaN() }) }
    @Test fun aSecondWindowWaitsForTheFirst() { val p = place(); val a = Store.open(p); val b = Store.open(p); val t = thread { a.transaction { a.put("meta", "REPLACE", "k" to "x", "v" to "1"); Thread.sleep(4000) } }; Thread.sleep(300); b.put("meta", "REPLACE", "k" to "y", "v" to "2"); t.join()
        assertEquals(2, a.query("SELECT COUNT(*) FROM meta WHERE k IN ('x', 'y')") { it.next(); it.getInt(0) }) }
}
