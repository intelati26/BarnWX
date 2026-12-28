package app.barnwx

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

/** This copy of the app: its number, which is what is compared, its name, and whether it is the alpha. Each platform's installed() gives it, or null for a copy that is not from a release. */
class Installed(val code: Int, val name: String, val alpha: Boolean)

/**
 * Newer versions, from the project's releases on GitHub, as in simplemodelviewer: the alpha looks at the one rolling "alpha" release, the released app at the newest "v" one.
 * Two alphas have the same name, so the numbers are compared. latest.json beside the downloads has the number, the checksum and what changed (.github/scripts/release_info.py).
 * The phone downloads and installs it; Android only lets it replace the app when it is signed with the same key. A computer opens the page.
 */
object Updates {
    /** [url] is the phone's file, null when the release has none; [page] is the release for people. */
    class Build(val code: Int, val name: String, val url: String?, val page: String, val sha: String?, val changes: List<String>)

    private const val API = "https://api.github.com/repos/intelati26/BarnWX/releases"
    private const val PAGE = "https://github.com/intelati26/BarnWX/releases"
    private const val OFF = "updates_off"
    private const val DAY = 86400L

    /** The newer version there is, if any. */
    var found by mutableStateOf<Build?>(null)
        private set
    var said by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set
    /** How much of the download is here, 0 to 1; null when none is under way. */
    var part by mutableStateOf<Float?>(null)
        private set

    /** The number of a released version, worked out from its name as in app/build.gradle.kts: 0.1.0 is 100,990, and a hotfix 0.1.0.1 is 100,991. */
    fun code(name: String): Int? {
        val n = name.removePrefix("v").split('.').map { it.toIntOrNull()?.takeIf { x -> x in 0..99 } ?: return null }
        return if (n.size !in 3..4 || n.getOrElse(3) { 0 } > 9) null else (n[0] * 1_000_000 + n[1] * 10_000 + n[2] * 100 + 99) * 10 + n.getOrElse(3) { 0 }
    }

