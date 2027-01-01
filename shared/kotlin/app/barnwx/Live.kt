package app.barnwx

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/**
 * Readings from Ambient Weather, the same way on every device: the newest six hours first, so that the front page is right at once,
 * then whatever is missing between it and the last stored reading (the previous week if there is none), backward, a day per request;
 * and older ones back to a chosen month or to the start of the record when asked. What is still missing is kept in [Gaps], so an interrupted catch-up carries on.
 */
object Live {
    const val API_KEY = "ambient_api_key"
    const val APP_KEY = "ambient_app_key"
    private const val STATION = "ambient_station_key"          // the station's hardware address; named so that it stays out of backups too
    private const val NAME = "ambient_name_key"                // what the user calls it, only kept when it was chosen from several
    private const val FORMER = "station_before"                // in meta: whose readings are stored, for when the keys are removed and added again
    private const val PAGE = 288                               // the most the service returns: one day of 5-minute readings
    private const val WINDOW = 287 * 300L                      // a little under a page, so no reading falls between two pages
    private const val WEEK = 7 * 86400L
    private const val FIRST = 72                               // the first page after a pause: six hours, a quarter of a day's to send, read and store
    private const val AGAIN = 12                               // readings asked for at least, so that a late one is still found

    /** What the last update did, for the screen. */
    var said by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    /** Bumped to look again at once: the keys changed, or the user asked. */
    var asked by mutableIntStateOf(0)

    /** The station's newest reading, between the 5-minute ones Ambient keeps. Shown but never stored, so a full day stays 288 readings. */
    var latest by mutableStateOf<Pair<Long, Array<Long?>>?>(null)
        private set
    var fetching by mutableStateOf(false)
        private set
    private var taps by mutableIntStateOf(0)
    fun tap() { if (!fetching) taps++ }

    /** What the Refresh button does: the newest reading there is, and any 5-minute reading that is due. Requests wait a second for each other (see [request]). */
    @Composable
    fun Fresh(db: Sql, changed: () -> Unit) {
        val tell by rememberUpdatedState(changed)
        LaunchedEffect(db, taps) {
            if (taps == 0) return@LaunchedEffect
            fetching = true
            val now = System.currentTimeMillis() / 1000
            try {
                if (withContext(Dispatchers.IO) { Airport.home(db) } != null) {
                    refresh(db, now); said = "Refreshed at ${clockTime(now)}" + (withContext(Dispatchers.IO) { newest(db) }?.let { ": the airport last reported at ${clockTime(it)}" } ?: ""); failed = false
                    tell(); return@LaunchedEffect
                }
                val id = station(db)
                val mine = get(db, "").firstOrNull { ((it as? JsonObject)?.get("macAddress") as? JsonPrimitive)?.contentOrNull == id } as? JsonObject
                val got = (mine?.get("lastData") as? JsonObject)?.let { parse(JsonArray(listOf(it))).firstOrNull() }
                if (got != null) latest = got
                val due = withContext(Dispatchers.IO) { newest(db) }.let { it == null || now - it >= 360 }
                if (due) refresh(db, now)
                said = "Refreshed at ${clockTime(now)}" + (got?.let { ": the station last reported at ${clockTime(it.first)}" } ?: ""); failed = false
                tell()
            } catch (e: Exception) { said = "Refresh failed at ${clockTime(now)}: ${e.real().why}"; failed = true } finally { fetching = false }
        }
    }

    /** Whether readings come in as the station sends them. */
    var streaming by mutableStateOf(false)
        private set

