package app.barnwx

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.PasswordVisualTransformation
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

/** When the last backup was made. Whether a shared one was really kept somewhere cannot be known. */
object Backup {
    fun made(db: Sql) = Settings.set(db, "backup_at", "${System.currentTimeMillis() / 1000}")
    fun last(db: Sql): Long? = Settings.get(db, "backup_at")?.toLongOrNull()
    /** A reminder once there is a month of days and none was made in the last 30. */
    fun due(db: Sql, days: Int): String? {
        if (days < 30) return null
        val at = last(db) ?: return "No backup of your readings yet. Make one in Settings"
        val old = (System.currentTimeMillis() / 1000 - at) / 86400
        return if (old > 30) "The last backup is $old days old. Make a new one in Settings" else null
    }
}

/** Settings: theme, live readings, sensor names, backup and restore. [changed] is called after an import added readings. */
@Composable
fun DataScreen(db: Db, readings: Long, seen: Set<Field>, changed: () -> Unit) {
    val scope = rememberCoroutineScope()
    val c = look()
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf("") }

    fun work(doing: String, block: () -> String) {
        busy = true; said = doing
        scope.launch {
            said = withContext(Dispatchers.IO) { runCatching(block).getOrElse { "Failed: ${it.why}" } }
            busy = false
        }
    }
    val files = rememberFiles(
        onSave = { to -> work("Saving") { try {
            val n = to.write().use { Store.export(db.sql, it) }; val b = try { to.read() } catch (e: Exception) { null }
            if (b != null) try { check(b.use { Store.check(it) } == n) } catch (e: Exception) { throw java.io.IOException("the file was written but does not read back whole. Save it again, or somewhere else") }
            to.keep(); Backup.made(db.sql); if (b != null) "Saved $n readings, and the file reads back whole" else "Saved $n readings; the file could not be opened again to check it" } catch (e: Throwable) { to.drop(); throw e } } },
        onOpen = { from ->
            work("Importing") {
                val got = from().use { Store.import(db.sql, it) }; val n = got.new
                scope.launch { var marks = false; themeChoice = Settings.get(db.sql, "theme") ?: "auto"; Units.load(db.sql); Names.load(db.sql); Places.load(db.sql); Watch.load(db.sql); Cards.load(db.sql); GraphPicks.load(db.sql); NowNote.load(db.sql); if (Watch.rules.isNotEmpty()) Watch.touched(); withContext(Dispatchers.IO) { Climate.load(db.sql); Area.load(db.sql); Today.load(db.sql); val had = Gauge.spans; Gauge.load(db.sql); marks = Gauge.spans != had }; if (n > 0 || marks) changed(); if (withContext(Dispatchers.IO) { Airport.home(db.sql) } != null) Live.asked++ }
                val cut = got.cut?.let { "That file is cut short: it could be read up to ${Daily.dayOf(it, zone).format(dayName)}, ${clockTime(it)}. For the rest, make a new backup and import that too. " } ?: ""
                cut + if (n > 0) "Added $n readings" else "Nothing new: every reading in ${if (cut.isEmpty()) "that file" else "that part"} is already stored"
            }
        })

    val some = readings > 0
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (!some) Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { Keys(db, true, changed) }          // at the first start this comes before all else
        else Section("Live readings", remember(Live.asked) { Airport.home(db.sql) }?.name ?: if (!remember(Live.asked) { Live.keyed(db.sql) }) "No keys yet" else if (Live.choices.isNotEmpty()) "Choose your station" else if (Live.busy) "Updating" else Live.said.ifEmpty { "Waiting for the first update" }) { Keys(db, false, changed) }
        if (some) Section("Your alerts", when (Watch.rules.size) { 0 -> "None"; 1 -> "1 alert"; else -> "${Watch.rules.size} alerts" } + Watch.rules.count { Watch.states[it.id]?.on == true }.let { if (it > 0) ", $it true now" else "" }) { WatchChoice(db, seen) }
        if (some && nowNotes) Section("Weather in a notification", if (NowNote.on) "On" else "Off") { NowNoteChoice(db.sql) }
        if (Unused.list.isNotEmpty()) Section("New or unreadable values", "${Unused.list.size} not stored", first = true, color = c.s2) {
            Text("These arrived but could not be stored. Report one that BarnWX should know at github.com/intelati26/BarnWX.", color = c.soft, fontSize = 13.sp)
            Unused.list.forEach { Text("${it.text}, last on ${Daily.dayOf(it.t, zone).format(dayName)} at ${clockTime(it.t)}", color = c.ink, fontSize = 13.sp) }
        }
        val ids = Names.ids(seen); val anywhere = Places.ids(seen)
        if (ids.isNotEmpty() || anywhere.isNotEmpty()) Section("Sensors", "Their names" + if (anywhere.isEmpty()) "" else ", and which are indoors") {
            Text("Name them" + (if (anywhere.isEmpty()) "." else ", and say which are inside the house: those are shown under Indoors, apart from the weather."), color = c.soft, fontSize = 13.sp)
            ids.forEach { id -> OutlinedTextField(Names.given(id), { Names.set(db.sql, id, it.take(24)) }, Modifier.fillMaxWidth(), label = { Text(Names.plain(id)) }, singleLine = true); if (id in anywhere) PlaceChoice(db, id) }
            if (Places.METER in anywhere) { Text("CO\u2082 meter", color = c.ink, fontSize = 15.sp); PlaceChoice(db, Places.METER) }
        }
        Section("Theme", themes.firstOrNull { it.first == themeChoice }?.second.orEmpty()) { Column { themes.forEach { (value, name) ->
            Row(Modifier.fillMaxWidth().selectable(themeChoice == value) { themeChoice = value; Settings.set(db.sql, "theme", value) }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = themeChoice == value, onClick = null)
                Text("  $name", color = c.ink, fontSize = 15.sp)
            }
        } } }
        Section("Units", Units.groups.joinToString(", ") { it.now.name }) { UnitsChoice(db.sql, changed) }
        Section("Climate average", Climate.normals?.name ?: "No station chosen") { ClimateChoice(db) }
        Section("Compare with the area", if (Area.on) Area.said.ifEmpty { "On" } else "Off") { AreaChoice(db) }
        Section("Nearby stations", if (Neighbors.ready) "On" else "Off, needs a key") { NeighborsChoice(db.sql) }
        if (Today.on) Alerts.zone?.let { z -> Section("Weather alerts", z.name) { ZoneChoice(db) } }
        val backup = remember(said) { Backup.last(db.sql)?.let { "Last backup: ${Daily.dayOf(it, zone).format(dayName)}" } ?: "No backup made yet" }
        Section("Your data", if (said.isNotEmpty()) said else backup, first = !some) {
            Text("$readings readings stored on this $deviceName. Keep a backup somewhere else. A backup holds the readings and your settings, never API keys.", color = c.soft, fontSize = 13.sp)
            Text(backup, color = c.ink, fontSize = 13.sp)
            files.share?.let { share ->
                Button(onClick = { work("Preparing the backup") { "Backup of ${share(backupName()) { Store.export(db.sql, it) }.also { Backup.made(db.sql) }} readings ready to share" } }, enabled = !busy) { Text("Share backup") }
            }
            Button(onClick = { files.save(backupName()) }, enabled = !busy) { Text("Save backup to a file") }
            Button(onClick = { files.open() }, enabled = !busy) { Text("Import a backup") }
            Text("Import adds readings that are missing and never changes stored ones.", color = c.soft, fontSize = 12.sp)
            if (said.isNotEmpty()) Text(said, color = c.ink, fontSize = 14.sp)
        }
        if (some) Section("CSV for a spreadsheet", "Every reading, or each day, week, month or year") { CsvChoice(db) }
        installed()?.let { v -> Section("Updates", if (Updates.found != null) "A new version is ready" else "Build ${v.code}", first = Updates.found != null) { UpdateChoice(db.sql) } }
    }
}

