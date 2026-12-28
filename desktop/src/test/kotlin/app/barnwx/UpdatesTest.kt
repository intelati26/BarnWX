package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.*

/** Finding and fetching a newer version, from a made-up GitHub. */
class UpdatesTest {
    private val apk = ByteArray(300_000) { (it * 7).toByte() }; private val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private val pages = HashMap<String, ByteArray>(); private var fetched = 0; private var cut = false
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> val b = pages[x.requestURI.path]
        if (b == null) x.sendResponseHeaders(404, -1) else { if (b === apk) fetched++; x.sendResponseHeaders(200, b.size.toLong()); runCatching { x.responseBody.write(b, 0, if (cut) b.size / 2 else b.size) } }; x.close() }; start() }
    private val at = "http://127.0.0.1:${server.address.port}"
    @AfterTest fun end() = server.stop(0)
    private fun release(tag: String, name: String = tag, info: Boolean = true) = """{"tag_name":"$tag","name":"$name","draft":false,"assets":[{"name":"x.apk","browser_download_url":"$at/x.apk","digest":"sha256:$sha"}${if (info) ""","{"name":"latest.json","browser_download_url":"$at/latest.json"}""".replace(""","{""", ",{") else ""}]}"""
    private fun put(path: String, text: String) { pages[path] = text.toByteArray() }

    @Test fun numbersFromNames() { assertEquals(100_990, Updates.code("0.1.0")); assertEquals(100_991, Updates.code("v0.1.0.1")); assertEquals(10_000_990, Updates.code("1.0.0")); assertTrue(Updates.code("0.1.0.9")!! < Updates.code("0.1.1")!!)
        for (odd in listOf("alpha", "", "1.0", "1.2.3.10", "1.100.0", "1.0.0-beta")) assertNull(Updates.code(odd), odd) }
    @Test fun theAlphaIsReadWithItsChanges() { put("/tags/alpha", release("alpha")); put("/latest.json", """{"versionCode":1020,"versionName":"0.1.0-next","sha256":"$sha","changes":["Units: a","Airport: b"]}""")
        val b = Updates.latest(true, at)!!; assertEquals(1020, b.code); assertEquals("0.1.0-next", b.name); assertEquals(sha, b.sha); assertEquals(listOf("Units: a", "Airport: b"), b.changes); assertTrue(b.page.endsWith("/tag/alpha")) }
    @Test fun anOlderReleaseHasItsNumberInItsTitle() { put("/tags/alpha", release("alpha", "alpha: 0.1.0-next (build 1013)", false)); val b = Updates.latest(true, at)!!; assertEquals(1013, b.code); assertEquals(sha, b.sha) }
    @Test fun nothingReleasedIsNoError() { assertNull(Updates.latest(true, at)); put("/", "[]"); assertNull(Updates.latest(false, "$at/")) }
    @Test fun theHighestReleaseIsTaken() { val all = Json.parseToJsonElement("""[{"tag_name":"alpha"},{"tag_name":"v0.9.0"},{"tag_name":"v0.10.0"},{"tag_name":"v0.11.0","draft":true},{"tag_name":"vx"},3]""").jsonArray; assertEquals("v0.10.0", Updates.newest(all)!!["tag_name"]!!.jsonPrimitive.content) }
    @Test fun aDownloadIsCheckedAndKept() = runBlocking { pages["/x.apk"] = apk; val dir = Files.createTempDirectory("barnwx").toFile(); dir.resolve("update-1.apk").writeText("old"); val b = Updates.Build(1020, "n", "$at/x.apk", "", sha, emptyList())
        assertContentEquals(apk, Updates.download(b, dir).readBytes()); assertEquals(listOf("update-1020.apk"), dir.list()!!.toList()); Updates.download(b, dir); assertEquals(1, fetched)
        dir.resolve("update-1020.apk").writeText("half"); assertContentEquals(apk, Updates.download(b, dir).readBytes()); assertEquals(2, fetched); assertNull(Updates.part) }
    @Test fun aBadDownloadIsNotKept() = runBlocking { pages["/x.apk"] = apk; val dir = Files.createTempDirectory("barnwx").toFile()
        assertFailsWith<IOException> { Updates.download(Updates.Build(2, "n", "$at/x.apk", "", "0".repeat(64), emptyList()), dir) }; cut = true; assertFailsWith<IOException> { Updates.download(Updates.Build(2, "n", "$at/x.apk", "", sha, emptyList()), dir) }
        cut = false; assertFailsWith<IOException> { Updates.download(Updates.Build(2, "n", "$at/gone.apk", "", sha, emptyList()), dir) }; assertFailsWith<IOException> { Updates.download(Updates.Build(2, "n", null, "", sha, emptyList()), dir) }; assertEquals(0, dir.list()!!.size) }
}