    /** Takes in every reading as the station sends it, about one a minute, while the app can be seen. Without this line everything still works, every 5 minutes. */
    @Composable
    fun Listen(db: Sql, changed: () -> Unit) {
        val tell by rememberUpdatedState(changed); val owner = LocalLifecycleOwner.current
        LaunchedEffect(db, asked, owner) { owner.repeatOnLifecycle(Lifecycle.State.STARTED) { listen(db) { tell() } } }
    }
    /** Runs until it is cancelled or the keys are refused; [first] is how long it waits after a break, in milliseconds, twice as long each time up to 5 minutes. */
    internal suspend fun listen(db: Sql, first: Long = 10_000, tell: () -> Unit) {
        if (!withContext(Dispatchers.IO) { Airport.home(db) == null && keyed(db) }) return
        val server = withContext(Dispatchers.IO) { db.query("SELECT v FROM meta WHERE k = 'stream_server'") { if (it.next()) it.getString(0) else null } } ?: Stream.SERVER          // set only by tests
        var wait = first
        while (true) {
            // the first update finds out which station it is; until then there is nothing to compare a reading with
            val id = withContext(Dispatchers.IO) { Settings.get(db, STATION) }; if (id == null) { delay(first); continue }
            try { coroutineScope {
                val news = kotlinx.coroutines.channels.Channel<JsonObject>(kotlinx.coroutines.channels.Channel.CONFLATED); val on = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
                launch { for (x in on) { streaming = true; wait = first } }
                launch { for (o in news) heard(o, id)?.let { latest = it; tell() } }
                Stream.listen(server, key(db, APP_KEY).orEmpty(), key(db, API_KEY).orEmpty(), { on.trySend(Unit) }) { news.trySend(it) }
            } } catch (e: Stream.Refused) { return } catch (e: IOException) { logBench("live feed: ${e.why}") } finally { streaming = false }
            delay(wait + Random.nextLong(wait / 4 + 1)); wait = minOf(wait * 2, 300_000)
        }
    }
    /** A reading from the live feed, if it is this station's and newer than the one shown. */
    internal fun heard(o: JsonObject, station: String): Pair<Long, Array<Long?>>? = if ((o["macAddress"] as? JsonPrimitive)?.contentOrNull != station) null else parse(JsonArray(listOf(o))).firstOrNull()?.takeIf { it.first > (latest?.first ?: 0) }

    /** A download of older readings: back to a day, or to the start of the record. */
    class Want(val back: LocalDate?, val area: Boolean = false)          // area: URMA's hours instead of the station's readings
    /** The download running or last run. */
    var last by mutableStateOf<Want?>(null)
        private set
    var want by mutableStateOf<Want?>(null)
        private set
    var progress by mutableStateOf("")
        private set

    private class Refused(m: String) : IOException(m)

    private fun key(db: Sql, name: String) = Settings.get(db, name)?.ifBlank { null } ?: System.getenv(name.uppercase())?.ifBlank { null }
    /** With the user's own station's keys. */
    fun keyed(db: Sql) = key(db, API_KEY) != null && key(db, APP_KEY) != null
    /** There is somewhere to fetch from: an airport, or a station with its keys. */
    fun ready(db: Sql) = Airport.home(db) != null || keyed(db)
    /** Runs [block] while no update is under way. */
    private suspend fun <T> alone(block: suspend () -> T): T = one.withLock { block() }
    /** Gives up the airport that is home. */
    suspend fun leave(db: Db) { stop(); last = null; progress = ""; alone { withContext(Dispatchers.IO) { Airport.leave(db); Climate.load(db.sql); Area.load(db.sql); Today.load(db.sql); Gauge.load(db.sql) }; left = 0 }; latest = null; said = ""; failed = false; asked++ }

    /** A station of the user's account. [town] is what Ambient has for its place, [t] and [temp] its last report. */
    class Mine(val id: String, val name: String, val town: String, val t: Long?, val temp: Float, internal val at: Pair<Double, Double>?)
    /** The stations to choose from, when the keys have several and it is not known yet whose readings are kept here. */
    var choices by mutableStateOf(emptyList<Mine>())
        private set
    fun stationName(db: Sql) = Settings.get(db, NAME)
    /** Takes one of [choices] for good: its readings are the ones stored from now on. */
    suspend fun choose(db: Sql, s: Mine) { withContext(Dispatchers.IO) { Settings.remove(db, START); Settings.set(db, STATION, s.id); Settings.set(db, NAME, s.name); s.at?.let { (lat, lon) -> Climate.locate(db, lat, lon) } }; choices = emptyList(); said = ""; failed = false; asked++ }
    /** The station is looked for again with the next keys. Which one it was is remembered on this device, so that another's readings do not get among its own. */
    private fun forgetStation(db: Sql) { Settings.get(db, STATION)?.let { db.put("meta", "REPLACE", "k" to FORMER, "v" to it) }; Settings.remove(db, STATION); Settings.remove(db, NAME); choices = emptyList(); latest = null }

