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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.File
import java.io.InputStream
import java.io.OutputStream

const val deviceName = "phone"
const val followName = "Follow phone"
fun logBench(s: String) { Log.i("BENCH", s) }

/** Phones show how far a page is scrolled by themselves. */
val barRoom = 0.dp
@Composable fun BoxScope.Bar(s: ScrollState) {}
@Composable fun BoxScope.Bar(s: LazyListState) {}
@Composable fun BoxScope.Bar(s: LazyGridState) {}

@Composable
fun Back(go: () -> Unit) = BackHandler(onBack = go)

@Composable
fun rememberFiles(onSave: (() -> OutputStream, () -> InputStream) -> Unit, onOpen: (() -> InputStream) -> Unit): Files {
    val context = LocalContext.current.applicationContext
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-xz")) { uri ->
        if (uri != null) onSave({ context.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("the phone could not write that file") },
            { context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("the phone could not open that file") })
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
        val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { File(context.cacheDir, "backup").apply { mkdirs(); listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() } }.let { File(it, name) }.apply { writeBytes(data) } }
        val send = Intent(Intent.ACTION_SEND).setType("image/svg+xml").putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(context, "${context.packageName}.files", f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share station check").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun share(context: Context, name: String, write: (OutputStream) -> Int): Int {
    val dir = File(context.cacheDir, "backup").apply { mkdirs() }
    // another app may still be reading the one shared before: it is left for a day, and one of the same name is replaced whole
    dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() }
    val f = File(dir, name); val part = File(dir, "$name.part")
    val n = try { part.outputStream().use(write).also { Store.check(part.inputStream()) } } catch (e: Exception) { part.delete(); throw e }
    if (!part.renameTo(f)) throw java.io.IOException("the backup could not be stored")
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
    val send = Intent(Intent.ACTION_SEND).setType("application/x-xz").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share backup").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
    override fun connect(f: File): Sql = PhoneSql(SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY))
}

private class PhoneSql(private val db: SQLiteDatabase) : Sql {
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
