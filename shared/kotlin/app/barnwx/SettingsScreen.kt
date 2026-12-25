package app.barnwx

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

private fun backupName() = "barnwx-${LocalDate.now(zone)}.csv.xz"

/** Settings: theme, backup and restore. [changed] is called after an import added readings. */
@Composable
fun DataScreen(db: Db, readings: Long, changed: () -> Unit) {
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
    val files = rememberFiles(
        onSave = { out -> work("Saving") { "Saved ${out().use { Store.export(db.sql, it) }} readings" } },
        onOpen = { from ->
            work("Importing") {
                val n = from().use { Store.import(db.sql, it) }
                scope.launch { themeChoice = Settings.get(db.sql, "theme") ?: "auto"; if (n > 0) changed() }
                if (n > 0) "Added $n readings" else "Nothing new: every reading in that file is already stored"
            }
        })

    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Theme", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        themes.forEach { (value, name) ->
            Row(Modifier.fillMaxWidth().selectable(themeChoice == value) { themeChoice = value; Settings.set(db.sql, "theme", value) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = themeChoice == value, onClick = null)
                Text("  $name", color = c.ink, fontSize = 15.sp)
            }
        }
        Text("Your data", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Text("$readings readings stored on this $deviceName. Keep a backup somewhere else. A backup holds the readings and your settings, never API keys.", color = c.soft, fontSize = 13.sp)
        files.share?.let { share ->
            Button(onClick = { work("Preparing the backup") { "Backup of ${share(backupName()) { Store.export(db.sql, it) }} readings ready to share" } }, enabled = !busy) { Text("Share backup") }
        }
        Button(onClick = { files.save(backupName()) }, enabled = !busy) { Text("Save backup to a file") }
        Button(onClick = { files.open() }, enabled = !busy) { Text("Import a backup") }
        Text("Import adds readings that are missing and never changes stored ones.", color = c.soft, fontSize = 12.sp)
        if (said.isNotEmpty()) Text(said, color = c.ink, fontSize = 14.sp)
    }
}
