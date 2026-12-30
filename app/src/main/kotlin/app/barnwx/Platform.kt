package app.barnwx

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.File
import java.io.InputStream
import java.io.OutputStream

const val deviceName = "phone"
const val followName = "Follow phone"
fun logBench(s: String) { Log.i("BENCH", s) }

const val watchNote = "A notification when a sensor passes a limit, or rises or falls fast. With the app closed it looks about every 15 minutes, as often as Android allows; Android may wait longer to save power."
/** Says so when Android keeps the notifications back. */
@Composable fun NotesBlocked() {
    val context = LocalContext.current; val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current; var off by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(owner) { owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { off = !Notes.allowed(context) } }
    if (off) androidx.compose.material3.TextButton({ context.startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)) }) { androidx.compose.material3.Text("Android does not let BarnWX show notifications. Open its settings") }
}

const val nowNotes = true
/** The notification with the current weather, on or off. */
@Composable fun NowNoteChoice(db: Sql) {
    val c = look(); val context = LocalContext.current.applicationContext
    androidx.compose.material3.Text("The temperature in the status bar, and what it feels like, humidity, wind and today's rain in a silent notification. About once a minute while the app is open; with it closed about every 15 minutes, as often as Android allows, and later when it saves power.", color = c.soft, fontSize = 13.sp)
    androidx.compose.material3.Button({ NowNote.set(db, !NowNote.on); Thread { Widget.draw(context) }.start() }) { androidx.compose.material3.Text(if (NowNote.on) "Turn off" else "Turn on") }
    if (NowNote.on) NotesBlocked()
}

/** Phones show how far a page is scrolled by themselves. */
val barRoom = 0.dp
@Composable fun BoxScope.Bar(s: ScrollState) {}
@Composable fun BoxScope.Bar(s: LazyListState) {}
@Composable fun BoxScope.Bar(s: LazyGridState) {}

@Composable
fun Back(go: () -> Unit) = BackHandler(onBack = go)

@Composable
fun rememberFiles(csv: Boolean = false, onSave: (Saving) -> Unit, onOpen: (() -> InputStream) -> Unit): Files {
    val context = LocalContext.current.applicationContext
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(if (csv) "text/csv" else "application/x-xz")) { uri ->
        if (uri != null) onSave(Saving({ context.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("the phone could not write that file") },
            { context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("the phone could not open that file") }))
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onOpen { context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("the phone could not open that file") }
    }
    return Files({ name, write -> share(context, name, write) }, { save.launch(it) }, { open.launch(arrayOf("*/*")) })
}

/** Hands a picture to another app: its name, and the file whole. */
@Composable
fun rememberGive(): suspend (String, ByteArray) -> Unit {
    val context = LocalContext.current.applicationContext
    return { name, data ->
        val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { File(outbox(context), name).apply { writeBytes(data) } }
        if (name.endsWith(".png")) give(context, f, "image/png", "Share picture") else give(context, f, "image/svg+xml", "Share station check")
    }
}
/** A picture as the bytes of a PNG file. */
fun androidx.compose.ui.graphics.ImageBitmap.png(): ByteArray { val b = asAndroidBitmap().let { if (it.config == android.graphics.Bitmap.Config.HARDWARE) it.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else it }
    return java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }

/** The folder of files on their way to other apps. One may still be reading what was shared before: it is left for a day, and one of the same name is replaced whole. */
private fun outbox(context: Context) = File(context.cacheDir, "backup").apply { mkdirs(); listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() } }

private fun give(context: Context, f: File, type: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(context, "${context.packageName}.files", f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun share(context: Context, name: String, write: (OutputStream) -> Int): Int {
    val csv = name.endsWith(".csv"); val dir = outbox(context); val f = File(dir, name); val part = File(dir, "$name.part")
    val n = try { part.outputStream().use(write).also { n -> val back = part.inputStream().use { if (csv) Csv.check(it) else Store.check(it) }; if (csv && back != n) throw java.io.IOException("the file does not read back whole") } } catch (e: Exception) { part.delete(); throw e }
    if (!part.renameTo(f)) throw java.io.IOException("the file could not be stored")
    if (csv) give(context, f, "text/csv", "Share CSV") else give(context, f, "application/x-xz", "Share backup")
    return n
}

/** The database in the app's own files, seeded from the one in the APK if there is one. */
class PhonePlace(private val context: Context) : Place {
    override val db = File(context.filesDir, "barnwx.db")
    override val scratch = File(context.cacheDir, "seed.db")
    override val stamp = if ("seed.db" in context.assets.list("").orEmpty()) context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString() else null
    override fun seed(to: File) { context.assets.open("seed.db").use { i -> to.outputStream().use { o -> i.copyTo(o, 1 shl 16) } } }
    override fun updated() { Thread { Widget.draw(context) }.start() }
    override fun downloading() = Download.start(context)
    override fun watching() { Thread { Widget.draw(context) }.start() }
    override fun tell(notes: List<Watch.Note>) = Notes.show(context, notes)
    override fun connect(f: File): Sql = PhoneSql(SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY,
        { logBench("the database is damaged") }))          // Android's own answer to a damaged file is to delete it
}

private class PhoneSql(private val db: SQLiteDatabase) : Sql {
    override fun close() = db.close()
    private class PhoneRows(private val c: Cursor) : Rows {
        override val count get() = c.count
        override fun next() = c.moveToNext()
        override fun isNull(i: Int) = c.isNull(i)
        override fun getLong(i: Int) = c.getLong(i)
        override fun getInt(i: Int) = c.getInt(i)
        override fun getFloat(i: Int) = c.getFloat(i)
        override fun getString(i: Int): String = c.getString(i)
    }
    override fun <T> query(sql: String, vararg args: Any, read: (Rows) -> T): T = db.rawQuery(sql, Array(args.size) { args[it].toString() }).use { read(PhoneRows(it)) }
    override fun exec(sql: String, vararg args: Any?) = db.execSQL(sql, args)
    override fun insert(sql: String) = object : Insert {
        val st = db.compileStatement(sql)
        override fun clear() = st.clearBindings()
        override fun bind(i: Int, v: Long) = st.bindLong(i, v)
        override fun run() = st.executeInsert() != -1L
        override fun close() = st.close()
    }
    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try { return block().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }
}
