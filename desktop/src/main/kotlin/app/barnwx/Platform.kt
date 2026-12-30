package app.barnwx

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.v2.ScrollbarAdapter
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import androidx.compose.ui.graphics.asSkiaBitmap
import java.io.InputStream
import java.io.OutputStream
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

const val deviceName = "computer"
const val followName = "Follow system"
private val verbose = System.getenv("BARNWX_BENCH") != null
fun logBench(s: String) { if (verbose) println("BENCH $s") }

const val watchNote = "A notification when a sensor passes a limit, or rises or falls fast. On a computer only while BarnWX is open; on a phone with the app closed too."
@Composable fun NotesBlocked() {}
const val nowNotes = false
@Composable fun NowNoteChoice(db: Sql) {}          // phones only

/** Linux has a program for it; elsewhere it goes through an icon that is there for as long as the message. */
private fun notice(n: Watch.Note) { try {
    if ("Linux" in System.getProperty("os.name")) { ProcessBuilder("notify-send", "--app-name=BarnWX", "--", n.title, n.text).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start(); return }
    if (!java.awt.SystemTray.isSupported()) return
    val tray = java.awt.SystemTray.getSystemTray(); val icon = java.awt.TrayIcon(javax.imageio.ImageIO.read(ComputerPlace::class.java.getResource("/icon.png")), "BarnWX").apply { isImageAutoSize = true }
    tray.add(icon); icon.displayMessage(n.title, n.text, java.awt.TrayIcon.MessageType.INFO); Thread { Thread.sleep(20_000); tray.remove(icon) }.apply { isDaemon = true }.start()
} catch (e: Exception) { logBench("notification: ${e.message}") } }          // the front page shows it as well

/** The scroll bar beside every page. */
val barRoom = 14.dp
@Composable fun BoxScope.Bar(s: ScrollState) = Bar(rememberScrollbarAdapter(s))
@Composable fun BoxScope.Bar(s: LazyListState) = Bar(rememberScrollbarAdapter(s))
@Composable fun BoxScope.Bar(s: LazyGridState) = Bar(rememberScrollbarAdapter(s))
@Composable private fun BoxScope.Bar(a: ScrollbarAdapter) {
    val c = look()
    VerticalScrollbar(a, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), style = ScrollbarStyle(48.dp, 9.dp, RoundedCornerShape(5.dp), 200, c.mute, c.soft))
}

/** What Escape does: the newest handler on screen wins, as with the back button on a phone. */
private val backs = ArrayList<State<() -> Unit>>()
fun goBack(): Boolean = backs.lastOrNull()?.let { it.value(); true } ?: false

@Composable
fun Back(go: () -> Unit) {
    val now = rememberUpdatedState(go)
    DisposableEffect(Unit) { backs += now; onDispose { backs -= now } }
}