    private fun JsonObject.text(k: String) = (get(k) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.file(ok: (String) -> Boolean) = (get("assets") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.firstOrNull { ok(it.text("name").orEmpty()) }

    /** Of GitHub's list, the published "v" release with the highest number. */
    fun newest(all: JsonArray): JsonObject? = all.mapNotNull { it as? JsonObject }.filter { it.text("draft") != "true" && it.text("tag_name").orEmpty().startsWith("v") && code(it.text("tag_name")!!) != null }.maxByOrNull { code(it.text("tag_name")!!)!! }

    /** A release and its latest.json as a build. One from before that file existed has its number in its title or tag; GitHub works out a checksum of its own. */
    fun read(release: JsonObject, info: JsonObject?): Build? {
        val tag = release.text("tag_name") ?: return null; val apk = release.file { it.endsWith(".apk") }
        val code = (info?.get("versionCode") as? JsonPrimitive)?.intOrNull ?: Regex("""build (\d+)""").find(release.text("name").orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: code(tag) ?: return null
        val sha = info?.text("sha256") ?: apk?.text("digest")?.removePrefix("sha256:")
        return Build(code, info?.text("versionName") ?: tag.removePrefix("v"), apk?.text("browser_download_url"), "$PAGE/tag/$tag", sha?.takeIf { it.length == 64 }, (info?.get("changes") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
    }

    private fun <T> get(url: String, use: (HttpURLConnection) -> T): T? {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try { c.connectTimeout = 15_000; c.readTimeout = 60_000; c.setRequestProperty("User-Agent", "weather-app")
            return when (val n = c.responseCode) { 200 -> use(c); 404 -> null; 403, 429 -> throw IOException("GitHub is limiting requests"); else -> throw IOException("GitHub answered with error $n") }
        } finally { c.disconnect() }
    }
    private fun json(url: String): JsonElement? = get(url) { c -> Json.parseToJsonElement(c.inputStream.bufferedReader().use { it.readText() }) }

    /** The newest build there is; null when nothing is released. */
    fun latest(alpha: Boolean, api: String = API): Build? {
        val r = (if (alpha) json("$api/tags/alpha") as? JsonObject else (json("$api?per_page=15") as? JsonArray)?.let(::newest)) ?: return null
        return read(r, r.file { it == "latest.json" }?.text("browser_download_url")?.let(::json) as? JsonObject)
    }

    /** Looks now, and says what it found. */
    suspend fun check(db: Sql, mine: Installed) {
        if (busy) return
        busy = true; said = "Looking"; val now = System.currentTimeMillis() / 1000
        try {
            val b = withContext(Dispatchers.IO) { latest(mine.alpha) }; found = b?.takeIf { it.code > mine.code }
            said = if (found != null) "" else if (b == null) "Nothing is released yet" else "Up to date, checked at ${clockTime(now)}"
            // one that waits is looked for again at the next start, so that it is not forgotten for a day
            if (found == null) withContext(Dispatchers.IO) { db.put("meta", "REPLACE", "k" to "updates_at", "v" to "$now") }
        } catch (e: Exception) { said = "Could not look for an update: ${e.real().why}" } finally { busy = false }
    }

    fun wanted(db: Sql) = Settings.get(db, OFF) != "yes"
    fun turn(db: Sql, on: Boolean) = if (on) Settings.remove(db, OFF) else Settings.set(db, OFF, "yes")

    private var asked = 0L
    /** Looks once a day while the app can be seen, unless that is turned off. */
    @Composable
    fun Keep(db: Sql) {
        val mine = installed() ?: return; val owner = LocalLifecycleOwner.current
        LaunchedEffect(db, owner) { owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = System.currentTimeMillis() / 1000
                val due = withContext(Dispatchers.IO) { wanted(db) && now - (db.query("SELECT v FROM meta WHERE k = 'updates_at'") { if (it.next()) it.getString(0).toLongOrNull() else null } ?: 0) !in 0 until DAY }
                if (due && now - asked !in 0 until DAY && part == null) { check(db, mine); if (said.startsWith("Could not")) said = "" else asked = now }          // a failure nobody asked about is not worth a word
                delay(3600_000)
            }
        } }
    }

    // not tied to a page: turning to another one does not stop it
    private val behind = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    fun install(b: Build, go: suspend (Build) -> Unit) { if (busy) return; busy = true; said = ""
        behind.launch { try { go(b) } catch (e: Exception) { said = "Not updated: ${e.real().why}" } finally { busy = false; part = null } } }

    /** [b]'s file in [dir], whole and with the right checksum. One that is there already, from an install that was called off, is used again; those of other builds go. */
    suspend fun download(b: Build, dir: File): File = withContext(Dispatchers.IO) {
        dir.mkdirs(); val f = File(dir, "update-${b.code}.apk"); dir.listFiles()?.forEach { if (it != f) it.delete() }
        if (f.exists()) { if (b.sha != null && sum(f) == b.sha.lowercase()) return@withContext f; f.delete() }
        val half = File(dir, "${f.name}.part"); part = 0f
        try {
            get(b.url ?: throw IOException("this release has no file for the $deviceName")) { c -> val all = c.contentLengthLong; var n = 0L
                c.inputStream.use { i -> half.outputStream().use { o -> val a = ByteArray(1 shl 16); while (true) { ensureActive(); val k = i.read(a); if (k < 0) break; o.write(a, 0, k); n += k; if (all > 0) part = n.toFloat() / all } } }
                if (all > 0 && n != all) throw IOException("the download was cut short") } ?: throw IOException("the file is gone; look again")
            if (b.sha != null && sum(half) != b.sha.lowercase()) throw IOException("the download does not match its checksum")
            if (!half.renameTo(f)) throw IOException("the download could not be stored"); f
        } finally { half.delete(); part = null }
    }
    private fun sum(f: File): String { val d = MessageDigest.getInstance("SHA-256"); f.inputStream().use { i -> val a = ByteArray(1 shl 16); while (true) { val n = i.read(a); if (n < 0) break; d.update(a, 0, n) } }; return d.digest().joinToString("") { "%02x".format(it) } }
}

/** On the front page, only when there is a newer version. */
@Composable
fun UpdateCard() { val b = Updates.found ?: return; if (installed() == null) return; Card { Offer(b); if (Updates.said.isNotEmpty()) Text(Updates.said, color = look().ink, fontSize = 13.sp) } }

@Composable
private fun Offer(b: Updates.Build) {
    val c = look(); val go = rememberUpdate()
    Text("New version: ${b.name}, build ${b.code}", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    b.changes.take(6).forEach { Text("\u2022 $it", color = c.soft, fontSize = 12.sp) }
    val p = Updates.part
    if (p != null) { LinearProgressIndicator({ p }, Modifier.fillMaxWidth().padding(vertical = 8.dp)); Text("Downloading, ${(p * 100).toInt()}%", color = c.soft, fontSize = 12.sp) }
    else Button({ Updates.install(b, go) }, enabled = !Updates.busy) { Text(updateWord) }
}

/** In Settings: this version, whether to look for newer ones, and to look now. */
@Composable
fun UpdateChoice(db: Sql) {
    val mine = installed() ?: return; val c = look(); val scope = rememberCoroutineScope(); var on by remember { mutableStateOf(Updates.wanted(db)) }
    Text("Updates", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    Text("This is ${mine.name}, build ${mine.code}. New versions come from ${if (mine.alpha) "the alpha release" else "the releases"} on GitHub, which is told nothing about you or your station. An update keeps your readings.", color = c.soft, fontSize = 13.sp)
    Row(verticalAlignment = Alignment.CenterVertically) { Switch(on, { on = it; Updates.turn(db, it) }); Text("  Look once a day", color = c.ink, fontSize = 15.sp) }
    Updates.found?.let { Offer(it) }
    if (Updates.said.isNotEmpty()) Text(Updates.said, color = c.ink, fontSize = 14.sp)
    Button({ scope.launch { Updates.check(db, mine) } }, enabled = !Updates.busy) { Text("Check now") }
}