    fun setKeys(db: Sql, api: String, app: String) {
        Settings.set(db, API_KEY, api.trim()); Settings.set(db, APP_KEY, app.trim()); forgetStation(db); asked++
    }
    fun forgetKeys(db: Sql) { listOf(API_KEY, APP_KEY).forEach { Settings.remove(db, it) }; forgetStation(db); said = ""; failed = false; asked++ }

    /** Updates now and just after every 5-minute mark, while the app can be seen. [changed] is called when there are readings newer than [shown], the last one on screen. */
    @Composable
    fun Keep(db: Sql, shown: Long, changed: () -> Unit) {
        val seen by rememberUpdatedState(shown)
        val owner = LocalLifecycleOwner.current
        val tell by rememberUpdatedState(changed)
        LaunchedEffect(db, asked, owner) {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (withContext(Dispatchers.IO) { ready(db) }) {
                    busy = true
                    val now = System.currentTimeMillis() / 1000
                    try {
                        val n = refresh(db, now) { tell() }
                        said = "Checked at ${clockTime(now)}: " + if (n == 0) "nothing new" else if (n == 1) "1 new reading" else "$n new readings"
                        failed = false
                        if (!located && withContext(Dispatchers.IO) { !Climate.known(db) && Airport.home(db) == null }) { located = true; findStation(db) }          // set up before this was part of the app
                        // the widget's background update may have stored some just before
                        if (n == 0 && withContext(Dispatchers.IO) { newest(db) ?: 0 } > seen) tell()
                    } catch (e: Exception) {
                        said = "Update failed at ${clockTime(now)}: ${e.real().why}"; failed = true
                        if (e is Refused) return@repeatOnLifecycle           // asking again with the same keys cannot help
                    } finally { busy = false }
                    // a reading shows up within a minute of its mark; the random part keeps two devices from asking at the same moment
                    val at = System.currentTimeMillis()
                    var next = at + 300_000 - at % 300_000 + 60_000 + Random.nextLong(45_000)
                    // an airport's next report is out an hour and a few minutes after its last; one that is late is asked about every 10 minutes
                    if (withContext(Dispatchers.IO) { Airport.home(db) } != null) next = maxOf(withContext(Dispatchers.IO) { newest(db) ?: 0 }.let { (it + Airport.STEP + 480) * 1000 }, at + 540_000) + Random.nextLong(60_000)
                    // meanwhile the older days; the first is needed at once for the change from yesterday, the rest are shown now and then
                    var days = 0
                    try { while (System.currentTimeMillis() < next && fill(db)) if (days++ % 25 == 0) tell() } catch (e: Exception) { said = "$said. Older days wait: ${e.real().why}" }
                    if (days > 1) tell()
                    delay(maxOf(0, next - System.currentTimeMillis()))
                }
            }
        }
    }

    // not tied to a screen: it goes on while the app is out of sight, for as long as the process lives (see Place.downloading)
    private val behind = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var work: Job? = null
    /** Bumped when the download has stored more, and when it ends. */
    var stored by mutableIntStateOf(0)
        private set

    /** Starts the download of older readings, unless one is running. */
    fun start(db: Sql, w: Want) {
        if (want != null) return
        want = w; last = w; progress = "Starting"
        work = behind.launch {
            try { progress = if (w.area) Area.backfill(db, w.back, { progress = it }) { stored++ } else {
                val s = withContext(Dispatchers.IO) { Airport.home(db) }; val from = withContext(Dispatchers.IO) { oldest(db) } ?: (System.currentTimeMillis() / 1000)
                if (s == null) history(db, w.back) { stored++ } else Airport.history(db, s, from, w.back, { progress = it }, { alone(it) }) { stored++ }
            } } catch (e: Exception) { progress = "$progress. Stopped: ${e.real().why}. Start it again to carry on." }
            finally { if (want === w) want = null; stored++ }
        }
    }
    fun stop(why: String = "") { work?.cancel(); want = null; if (why.isNotEmpty()) progress = "$progress. $why" }

    /** Outside a screen nobody is there to start it again, so a lost connection is waited out, for about 9 minutes in all. */
    suspend fun <T> patient(block: suspend () -> T): T {
        val before = progress
        for (s in listOf(5, 15, 30, 60, 120, 300)) try { return block() } catch (e: Refused) { throw e } catch (e: IOException) { progress = "$before. Waiting: ${e.why}"; delay(s * 1000L) }
        progress = before
        return block()
    }

    private fun day(t: Long): String = Daily.dayOf(t, zone).format(DateTimeFormatter.ofPattern("d MMM yyyy"))

    /**
     * Walks back from now, asking only for days that are not complete here. Ambient gives the same empty answer for an outage as for the time
     * before the station existed, so the start of the record is found by looking past the silence: after 7 empty days in a row, one day in
     * every 7 for another year. Anything found means it was an outage, and the walk goes on. The start that was found is remembered, see [end].
     */
    internal suspend fun history(db: Sql, back: LocalDate?, now: Long = System.currentTimeMillis() / 1000, changed: () -> Unit): String {
        val station = patient { station(db) }
        val (have, fetched) = withContext(Dispatchers.IO) {
            db.exec("CREATE TABLE IF NOT EXISTS fetched (block INTEGER PRIMARY KEY, n INTEGER)")          // how many readings Ambient had for it
            db.query("SELECT t / $WINDOW, COUNT(*) FROM obs GROUP BY 1") { c -> buildMap { while (c.next()) put(c.getLong(0), c.getInt(1)) } } to
                db.query("SELECT block, n FROM fetched") { c -> buildMap { while (c.next()) put(c.getLong(0), c.getInt(1)) } }
        }
        val end = withContext(Dispatchers.IO) { end(db) }          // once found, the silence before it is not searched again, unless the user asks for a time before it
        val last = (back?.atStartOfDay(zone)?.toEpochSecond() ?: end ?: 1_262_304_000L) / WINDOW
        var known = have.keys.minOrNull() ?: Long.MAX_VALUE     // there are readings at least this far back
        var added = 0; var shown = 0; var empty = 0
        var b = now / WINDOW
        progress = "Looking for missing days"

        /** Asks for one block and stores it; false if Ambient has nothing there. */
        suspend fun ask(block: Long): Boolean {
            val rows = patient { page(db, station, (block + 1) * WINDOW - 1) }
            if (rows.isEmpty()) return false
            added += withContext(Dispatchers.IO) {
                Store.add(db, rows).also {                            // an outage inside it need not be asked about again
                    if ((block + 1) * WINDOW < now - 3600) db.put("fetched", "REPLACE", "block" to block, "n" to rows.count { (t, _) -> t / WINDOW == block })
                }
            }
            return true
        }

        while (b >= last) {
            val held = have[b] ?: 0
            if (held > 0 && held >= (fetched[b] ?: 285)) { empty = 0; b--; continue }
            if (ask(b)) empty = 0 else if (b !in have) empty++
            progress = "Back to ${day(b * WINDOW)}, $added readings added"
            if (added - shown >= 2000) { shown = added; changed() }
            if (empty >= 7 && b <= known) {
                progress = "Nothing for a week before ${day((b + 7) * WINDOW)}; looking further back"
                val older = (1L..52L).map { b - 7 * it }.firstOrNull { it >= last && ask(it) }
                if (older == null) return "Done: $added readings added. " + (withContext(Dispatchers.IO) { ended(db); oldest(db) }?.let { "Ambient has nothing before ${day(it)}." } ?: "Ambient has no readings for this station.")
                known = older; empty = 0
            }
            b--
        }
        return "Done: $added readings added, back to ${day(if (back == null && end != null) end else last * WINDOW + WINDOW)}."
    }

    /** In the settings, so that it is in a backup, like the readings it is about. */
    internal const val START = "record_start"
    /** The source was asked for everything and has nothing before the oldest reading stored here. */
    internal fun ended(db: Sql) { oldest(db)?.let { Settings.set(db, START, "$it") } }
    /** The time of the first reading there is, once a download has reached it; null while that is not known, or when readings since then are no longer here. */
    fun end(db: Sql): Long? = Settings.get(db, START)?.toLongOrNull()?.let { s -> oldest(db)?.takeIf { it <= s } }

    private fun newest(db: Sql) = db.query("SELECT MAX(t) FROM obs") { it.next(); if (it.isNull(0)) null else it.getLong(0) }
    private fun oldest(db: Sql) = db.query("SELECT MIN(t) FROM obs") { it.next(); if (it.isNull(0)) null else it.getLong(0) }

    private suspend fun page(db: Sql, station: String, to: Long, most: Int = PAGE): List<Pair<Long, Array<Long?>>> {
        val answer = get(db, "/" + URLEncoder.encode(station, "UTF-8"), "limit" to "$most", "endDate" to "${to * 1000}")
        return withContext(Dispatchers.IO) { val left = ArrayList<Issue>(); parse(answer) { left += it }.also { Unused.report(db, left) } }
    }

    private suspend fun station(db: Sql) = withContext(Dispatchers.IO) { Settings.get(db, STATION) } ?: findStation(db).also { withContext(Dispatchers.IO) { Settings.set(db, STATION, it) } }

    private val one = Mutex()

    /** Stores the newest readings, up to six hours of them, and returns how many were new; one caller at a time. A longer gap before them is left to [fill]. */
    suspend fun refresh(db: Sql, now: Long = System.currentTimeMillis() / 1000, stored: () -> Unit = {}): Int = try { one.withLock { update(db, now, stored).also { withContext(Dispatchers.IO) { db.put("meta", "REPLACE", "k" to Watch.LOOKED, "v" to "$now") } } } } finally { opening = false }
    /** Until the first readings have been asked for: other requests let them go ahead. */
    @Volatile private var opening = true

    private suspend fun update(db: Sql, now: Long, stored: () -> Unit): Int {
        withContext(Dispatchers.IO) { Airport.home(db)?.let { it to newest(db) } }?.let { (s, last) -> return Airport.update(db, s, last, now).also { if (it > 0) stored() } }
        val station = station(db)
        val most = withContext(Dispatchers.IO) {
            // up to here everything is stored, asked for, or already among the gaps
            val asked = db.query("SELECT v FROM meta WHERE k = 'asked_to'") { if (it.next()) it.getString(0).toLongOrNull() else null } ?: 0
            val from = maxOf(newest(db) ?: (now - WEEK), asked.takeIf { it <= now } ?: 0)
            val n = ((now - from) / 300 + 2).coerceIn(AGAIN.toLong(), FIRST.toLong()).toInt()
            if (now - from > (n - 1) * 300L) Gaps.add(db, from, now)          // before the page is stored, so that a stop here loses nothing
            n
        }
        val rows = page(db, station, now, most)
        val n = withContext(Dispatchers.IO) { Store.add(db, rows).also { Gaps.done(db, now - (most - 1) * 300L, now); db.put("meta", "REPLACE", "k" to "asked_to", "v" to "$now") } }
        if (n > 0) stored()
        return n
    }

    /** Days still to be filled in behind the newest readings. */
    var left by mutableIntStateOf(0)
        private set
    private fun count(db: Sql) { left = Gaps.all(db).sumOf { it.second - it.first }.let { ((it + 86399) / 86400).toInt() } }

    /** Fills in the newest day that is missing; false when there is none. Days that are complete, from a backup imported meanwhile, are not asked for. */
    suspend fun fill(db: Sql): Boolean = one.withLock {
        while (true) {
            val (from, to) = withContext(Dispatchers.IO) { count(db); Gaps.all(db).maxByOrNull { it.second } } ?: return@withLock false
            withContext(Dispatchers.IO) { Airport.home(db) }?.let { Airport.fill(db, it, from to to); withContext(Dispatchers.IO) { count(db) }; return@withLock true }
            val start = maxOf(from, to - WINDOW)
            val held = withContext(Dispatchers.IO) { db.query("SELECT COUNT(*) FROM obs WHERE t > ? AND t <= ?", start, to) { it.next(); it.getLong(0) } }
            if (held < (to - start) / 300 - (if (to - start > 3600) 2 else 0)) { val rows = page(db, station(db), to); withContext(Dispatchers.IO) { Store.add(db, rows); Gaps.done(db, start, to); count(db) }; return@withLock true }
            withContext(Dispatchers.IO) { Gaps.done(db, start, to) }
        }
        @Suppress("UNREACHABLE_CODE") false
    }

    private var located = false
    private fun JsonObject.id() = (this["macAddress"] as? JsonPrimitive)?.contentOrNull
    private fun place(one: JsonObject?): Pair<Double, Double>? {
        val at = runCatching { one!!["info"]!!.jsonObject["coords"]!!.jsonObject["coords"]!!.jsonObject }.getOrNull()
        return ((at?.get("lat") as? JsonPrimitive)?.doubleOrNull ?: return null) to ((at["lon"] as? JsonPrimitive)?.doubleOrNull ?: return null)
    }

    /** The station's latitude and longitude, asked for when needed and never stored; an airport's is known. */
    suspend fun position(db: Sql): Pair<Double, Double>? {
        withContext(Dispatchers.IO) { Airport.home(db) }?.let { return it.lat to it.lon }
        withTimeoutOrNull(5000) { while (opening) delay(50) }
        val all = get(db, "").mapNotNull { it as? JsonObject }; val id = withContext(Dispatchers.IO) { Settings.get(db, STATION) }
        return place(all.firstOrNull { id != null && it.id() == id } ?: all.singleOrNull())          // the account can have other stations
    }

    private suspend fun findStation(db: Sql): String {
        val all = get(db, "").mapNotNull { it as? JsonObject }
        if (all.isEmpty()) throw Refused("these keys have no station")
        // of several it is the one already known, or the one whose readings are stored; otherwise only the user can say
        val known = withContext(Dispatchers.IO) { Settings.get(db, STATION) ?: if (newest(db) == null) null else db.query("SELECT v FROM meta WHERE k = ?", FORMER) { if (it.next()) it.getString(0) else null } }
        val one = all.singleOrNull() ?: all.firstOrNull { known != null && it.id() == known }
        if (one == null) { choices = all.mapNotNull(::mine); throw if (choices.isEmpty()) IOException("Ambient sent something unexpected") else Refused("your keys have ${choices.size} stations; choose yours in Settings, Live readings") }
        // its position is used once, here, to find the nearest climate station
        place(one)?.let { (lat, lon) -> withContext(Dispatchers.IO) { Climate.locate(db, lat, lon) } }
        return (one.id() ?: throw IOException("Ambient sent something unexpected")).also { choices = emptyList() }
    }
    private fun mine(o: JsonObject): Mine? { val id = o.id() ?: return null; val info = o["info"] as? JsonObject
        fun text(p: JsonObject?, k: String) = (p?.get(k) as? JsonPrimitive)?.contentOrNull?.replace(Regex("\\s+"), " ")?.trim()?.take(60).orEmpty()
        val last = (o["lastData"] as? JsonObject)?.let { parse(JsonArray(listOf(it))).firstOrNull() }
        return Mine(id, text(info, "name").ifEmpty { "Unnamed station" }, text(info?.get("coords") as? JsonObject, "location"), last?.first, last?.second?.get(Field.TEMP.ordinal)?.let { it / Field.TEMP.scale } ?: Float.NaN, place(o)) }

    private val gate = Mutex()

    /** One request at a time. Messages are written here, because Java's own can hold the address, and the address holds the keys. */
    private suspend fun get(db: Sql, path: String, vararg more: Pair<String, String>): JsonArray = gate.withLock { withContext(Dispatchers.IO) { request(db, path, *more) } }

    private var before = 0L                                    // when the last request was sent
    private suspend fun request(db: Sql, path: String, vararg more: Pair<String, String>): JsonArray {
        val test = db.query("SELECT v FROM meta WHERE k = 'ambient_server'") { if (it.next()) it.getString(0) else null }       // set only by tests
        val base = test ?: "https://rt.ambientweather.net"
        val query = (listOf("apiKey" to key(db, API_KEY).orEmpty(), "applicationKey" to key(db, APP_KEY).orEmpty()) + more).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        var tries = 0
        while (true) {
            // the service allows one request a second per key: only what is left of that is waited for, and nothing before the first
            if (test == null && before != 0L) delay(1200 - (System.nanoTime() - before) / 1_000_000)
            before = System.nanoTime()
            val (code, text) = try {
                val c = URI("$base/v1/devices$path?$query").toURL().openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 15_000; c.readTimeout = 30_000; c.instanceFollowRedirects = false
                    c.setRequestProperty("User-Agent", "weather-app"); c.setRequestProperty("Accept", "application/json")
                    c.responseCode.let { it to if (it == 200) c.inputStream.bufferedReader().use { r -> r.readText() } else "" }
                } finally { c.disconnect() }
            } catch (e: IOException) { throw IOException("no connection to Ambient") }
            if (code == 200) try { return Json.parseToJsonElement(text).jsonArray } catch (e: IllegalArgumentException) { throw IOException("Ambient sent something unexpected") }
            if (code == 401 || code == 403) throw Refused("Ambient refused the keys")
            if (++tries == 3) throw IOException(if (code == 429) "Ambient is limiting requests" else "Ambient answered with error $code")
            delay(3000L * tries + Random.nextLong(2000))       // most likely another device asked in the same second
        }
    }

    private fun time(iso: String?): Double? = iso?.let { runCatching { java.time.Instant.parse(it).epochSecond.toDouble() }.getOrNull() }

    /** Time and whole-number values in Field order; whatever cannot be used goes to [unused]. The same rules as convert() in tools/prep_db.py: change one, change the other. */
    fun parse(rows: JsonArray, unused: (Issue) -> Unit = {}): List<Pair<Long, Array<Long?>>> = rows.mapNotNull { row ->
        val d = row as? JsonObject ?: return@mapNotNull null
        fun v(name: String) = (d[name] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
        val t = v("dateutc")?.let { (it / 1000).toLong() }?.takeIf(Store::possible) ?: return@mapNotNull null
        // only numbers are quoted: text could be a name, a place or a key
        for ((name, x) in d) if (!Unused.known(name)) unused(Issue(name.take(60), (x as? JsonPrimitive)?.doubleOrNull?.let { x.content.take(20) } ?: "", Unused.UNKNOWN, t))
        t to Array(Field.entries.size) { i ->
            val f = Field.entries[i]
            val raw = d[f.ambient]?.takeIf { it !is JsonNull } ?: return@Array null
            fun drop(why: String): Double? { unused(Issue(f.ambient, v(f.ambient)?.let { num(it.toFloat(), if (f.scale == 1f) 0 else 1) } ?: "", why, t)); return null }
            var x = (if (f == Field.RLAST) time((raw as? JsonPrimitive)?.contentOrNull) else v(f.ambient)) ?: drop("it is not " + if (f == Field.RLAST) "a time" else "a number")
            if (x != null) when (f) {
                Field.PRES, Field.PABS -> x *= 33.8639          // inches of mercury to hPa
                Field.REVENT -> if (x > 30) x = drop(Unused.EVENT)
                Field.LTIME -> x = if (x > 1.7e12) Math.floor(x / 1000) else if (x == 0.0) null else drop(Unused.STRIKE)          // 0: no strike yet
                in Field.PM -> if (x >= 999) x = drop(Unused.SENSOR)
                in Field.INDEX -> if ((v(Field.INDEX.getValue(f).ambient) ?: 0.0) >= 999) x = drop(Unused.FROM)
                else -> {}
            }
            x?.let { Math.rint(it * f.scale).toLong() }
        }
    }
}
