package app.barnwx

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

private fun backupName() = "barnwx-${LocalDate.now(zone)}.csv.xz"

private fun share(context: Context, db: Db): Int {
    val dir = File(context.cacheDir, "backup").apply { deleteRecursively(); mkdirs() }
    val f = File(dir, backupName())
    val n = Store.export(db.sql, f.outputStream())
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
    val send = Intent(Intent.ACTION_SEND).setType("application/x-xz").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share backup").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return n
}

/** Settings: theme, backup and restore. [changed] is called after an import added readings. */
@Composable
fun DataScreen(db: Db, readings: Long, changed: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val c = look()
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf("") }

    fun work(doing: String, block: () -> String) {
        busy = true; said = doing
        scope.launch {
            said = withContext(Dispatchers.IO) { runCatching(block).getOrElse { "Failed: ${it.message}" } }
            busy = false
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-xz")) { uri ->
        if (uri != null) work("Saving") { "Saved ${context.contentResolver.openOutputStream(uri, "wt")!!.use { Store.export(db.sql, it) }} readings" }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) work("Importing") {
            val n = context.contentResolver.openInputStream(uri)!!.use { Store.import(db.sql, it) }
            scope.launch { themeChoice = Settings.get(db.sql, "theme") ?: "auto"; if (n > 0) changed() }
            if (n > 0) "Added $n readings" else "Nothing new: every reading in that file is already stored"
        }
    }

    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Theme", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        themes.forEach { (value, name) ->
            Row(Modifier.fillMaxWidth().selectable(themeChoice == value) { themeChoice = value; Settings.set(db.sql, "theme", value) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = themeChoice == value, onClick = null)
                Text("  $name", color = c.ink, fontSize = 15.sp)
            }
        }
        Text("Your data", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Text("$readings readings stored on this phone. Uninstalling the app deletes them, so keep a backup somewhere else. A backup holds the readings and your settings, never API keys.", color = c.soft, fontSize = 13.sp)
        Button(onClick = { work("Preparing the backup") { "Backup of ${share(context, db)} readings ready to share" } }, enabled = !busy) { Text("Share backup") }
        Button(onClick = { save.launch(backupName()) }, enabled = !busy) { Text("Save backup to a file") }
        Button(onClick = { open.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Import a backup") }
        Text("Import adds readings that are missing and never changes stored ones.", color = c.soft, fontSize = 12.sp)
        if (said.isNotEmpty()) Text(said, color = c.ink, fontSize = 14.sp)
    }
}