/** Outdoors or indoors, for one sensor. */
@Composable
private fun PlaceChoice(db: Db, id: String) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    listOf(false to "Outdoors", true to "Indoors").forEach { (inside, name) -> val on = Places.indoors(id) == inside
        Row(Modifier.selectable(on) { Places.set(db.sql, id, inside) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(selected = on, onClick = null); Text("  $name", color = look().ink, fontSize = 15.sp) } }
}

/** Which of the account's stations is kept here. [empty]: no readings are stored yet. */
@Composable
private fun StationChoice(db: Db, empty: Boolean) {
    val c = look(); val scope = rememberCoroutineScope(); val all = Live.choices; var id by remember(all) { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    Text("Your keys have ${all.size} stations. Which one is it?", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    all.forEach { s -> val on = s.id == id
        Row(Modifier.fillMaxWidth().selectable(on, role = androidx.compose.ui.semantics.Role.RadioButton) { id = s.id }.heightIn(min = 48.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) { RadioButton(selected = on, onClick = null)
            Column(Modifier.padding(start = 12.dp)) { Text(s.name, color = c.ink, fontSize = 15.sp)
                Text(listOfNotNull(s.town.ifEmpty { null }, if (s.temp.isNaN()) null else Show.TEMP(s.temp, 1), s.t?.let { "${Daily.dayOf(it, zone).format(dayName)}, ${clockTime(it)}" } ?: "no reports").joinToString(" \u00B7 "), color = c.soft, fontSize = 13.sp) } } }
    Text(if (empty) "BarnWX keeps the readings of one station. To change it later, start again with an empty app." else "Choose the one the readings stored here came from. Those of two stations cannot be told apart afterwards.", color = if (empty) c.soft else c.s2, fontSize = 13.sp)
    Button({ all.firstOrNull { it.id == id }?.let { s -> busy = true; scope.launch { try { Live.choose(db.sql, s) } finally { busy = false } } } }, enabled = id != null && !busy) { Text("Use this station") }
}

/** Where the readings come from, and what the last update did. An airport can only be chosen while [empty]. */
@Composable
private fun Keys(db: Db, empty: Boolean, changed: () -> Unit) {
    val c = look()
    val airport = remember(Live.asked) { Airport.home(db.sql) }; val ready = remember(Live.asked) { Live.keyed(db.sql) }
    if (empty) Text("Your station", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    if (airport != null) { AirportHome(db, airport, changed); return }
    var public by remember { mutableStateOf(false) }
    if (empty && !ready) { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Choice("My Ambient station", !public) { public = false }; Choice("An airport near me", public) { public = true } }; if (public) { AirportChoice(db); return } }
    if (ready) {
        if (Live.choices.isNotEmpty()) { StationChoice(db, empty); Button(onClick = { Live.forgetKeys(db.sql) }, enabled = !Live.busy) { Text("Remove keys") }; return }
        remember(Live.asked) { Live.stationName(db.sql) }?.let { Text("Station: $it", color = c.ink, fontSize = 14.sp) }
        Text(if (Live.busy) "Updating" else Live.said.ifEmpty { "Waiting for the first update" } + if (Live.left > 0) ". ${Live.left} older days still to fill in; this goes on while the app is open" else "", color = c.ink, fontSize = 14.sp)
        Text("${if (Live.streaming) "Live: each reading is shown as the station sends it, up to one a minute. " else ""}While the app is open it looks for new readings every 5 minutes, stores them, and fills in whatever it missed. The keys stay on this $deviceName.", color = c.soft, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { Live.asked++ }, enabled = !Live.busy) { Text("Update now") }
            Button(onClick = { Live.forgetKeys(db.sql) }, enabled = !Live.busy) { Text("Remove keys") }
        }
    } else {
        var api by remember { mutableStateOf("") }; var app by remember { mutableStateOf("") }
        Text("Add both keys from your account page at ambientweather.net to keep the readings current. They stay on this $deviceName and are sent only to Ambient.", color = c.soft, fontSize = 13.sp)
        OutlinedTextField(api, { api = it }, Modifier.fillMaxWidth(), label = { Text("API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        OutlinedTextField(app, { app = it }, Modifier.fillMaxWidth(), label = { Text("Application key") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        Button(onClick = { Live.setKeys(db.sql, api, app) }, enabled = api.isNotBlank() && app.isNotBlank()) { Text("Save keys") }
    }
}
