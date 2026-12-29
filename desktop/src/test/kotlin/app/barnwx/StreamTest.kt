package app.barnwx

import kotlinx.coroutines.*
import java.io.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.MessageDigest
import java.sql.DriverManager
import java.util.*
import kotlin.concurrent.thread
import kotlin.test.*

/** Ambient's live feed, from a made-up server that speaks as the real one does. */
class StreamTest {
    /** One visitor's line, seen from the server. */
    private class Guest(val s: Socket, val from: DataInputStream, val path: String) {
        fun raw(first: Int, b: ByteArray) { val o = ByteArrayOutputStream(); o.write(first); if (b.size < 126) o.write(b.size) else { o.write(126); o.write(b.size shr 8); o.write(b.size and 255) }; o.write(b); s.getOutputStream().apply { write(o.toByteArray()); flush() } }
        fun say(t: String) = raw(0x81, t.toByteArray())
        fun hear(): String { val a = from.readUnsignedByte(); val b = from.readUnsignedByte(); check(b and 128 != 0) { "not masked" }; val n = (b and 127).let { if (it == 126) from.readUnsignedShort() else it }; val m = ByteArray(4).also(from::readFully); val d = ByteArray(n).also(from::readFully); return "${a and 15}:" + String(ByteArray(n) { (d[it].toInt() xor m[it % 4].toInt()).toByte() }) }
        fun welcome() { say("""0{"sid":"a","upgrades":[],"pingInterval":25000,"pingTimeout":20000}"""); assertEquals("1:40", hear()); say("""40{"sid":"b"}"""); assertEquals("""1:42["subscribe",{"apiKeys":["api1"]}]""", hear()); say("""42["subscribed",{"method":"subscribe","devices":[{"macAddress":"00:00"}]}]""") }
    }
    private val guests = Collections.synchronizedList(ArrayList<String>()); private var act: (Guest) -> Unit = {}
    private val door = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    private val at = thread(isDaemon = true) { try { while (true) { val s = door.accept(); thread(isDaemon = true) { try { val i = DataInputStream(BufferedInputStream(s.getInputStream())); val head = ArrayList<String>(); while (true) { val b = StringBuilder(); while (true) { val c = i.readUnsignedByte().toChar(); if (c == '\n') break; if (c != '\r') b.append(c) }; if (b.isEmpty()) break; head += b.toString() }
        val key = head.first { it.startsWith("Sec-WebSocket-Key: ") }.substringAfter(": "); val sure = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        s.getOutputStream().apply { write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nsec-websocket-accept: $sure\r\n\r\n".toByteArray()); flush() }; val path = head[0].split(' ')[1]; guests += path; act(Guest(s, i, path)) } catch (e: IOException) {} finally { s.close() } } } } catch (e: IOException) {} }
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "l.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
        .also { it.put("meta", "REPLACE", "k" to "stream_server", "v" to "http://127.0.0.1:${door.localPort}"); Settings.set(it, "ambient_station_key", "00:00"); Settings.set(it, Live.API_KEY, "api1"); Settings.set(it, Live.APP_KEY, "app 1") }
    @AfterTest fun end() { door.close(); at.join(1000) }
    /** Later in each test than in the one before: the newest reading is kept for as long as the app runs, and an older one is passed over. */
    private val t0 = next.getAndAdd(1000)
    companion object { private val next = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis() / 1000 - 20_000) }
    private fun data(t: Long, temp: Double, mac: String = "00:00") = """42["data",{"macAddress":"$mac","dateutc":${t * 1000},"date":"x","tempf":$temp,"humidity":40}]"""
    /** Listens until [n] readings were told of, or a little while has gone by. */
    private fun heard(n: Int, millis: Long = 4000): List<Float> = runBlocking { val out = ArrayList<Float>(); withTimeoutOrNull(millis) { val j = launch { Live.listen(db, 50) { out += Live.latest!!.second[Field.TEMP.ordinal]!! / Field.TEMP.scale } }; while (out.size < n && j.isActive) delay(10); j.cancelAndJoin() }; out }

    @Test fun readingsComeInAsTheyAreSent() { act = { g -> g.welcome(); g.say(data(t0, 50.5)); Thread.sleep(150); g.say(data(t0 + 60, 50.7)); g.hear() }; assertEquals(listOf(50.5f, 50.7f), heard(2)); assertTrue("EIO=4" in guests[0] && "applicationKey=app+1" in guests[0] && "api1" !in guests[0]); assertFalse(Live.streaming) }
    @Test fun nothingIsStored() { act = { g -> g.welcome(); g.say(data(t0 + 100, 51.0)); g.hear() }; heard(1); assertEquals(0L, db.query("SELECT COUNT(*) FROM obs") { it.next(); it.getLong(0) }) }
    @Test fun anotherStationsAndOldReadingsArePassedOver() { act = { g -> g.welcome(); g.say(data(t0 + 200, 90.0, "11:11")); Thread.sleep(100); g.say(data(t0 + 200, 52.0)); Thread.sleep(100); g.say(data(t0 + 140, 91.0)); Thread.sleep(100); g.say(data(t0 + 260, 53.0)); g.hear() }; assertEquals(listOf(52f, 53f), heard(2)) }
    /** Both kinds of ping are answered, and a message in pieces is put together. */
    @Test fun theLineIsKeptOpen() { val said = ArrayList<String>(); act = { g -> g.welcome(); g.say("2"); said += g.hear(); g.raw(0x89, "hi".toByteArray()); said += g.hear(); val m = data(t0 + 400, 54.0).toByteArray(); g.raw(0x01, m.copyOfRange(0, 20)); g.raw(0x80, m.copyOfRange(20, m.size)); g.hear() }
        assertEquals(listOf(54f), heard(1)); assertEquals(listOf("1:3", "10:hi"), said) }
    @Test fun aBrokenLineIsTakenUpAgain() { act = { g -> g.welcome(); if (guests.size > 1) { g.say(data(t0 + 500, 55.0)); g.hear() } }; assertEquals(listOf(55f), heard(1)); assertEquals(2, guests.size) }
    /** Asking again with keys that were refused cannot help. */
    @Test fun refusedKeysEndIt() { act = { g -> g.say("""0{"sid":"a"}"""); g.say("""44{"message":"applicationKey-invalid"}"""); g.hear(); Thread.sleep(300) }; assertEquals(emptyList(), heard(1, 1500)); assertEquals(1, guests.size) }
    @Test fun aRefusedApiKeyToo() { act = { g -> g.say("""0{"sid":"a"}"""); g.hear(); g.say("""40{"sid":"b"}"""); g.hear(); g.say("""42["subscribed",{"method":"subscribe","devices":[],"invalidApiKeys":["api1"]}]"""); Thread.sleep(300) }; heard(1, 1500); assertEquals(1, guests.size) }
    @Test fun withoutKeysNothingIsAsked() { Live.forgetKeys(db); heard(1, 500); assertEquals(0, guests.size) }
    /** What goes wrong is said without the address, which holds a key. */
    @Test fun messagesHoldNoKey() { act = { g -> g.raw(0x88, ByteArray(0)) }; val e = assertFailsWith<IOException> { runBlocking { Stream.listen("http://127.0.0.1:${door.localPort}", "app1", "api1", {}, {}) } }; assertEquals("Ambient ended the live feed", e.message)
        door.close(); val f = assertFailsWith<IOException> { runBlocking { Stream.listen("http://127.0.0.1:${door.localPort}", "app1", "api1", {}, {}) } }; assertFalse("app1" in f.toString()) }
}
