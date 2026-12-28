package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.IOException
import java.io.InputStream
import java.time.OffsetDateTime
import java.util.Locale

/** One alert, in effect from [from] until [to]. */
class Alert(val event: String, val from: Long, val to: Long) {
    val cold get() = "Cold" in event
    val warning get() = "Warning" in event
    /** Beside the HeatRisk levels: an advisory like a 2, a warning like a 3. */
    val rank get() = if (warning) 3 else 2
    val color get() = if (cold) (if (warning) Color(0xFF2456C4) else Color(0xFF5AA7E6)) else if (warning) Color(0xFFE22F33) else Color(0xFFF69632)
}

/**
 * Cold and heat alerts of the National Weather Service for the station's zone. Each local office decides what is dangerous there, so the app needs no limits of its own.
 * The zone is looked up once from the position rounded to 0.1 degree; after that only the zone is asked about. Both settings end in _key, so they stay out of backups.
 */
object Alerts {
    const val ZONE = "nws_zone_key"
    const val NAME = "nws_zone_name_key"
    private const val ROOT = "https://api.weather.gov"
    private val events = setOf("Cold Weather Advisory", "Extreme Cold Warning", "Heat Advisory", "Extreme Heat Warning")
    class Zone(val id: String, val name: String)

    var zone by mutableStateOf<Zone?>(null)
        private set
    private var all by mutableStateOf<List<Alert>>(emptyList())

    fun load(db: Sql) { val id = Settings.get(db, ZONE); if (id != zone?.id) all = emptyList(); zone = id?.let { Zone(it, Settings.get(db, NAME) ?: it) } }
    fun choose(db: Sql, z: Zone) { Settings.set(db, ZONE, z.id); Settings.set(db, NAME, z.name); load(db) }

    /** Those in effect now or later today, the gravest first. */
    fun today(now: Long): List<Alert> {
        val night = Daily.dayOf(now, app.barnwx.zone).plusDays(1).atStartOfDay(app.barnwx.zone).toEpochSecond()
        return all.filter { it.to > now && it.from < night }.sortedWith(compareByDescending<Alert> { it.rank }.thenBy { it.from }).distinctBy { it.event }
    }

    fun round(lat: Double, lon: Double) = "%.1f,%.1f".format(Locale.US, lat, lon)

    /** Blocking; call it off the main thread. */
    fun update(db: Sql, lat: Double, lon: Double, fetch: (String) -> InputStream) {
        fun ask(path: String) = fetch(ROOT + path).use { Json.parseToJsonElement(it.reader().readText()).jsonObject }
        val id = Settings.get(db, ZONE) ?: run {
            val url = ask("/points/${round(lat, lon)}")["properties"]!!.jsonObject["forecastZone"]!!.jsonPrimitive.content
            val found = url.substringAfterLast('/')
            if (!Regex("[A-Z]{2}Z\\d{3}").matches(found)) throw IOException("the weather service gave no zone")
            Settings.set(db, NAME, ask("/zones/forecast/$found")["properties"]!!.jsonObject["name"]!!.jsonPrimitive.content); Settings.set(db, ZONE, found); found
        }
        val got = parse(ask("/alerts/active/zone/$id"))
        load(db); all = got
    }

    fun parse(answer: JsonObject): List<Alert> = answer["features"]!!.jsonArray.mapNotNull { f ->
        val p = f.jsonObject["properties"]!!.jsonObject
        fun text(k: String) = (p[k] as? JsonPrimitive)?.contentOrNull
        fun time(vararg k: String) = k.firstNotNullOfOrNull { text(it) }?.let { OffsetDateTime.parse(it).toEpochSecond() }
        val event = text("event")
        if (event !in events || text("status") != "Actual" || text("messageType") == "Cancel") null
        else Alert(event!!, time("onset", "effective") ?: return@mapNotNull null, time("ends", "expires") ?: return@mapNotNull null)
    }

    /** The zones of the same state, for choosing another. */
    fun around(fetch: (String) -> InputStream): List<Zone> = zone?.id?.take(2)?.let { st ->
        fetch("$ROOT/zones?type=forecast&area=$st&include_geometry=false").use { Json.parseToJsonElement(it.reader().readText()).jsonObject }["features"]!!.jsonArray
            .map { it.jsonObject["properties"]!!.jsonObject }.map { Zone(it["id"]!!.jsonPrimitive.content, it["name"]!!.jsonPrimitive.content) }.sortedBy { it.name }
    }.orEmpty()
}

/** "until 11 AM", "from 9 PM", with the day once it is not today. */
fun Alert.whenText(now: Long): String {
    fun at(t: Long) = (if (Daily.dayOf(t, zone) == Daily.dayOf(now, zone)) "" else Daily.dayOf(t, zone).dayOfWeek.name.lowercase().replaceFirstChar(Char::uppercase).take(3) + " ") + if (t % 3600 == 0L) hourName(t) else clockTime(t)
    return if (from > now) "from ${at(from)} to ${at(to)}" else "until ${at(to)}"
}

@Composable
fun AlertLine(a: Alert, r: Readings, now: Long) {
    val c = look()
    Text("${a.event} ${a.whenText(now)}", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    // what the station itself has felt since midnight
    val start = Daily.dayOf(now, zone).atStartOfDay(zone).toEpochSecond(); val f = r.feels10
    val i = f.indices.filter { r.t[it] >= start && !f[it].isNaN() }.let { q -> if (a.cold) q.minByOrNull { f[it] } else q.maxByOrNull { f[it] } }
    if (i != null) Text("Your station today: ${if (a.cold) "coldest" else "hottest"} it has felt is ${Show.TEMP(f[i])}, at ${clockTime(r.t[i])}", color = c.ink, fontSize = 12.sp)
}

/** Which zone the alerts are for. */
@Composable
fun ZoneChoice(db: Db) {
    val z = Alerts.zone
    if (!Today.on || z == null) return
    val c = look(); val scope = rememberCoroutineScope(); var list by remember { mutableStateOf<List<Alerts.Zone>?>(null) }; var find by remember { mutableStateOf("") }; var said by remember { mutableStateOf("") }
    Text("Weather alerts", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    Text("National Weather Service zone: ${z.name} (${z.id})", color = c.ink, fontSize = 14.sp)
    Text("Found from your location rounded to about ${Show.FAR.words(7f)}, so near a boundary it may be the zone next door.", color = c.soft, fontSize = 13.sp)
    val all = list
    if (all == null) Text("Choose another zone", color = c.s1, fontSize = 14.sp, modifier = Modifier.clickable {
        said = "Fetching the zones"; scope.launch { try { list = withContext(Dispatchers.IO) { Alerts.around(Today::fetch) }; said = "" } catch (e: Exception) { said = "Could not fetch the zones" } }
    }.padding(vertical = 8.dp))
    else {
        OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), label = { Text("Find a zone in your state by name") }, singleLine = true)
        if (find.length >= 2) all.filter { it.name.contains(find.trim(), ignoreCase = true) }.take(8).forEach { s ->
            Text("${s.name} (${s.id})", color = c.ink, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable { Alerts.choose(db.sql, s); list = null; find = ""; Today.again() }.padding(vertical = 8.dp)) }
    }
    if (said.isNotEmpty()) Text(said, color = c.soft, fontSize = 13.sp)
}
