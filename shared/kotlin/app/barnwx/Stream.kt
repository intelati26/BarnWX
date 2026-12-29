package app.barnwx

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Ambient's Realtime API: every reading as the station sends it, at most one a minute. It speaks Socket.IO 4 over a WebSocket; this is the little of both that is needed.
 * One line stays open while the app can be seen; nothing it brings is stored.
 */
object Stream {
    const val SERVER = "https://rt2.ambientweather.net"
    /** The keys will not do: asking again cannot help. */
    class Refused(m: String) : IOException(m)
    private const val LONGEST = 4_000_000

    /** Listens until the line breaks or the caller is cancelled. [ready] is called once readings will come, [got] with each. Messages are written here: Java's own can hold the address, and that holds a key. */
    suspend fun listen(server: String, app: String, api: String, ready: () -> Unit, got: (JsonObject) -> Unit): Nothing = withContext(Dispatchers.IO) {
        val at = URI(server); val safe = at.scheme == "https"; val port = if (at.port > 0) at.port else if (safe) 443 else 80
        val plain = Socket(); val socket = arrayOf<Socket>(plain)
        val guard = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { runCatching { socket[0].close() } } }          // a read does not notice being cancelled, but it ends with its socket
        try {
            plain.connect(InetSocketAddress(at.host, port), 15_000); plain.soTimeout = 60_000          // the server pings every 25 seconds
            val s = if (safe) ((SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, at.host, port, true) as SSLSocket).also { t -> socket[0] = t; t.sslParameters = t.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }; t.startHandshake() } else plain
            val line = Line(DataInputStream(BufferedInputStream(s.getInputStream())), s.getOutputStream())
            line.open(if (at.port > 0) "${at.host}:$port" else at.host, "/socket.io/?EIO=4&transport=websocket&api=1&applicationKey=${java.net.URLEncoder.encode(app, "UTF-8")}")
            while (true) {
                val t = line.text()
                when {
                    t.startsWith("0") -> line.send("40")          // open: join the main room
                    t == "2" -> line.send("3")          // still there?
                    t.startsWith("40") -> line.send("42" + JsonArray(listOf(JsonPrimitive("subscribe"), JsonObject(mapOf("apiKeys" to JsonArray(listOf(JsonPrimitive(api))))))))
                    t.startsWith("44") -> throw if ("Key" in t) Refused("Ambient refused the keys") else IOException("Ambient's live feed is not available")
                    t.startsWith("41") || t.startsWith("1") -> throw IOException("Ambient ended the live feed")
                    t.startsWith("42") -> { val m = try { Json.parseToJsonElement(t.drop(2)) as? JsonArray } catch (e: IllegalArgumentException) { null } ?: continue; val what = (m.getOrNull(0) as? JsonPrimitive)?.contentOrNull; val o = m.getOrNull(1) as? JsonObject ?: continue
                        if (what == "subscribed") { if (!(o["invalidApiKeys"] as? JsonArray).isNullOrEmpty()) throw Refused("Ambient refused the keys"); ready() } else if (what == "data") got(o) }
                }
            }
            @Suppress("UNREACHABLE_CODE") error("")
        } catch (e: Refused) { throw e } catch (e: IOException) { ensureActive(); throw IOException(if (e is Said) e.message else "no live connection to Ambient") } finally { guard.cancel(); runCatching { socket[0].close() } }
    }

    private class Said(m: String) : IOException(m)

    /** A WebSocket from the client's side (RFC 6455), for text. */
    private class Line(private val from: DataInputStream, private val to: OutputStream) {
        private val random = SecureRandom()
        fun open(host: String, path: String) {
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also(random::nextBytes))
            to.write("GET $path HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\nUser-Agent: weather-app\r\n\r\n".toByteArray()); to.flush()
            val head = ArrayList<String>(); while (true) { val l = row(); if (l.isEmpty()) break; head += l; if (head.size > 100) throw Said("Ambient sent something unexpected") }
            val code = head.firstOrNull()?.split(' ')?.getOrNull(1); if (code != "101") throw Said("Ambient's live feed answered with error $code")
            val sure = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
            if (head.none { it.substringBefore(':').equals("Sec-WebSocket-Accept", true) && it.substringAfter(':').trim() == sure }) throw Said("Ambient sent something unexpected")
        }
        private fun row(): String { val b = StringBuilder(); while (true) { val c = from.readUnsignedByte(); if (c == '\n'.code) return b.toString().trimEnd('\r'); b.append(c.toChar()); if (b.length > 8000) throw Said("Ambient sent something unexpected") } }
        fun send(t: String) = frame(1, t.toByteArray())
        private fun frame(kind: Int, b: ByteArray) {
            val out = ByteArrayOutputStream(); out.write(0x80 or kind); if (b.size < 126) out.write(0x80 or b.size) else { out.write(0x80 or 126); out.write(b.size shr 8); out.write(b.size and 255) }
            val mask = ByteArray(4).also(random::nextBytes); out.write(mask); b.forEachIndexed { i, x -> out.write(x.toInt() xor mask[i % 4].toInt()) }; to.write(out.toByteArray()); to.flush()
        }
        /** The next whole text; pings in between are answered. */
        fun text(): String {
            val all = ByteArrayOutputStream()
            while (true) {
                val a = from.readUnsignedByte(); val b = from.readUnsignedByte(); val n = when (val k = b and 127) { 126 -> from.readUnsignedShort().toLong(); 127 -> from.readLong(); else -> k.toLong() }
                if (b and 128 != 0 || n < 0 || n + all.size() > LONGEST) throw Said("Ambient sent something unexpected"); val part = ByteArray(n.toInt()); from.readFully(part)
                when (a and 15) { 0, 1 -> { all.write(part); if (a and 128 != 0) return all.toString("UTF-8") }; 8 -> throw Said("Ambient ended the live feed"); 9 -> frame(10, part); else -> {} }
            }
        }
    }
}