@Composable
fun rememberFiles(csv: Boolean = false, onSave: (Saving) -> Unit, onOpen: (() -> InputStream) -> Unit): Files {
    fun ask(title: String, mode: Int, name: String?): File? {
        val d = FileDialog(null as Frame?, title, mode).apply { file = name; isVisible = true }
        return d.file?.let { File(d.directory, it) }
    }
    return Files(null,
        { name -> ask(if (csv) "Save CSV" else "Save backup", FileDialog.SAVE, name)?.let { f -> val part = File("${f.path}.part"); onSave(Saving({ part.outputStream() }, { part.inputStream() }, { java.nio.file.Files.move(part.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }, { part.delete() })) } },
        { ask("Import a backup", FileDialog.LOAD, null)?.let { f -> onOpen { f.inputStream() } } })
}

/** Saves a picture where the user says. */
@Composable
fun rememberGive(): suspend (String, ByteArray) -> Unit = { name, data ->
    val d = FileDialog(null as Frame?, if (name.endsWith(".png")) "Save picture" else "Save station check", FileDialog.SAVE).apply { file = name; isVisible = true }
    d.file?.let { File(d.directory, it).writeBytes(data) }
}

/** A picture as the bytes of a PNG file. */
fun androidx.compose.ui.graphics.ImageBitmap.png(): ByteArray = org.jetbrains.skia.Image.makeFromBitmap(asSkiaBitmap()).encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes

const val updateWord = "Open the download page"

/** A packaged copy is told its version when it is built (desktop/build.gradle.kts); one run from the source has none. */
@Composable
fun installed(): Installed? = remember { System.getProperty("barnwx.version")?.let { v -> val alpha = System.getProperty("barnwx.alpha")?.toIntOrNull(); (alpha ?: Updates.code(v))?.let { Installed(it, v, alpha != null) } } }

/** The installer or the zip is the user's to choose. */
@Composable
fun rememberUpdate(): suspend (Updates.Build) -> Unit { val links = androidx.compose.ui.platform.LocalUriHandler.current
    return { b -> try { links.openUri(b.page) } catch (e: Exception) { Updates.said = "The page is ${b.page}" } } }

/** The database in the user's data folder (or BARNWX_HOME), seeded from the file prep_db.py makes; run that again and the next start adds what is new. */
class ComputerPlace(at: File? = null) : Place {
    private val home = System.getProperty("user.home")
    private val dir = at ?: File(System.getenv("BARNWX_HOME") ?: when {
        "Mac" in System.getProperty("os.name") -> "$home/Library/Application Support/BarnWX"
        "Windows" in System.getProperty("os.name") -> "${System.getenv("APPDATA") ?: home}/BarnWX"
        else -> "${System.getenv("XDG_DATA_HOME")?.ifEmpty { null } ?: "$home/.local/share"}/barnwx"
    })
    init { dir.mkdirs() }
    private val from = (System.getenv("BARNWX_SEED") ?: System.getProperty("barnwx.seed"))?.let(::File)?.takeIf { at == null && it.isFile }
    override val db = File(dir, "barnwx.db")
    override val scratch = File(dir, "seed.tmp.db")
    override val stamp = from?.lastModified()?.toString()
    override fun seed(to: File) { from!!.copyTo(to, overwrite = true) }
    override fun tell(notes: List<Watch.Note>) = notes.forEach(::notice)
    override fun connect(f: File): Sql {
        f.createNewFile(); f.setReadable(false, false); f.setReadable(true, true)          // it can hold the API keys: for this user only
        return ComputerSql(DriverManager.getConnection("jdbc:sqlite:${f.path}"))
    }
}

/** One connection, one user at a time. */
internal class ComputerSql(private val c: Connection) : Sql {
    init { c.createStatement().use { it.execute("PRAGMA busy_timeout = 20000") } }          // a second window waits for the first
    @Synchronized override fun close() = c.close()
    private class ComputerRows(private val r: ResultSet, private val counted: () -> Int) : Rows {
        override val count by lazy { counted() }
        override fun next() = r.next()
        override fun isNull(i: Int) = r.getObject(i + 1) == null
        override fun getLong(i: Int) = r.getLong(i + 1)
        override fun getInt(i: Int) = r.getInt(i + 1)
        override fun getFloat(i: Int) = r.getFloat(i + 1)
        override fun getString(i: Int): String = r.getString(i + 1)
    }
    private fun <T> rows(sql: String, args: Array<out Any?>, read: (ResultSet) -> T): T =
        c.prepareStatement(sql).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeQuery().use(read) }

    @Synchronized
    override fun <T> query(sql: String, vararg args: Any, read: (Rows) -> T): T =
        rows(sql, args) { r -> read(ComputerRows(r) { rows("SELECT COUNT(*) FROM ($sql)", args) { it.next(); it.getInt(1) } }) }

    @Synchronized
    override fun exec(sql: String, vararg args: Any?) { c.prepareStatement(sql).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.execute() } }

    override fun insert(sql: String) = object : Insert {
        val st = c.prepareStatement(sql)
        override fun clear() = st.clearParameters()
        override fun bind(i: Int, v: Long) = st.setLong(i, v)
        override fun run() = st.executeUpdate() > 0
        override fun close() = st.close()
    }

    @Synchronized
    override fun <T> transaction(block: () -> T): T {
        c.autoCommit = false
        try { return block().also { c.commit() } } catch (e: Throwable) { c.rollback(); throw e } finally { c.autoCommit = true }
    }
}
