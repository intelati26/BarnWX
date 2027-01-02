package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One value of one sensor that an alert or a chart can be about. [key] is its column, or "feels" or "heat", which are worked out here. [words] name the states of a sensor that has only those. */
class Sense(val key: String, val name: String, val field: Field?, val show: Show, private val unit: String, val dec: Int, val words: List<String>? = null) {
    fun say(v: Float, d: Int = dec) = if (v.isNaN()) "-" else words?.getOrNull(v.roundToInt()) ?: (show(v, d) + unit)
    val gap get() = if (show == Show.TEMP) Show.GAP else show
    fun off(v: Float, d: Int = dec) = if (v.isNaN()) "-" else gap.off(v, d) + unit
    /** A difference without its sign. */
    fun by(v: Float, d: Int = dec) = gap(abs(v), d) + unit
    /** The unit alone, for a heading: "°F", "%"; empty where there is none. */
    val tag get() = if (show == Show.PLAIN) unit.trim() else show.short + unit
    /** Behind the numbers of an axis, where there is little room. */
    val mark get() = if (show == Show.TEMP) "\u00B0" else if (unit == "%") "%" else ""
    /** How far one tap moves a limit, as shown, and the decimals that needs. */
    val step get() = when (show) { Show.RAIN -> if (Units.metric) 1f else 0.1f; Show.PRESS -> if (Units.mercury) 0.05f else 1f; Show.PLAIN -> when (unit) { "%", " cb", " \u00B5g/m\u00B3" -> 5f; " ppm", " W/m\u00B2" -> 50f; else -> if ("AQI" in name) 10f else 1f }; else -> 1f }
    val stepDec get() = if (show == Show.RAIN && !Units.metric) 1 else 0
    /** [v] moved by [by] steps, to a round number of the unit shown; [diff] when it is a difference. */
    fun round(v: Float, by: Int = 0, diff: Boolean = false): Float { val s = if (diff) gap else show; val x = ((s.to(v) / step).roundToInt() + by) * step; return s.back(if (diff) max(step, x) else if (show == Show.TEMP) x else max(0f, x)) }
    /** A total or a count: it only grows, until it starts again. */
    val counts get() = field in Field.PEAKS && field != Field.GUST && field != Field.RRATE
    val kinds get() = when { this === BATTERY || this === SILENT || words != null -> listOf(Kind.ABOVE); field == Field.LDIST -> listOf(Kind.BELOW); counts -> listOf(Kind.ABOVE); else -> Kind.entries }
    /** It goes up and down, so its rises and falls mean something. */
    val moves get() = kinds.size > 1 && field != Field.GUST && field != Field.RRATE

    /** Whether it can be told of more than once. Not a total: past its limit it stays there until it starts again. */
    val again get() = field != null && !counts
    /** Every reading after [from], oldest first. The distance of a strike counts only for half an hour: the station repeats the last one for good. */
    fun each(db: Sql, from: Long, f: (Long, Float) -> Unit) {
        if (field == null) return; val near = field == Field.LDIST
        if (key == Heat.KEY) { val (lat, lon) = Climate.place ?: return; val run = Heat.Run(lat, lon)
            db.query("SELECT t, temp, rh, wind, solar, pabs FROM obs WHERE solar IS NOT NULL AND t > ? ORDER BY t", if (from > Long.MIN_VALUE + 600) from - 600 else from) { r -> fun v(i: Int, f: Field) = if (r.isNull(i)) Float.NaN else r.getInt(i) / f.scale
                while (r.next()) { val t = r.getLong(0); val x = run.next(t, v(1, Field.TEMP), v(2, Field.RH), v(3, Field.WIND), v(4, Field.SOLAR), v(5, Field.PABS)); if (t > from && !x.isNaN()) f(t, x) } }
            return }
        val cols = if (key == "feels") "temp, rh, wind" else if (near) "ldist, ltime" else field.col
        val winds = ArrayDeque<Pair<Long, Float>>(); val early = if (key == "feels" && from > Long.MIN_VALUE + 600) from - 600 else from          // what it feels like goes by the mean wind of 10 minutes, as on the front page
        db.query("SELECT t, $cols FROM obs WHERE ${field.col} IS NOT NULL AND t > ? ORDER BY t", early) { r -> while (r.next()) { val v = r.getInt(1) / field.scale; val t = r.getLong(0)
            if (near && (r.isNull(2) || t - r.getLong(2) !in -300..1800)) continue
            if (key != "feels") { f(t, v); continue }
            if (!r.isNull(3)) winds += t to r.getInt(3) / Field.WIND.scale; while (winds.isNotEmpty() && winds.first().first < t - 600) winds.removeFirst()
            if (t > from) f(t, feelsLike(v, if (r.isNull(2)) Float.NaN else r.getInt(2) / Field.RH.scale, if (winds.isEmpty()) 0f else winds.map { it.second }.average().toFloat())) } }
    }
    fun last(db: Sql, to: Long): Float { var x = Float.NaN; each(db, to - 7200) { _, v -> x = v }; return x }

    enum class Kind(val label: String) { ABOVE("At least"), BELOW("At most"), RISE("Rises by"), FALL("Falls by"), /** Either way. */ CHANGE("Changes by"), /** Either way, against the same time the day before. */ DAY("Differs from a day earlier by") }
    companion object {
        val BATTERY = Sense("battery", "A sensor's battery is low", null, Show.PLAIN, "", 0); val SILENT = Sense("silent", "No readings arrive", null, Show.PLAIN, "", 0)
        private val leave = setOf("neighbors", "d24", "dir", "vap", "dewn", "strikes", "near")          // others' readings, directions, and what is here under its own name

        /** Everything a station with the sensors in [seen] measures, in the order of its graphs, then what has no graph. */
        fun all(seen: Set<Field>): List<Sense> { val out = ArrayList<Sense>(); val had = HashSet<Field>()
            for (p in panels(seen)) { if (p.id in leave) continue
                if (p.id == "wbgt" && Heat.can(seen)) out += Sense(Heat.KEY, "Heat stress, estimated", Field.SOLAR, Show.TEMP, "", 1)
                for (s in p.series) if (s.label != Heat.LABEL && !s.noted && had.add(s.need)) { val name = when (s.need) { Field.TEMP -> "Temperature"; Field.DEW -> "Dew point"; Field.RH -> "Humidity"; Field.GUST -> "Wind gust"; Field.WIND, Field.WIND2, Field.WIND10 -> "Wind speed"; Field.PRES -> "Pressure"; Field.RRATE -> "Rain per hour"; Field.RDAY -> "Rain today"; else -> if (p.series.count { !it.noted } == 1 || s.label == "Temperature") p.title else "${p.title}, ${s.label.lowercase()}" }
                    out += Sense(s.need.col, name, s.need, p.show, if (p.show != Show.PLAIN || p.unit.isEmpty()) "" else if (p.unit == "%") "%" else " ${p.unit}", p.dec, p.words)
                    if (s.need == Field.TEMP) out += Sense("feels", "Feels like", Field.TEMP, Show.TEMP, "", 1) } }
            for ((f, name, show, unit) in unseen) if (f in seen && had.add(f) && (f != Field.LDIST || Field.LTIME in seen)) out += Sense(f.col, name, f, show ?: Show.PLAIN, if (show == null) unit else "", if (f.scale == 1f) 0 else if (f.scale == 100f) 2 else 1)
            return out }
    }
}

/**
 * The user's own alerts: a sensor and a limit, a rise or fall within some hours, or a difference from the day before. They are looked at whenever new readings are stored, by the app or by the phone's
 * background update, and every reading since the last look counts, so a short gust between two looks is not missed. Alerts are settings and so in backups; how each stands is not.
 */
object Watch {
    /** How often an alert speaks while it holds. */
    enum class Often(val label: String, val note: String) {
        ONCE("Once", "Then not again until it has been over for an hour."), HOURLY("Once an hour", "For as long as it lasts, or when it comes back."), EACH("Every reading", "Each reading that is past it, as often as every 5 minutes.") }
    class Rule(val id: Int, val sense: String, val kind: Sense.Kind, val limit: Float, val hours: Int, val often: Often = Often.ONCE) {
        val text get() = listOf(id, sense, kind, limit, hours).joinToString("|") + if (often == Often.ONCE) "" else "|$often"
        companion object { fun of(s: String): Rule? = try { s.split('|').let { Rule(it[0].toInt(), it[1], Sense.Kind.valueOf(it[2]), it[3].toFloat().also { v -> require(v.isFinite()) }, it[4].toInt().coerceIn(1, 72), Often.entries.firstOrNull { o -> o.name == it.getOrNull(5) } ?: Often.ONCE) } } catch (e: RuntimeException) { null } }
    }
    /** How a rule stands: whether it is [on], when it last held, up to which reading it has looked, and the last time it spoke. */
    class State(val on: Boolean = false, val held: Long = 0, val seen: Long = 0, val told: Long = 0, val what: String = "")
    /** What to tell the user. */
    class Note(val id: Int, val title: String, val text: String, val t: Long)

    private const val RULES = "own_alerts"; private const val STATE = "own_alerts_state"
    /** When the readings were last asked for with success: without that a silent station cannot be told from a phone that is offline. */
    const val LOOKED = "looked_at"
    const val AGAIN = 3600L          // it must have been over for an hour before it can come again: a gust limit is passed and left many times in one storm
    private const val SAME = 600L          // a gust is the highest wind of 10 minutes, so one gust stands in two readings
    private const val OLD = 3 * 3600L        // news later than this is none
    var rules by mutableStateOf(emptyList<Rule>()); private set
    var states by mutableStateOf(emptyMap<Int, State>()); private set
    /** Bumped when the user changes an alert. */
    var changes by mutableIntStateOf(0); private set

    fun any(db: Sql) = !Settings.get(db, RULES).isNullOrEmpty()
    /** A backup has brought some. */
    fun touched() { changes++ }

    fun load(db: Sql) {
        rules = Settings.get(db, RULES).orEmpty().split(';').mapNotNull(Rule::of).distinctBy { it.id }
        states = db.query("SELECT v FROM meta WHERE k = '$STATE'") { if (it.next()) it.getString(0) else "" }.lines().mapNotNull { l -> try { l.split('|', limit = 6).let { it[0].toInt() to State(it[1] == "1", it[2].toLong(), it[3].toLong(), it[4].toLong(), it[5]) } } catch (e: RuntimeException) { null } }.toMap()
    }
    private fun keep(db: Sql, s: Map<Int, State>) { states = s; db.put("meta", "REPLACE", "k" to STATE, "v" to s.entries.joinToString("\n") { (id, x) -> listOf(id, if (x.on) 1 else 0, x.held, x.seen, x.told, x.what).joinToString("|") }) }
    @Synchronized fun put(db: Sql, r: Rule) { load(db); val id = if (r.id > 0) r.id else (rules.maxOfOrNull { it.id } ?: 0).let { max(it, states.keys.maxOrNull() ?: 0) } + 1
        val n = Rule(id, r.sense, r.kind, r.limit, r.hours, r.often); rules = if (rules.any { it.id == id }) rules.map { if (it.id == id) n else it } else rules + n; keep(db, states - id); save(db) }
    @Synchronized fun remove(db: Sql, id: Int) { load(db); rules = rules.filter { it.id != id }; keep(db, states - id); save(db) }
    private fun save(db: Sql) { Settings.set(db, RULES, rules.joinToString(";") { it.text }); changes++ }

    /** The rule in words: "at most 32°", "falls 20° or more within 3 hours". */
    fun words(r: Rule, s: Sense): String { val h = if (r.hours == 1) "an hour" else "${r.hours} hours"
        return when { s === Sense.SILENT -> "for $h"; s === Sense.BATTERY -> ""; s.words != null -> s.words[1]; r.kind == Sense.Kind.ABOVE -> "at least ${s.say(r.limit, s.stepDec)}"; r.kind == Sense.Kind.BELOW -> "at most ${s.say(r.limit, s.stepDec)}"
            r.kind == Sense.Kind.DAY -> "${s.by(r.limit, s.stepDec)} or more from the same time a day earlier"
            else -> "${if (r.kind == Sense.Kind.RISE) "rises" else if (r.kind == Sense.Kind.FALL) "falls" else "changes"} ${s.by(r.limit, s.stepDec)} or more within $h" } }

    /** Looks at what is new. Fetches nothing. */
    fun check(d: Db, now: Long = System.currentTimeMillis() / 1000): List<Note> {
        load(d.sql); if (rules.isEmpty()) return emptyList(); if (Climate.place == null) Climate.load(d.sql); val last = d.lastTime() ?: return emptyList(); val seen = d.seen(last)
        return check(d.sql, Sense.all(seen), last, now) { batteries(d.readings(last - 3600, last + 1, "batteries"), seen).filter { it.second == true }.map { it.first } }
    }
    @Synchronized fun check(db: Sql, senses: List<Sense>, last: Long, now: Long, low: () -> List<String>): List<Note> {
        load(db); val by = senses.associateBy { it.key }; val out = ArrayList<Note>(); val next = HashMap<Int, State>()
        for (r in rules) { val was = states[r.id] ?: State(); val first = was.seen == 0L
            fun simple(holds: Boolean, title: String, text: String) { val tell = holds && !was.on && !first; if (tell) out += Note(r.id, title, text, now); next[r.id] = State(holds, if (holds) now else was.held, last, if (tell) now else was.told, if (tell) title else was.what) }
            if (r.sense == Sense.SILENT.key) { val looked = db.query("SELECT v FROM meta WHERE k = '$LOOKED'") { if (it.next()) it.getString(0).toLongOrNull() else null } ?: 0; simple(min(now, looked) - last >= r.hours * 3600L, "No readings from your station", "The last came ${Daily.dayOf(last, zone).format(DateTimeFormatter.ofPattern("d MMM"))} at ${clockTime(last)}"); continue }
            if (r.sense == Sense.BATTERY.key) { val l = low(); simple(l.isNotEmpty(), "Low battery", "Sensor: ${l.joinToString()}"); continue }
            val s = by[r.sense]; if (s == null) { next[r.id] = was; continue }          // that sensor has not been heard for a month
            var on = was.on; var held = was.held; var seen = was.seen; var told = was.told; var what = was.what; var note: Note? = null; val hits = ArrayList<Pair<Long, String>>(); val often = if (s.again) r.often else Often.ONCE; val gusts = often == Often.EACH && s.field == Field.GUST
            val back = if (r.kind == Sense.Kind.DAY) 86400L + 600 else if (r.kind >= Sense.Kind.RISE) r.hours * 3600L else if (gusts) SAME else 0; val from = if (first) last - 1 else max(seen, last - 7 * 86400); val win = ArrayDeque<Pair<Long, Float>>(); val rest = if (s.field == Field.LDIST) AGAIN else 86400L          // strikes come with silence between them
            s.each(db, from - back - 1) { t, v ->
                if (v.isNaN()) return@each
                win += t to v; while (win.first().first < t - back) win.removeFirst()
                if (t <= from) return@each
                val far = when (r.kind) { Sense.Kind.RISE -> win.minBy { it.second }; Sense.Kind.FALL -> win.maxBy { it.second }; Sense.Kind.CHANGE -> win.maxBy { abs(it.second - v) }
                    Sense.Kind.DAY -> win.minBy { abs(it.first - (t - 86400)) }.takeIf { abs(it.first - (t - 86400)) <= 600 } ?: run { seen = t; return@each }; else -> win.last() }
                val holds = when (r.kind) { Sense.Kind.ABOVE -> if (s.words != null) v.roundToInt() == 1 else v >= r.limit - 1e-3f; Sense.Kind.BELOW -> v <= r.limit + 1e-3f; else -> abs(v - far.second) >= r.limit - 1e-3f }
                if (holds) {
                    val speak = when (often) { Often.ONCE -> !on || t - held > rest; Often.HOURLY -> t - told >= AGAIN; Often.EACH -> !gusts || t - told > SAME || win.none { it.first == told && it.second == v } }
                    if (speak && !first) { val at = clockTime(t); told = t; hits += t to "${if (r.kind >= Sense.Kind.RISE) s.by(v - far.second) else s.say(v)} at $at"
                        what = if (r.kind == Sense.Kind.DAY) "${s.name} ${s.by(v - far.second)} ${if (v > far.second) "higher" else "lower"} than a day earlier" else if (r.kind >= Sense.Kind.RISE) "${s.name} ${if (v > far.second) "rose" else "fell"} ${s.by(v - far.second)}" else "${s.name}: ${s.say(v)}"
                        note = Note(r.id, what, if (r.kind == Sense.Kind.DAY) "${s.say(v)} at $at, ${s.say(far.second)} the day before" else if (r.kind >= Sense.Kind.RISE) "From ${s.say(far.second)} at ${clockTime(far.first)} to ${s.say(v)} at $at" else if (s.words != null) "At $at" else "At $at. Your alert: ${words(r, s)}", t) }
                    on = true; held = t
                } else if (on && t - held >= AGAIN) on = false
                seen = t
            }
            if (rest == AGAIN && last - held >= AGAIN) on = false
            // the phone looks every 15 minutes, so there can be several: all of them, the newest first
            val fresh = hits.filter { now - it.first <= OLD }.asReversed(); note?.let { n -> if (now - n.t <= OLD) out += if (often == Often.ONCE || fresh.size < 2) n else Note(n.id, "${n.title}, and ${fresh.size - 1} more", fresh.joinToString(", ") { it.second } + ". Your alert: ${words(r, s)}", n.t) }
            next[r.id] = State(on, held, max(seen, last), told, what)
        }
        keep(db, next); return out
    }
}

/** Those of [all] whose name has every word of [typed], in any order; "co2" finds CO₂. */
internal fun findSense(all: List<Sense>, typed: String): List<Sense> {
    val plain = { s: String -> s.lowercase().replace('\u2082', '2') }
    val words = plain(typed).split(' ').filter { it.isNotEmpty() }
    return all.filter { s -> val n = plain(s.name); words.all { it in n } }
}

/** One reading out of many: a list in a window of its own height, with a search once it is longer than that. [now] is the one chosen before. */
@Composable
internal fun SensePick(all: List<Sense>, now: Sense? = null, pick: (Sense) -> Unit) {
    val c = look(); var typed by remember { mutableStateOf("") }; val found = findSense(all, typed)
    if (all.size > 7) OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text("Search these ${all.size}") }, singleLine = true)
    Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
        if (found.isEmpty()) Text("Nothing by that name", color = c.soft, fontSize = 13.sp, modifier = Modifier.padding(vertical = 12.dp))
        found.forEach { s -> Text(s.name, color = c.ink, fontSize = 15.sp, fontWeight = if (s === now) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.fillMaxWidth().clickable { pick(s) }.padding(horizontal = 4.dp, vertical = 11.dp)) } }
}

/** Picks the sensor, what it should do and how much of it. */
@Composable
internal fun WatchEdit(db: Db, senses: List<Sense>, start: Watch.Rule?, last: Long, done: () -> Unit) {
    val c = look(); val all = senses + Sense.BATTERY + Sense.SILENT; var s by remember { mutableStateOf(all.firstOrNull { it.key == start?.sense } ?: all[0]) }; var picking by remember { mutableStateOf(start == null) }
    var kind by remember { mutableStateOf(start?.kind?.takeIf { it in s.kinds } ?: s.kinds[0]) }; var hours by remember { mutableIntStateOf(start?.hours ?: 3) }; var often by remember { mutableStateOf(start?.often ?: Watch.Often.ONCE) }
    val now by produceState(Float.NaN, s) { value = Float.NaN; value = withContext(Dispatchers.IO) { s.last(db.sql, last) } }
    val diff = kind >= Sense.Kind.RISE
    var limit by remember(s, diff) { mutableStateOf(start?.takeIf { it.sense == s.key && (it.kind >= Sense.Kind.RISE) == diff }?.limit) }          // null: not touched yet, so it starts at a round number near the reading
    val value = limit ?: if (diff) s.gap.back(s.step * (if (s.show == Show.TEMP) 10 else 4)) else s.round(if (now.isNaN()) 0f else now, if (s.counts || kind == Sense.Kind.ABOVE) 1 else -1)
    if (picking) { Text("What should it watch?", color = c.soft, fontSize = 13.sp)
        SensePick(all, s.takeIf { start != null }) { x -> s = x; if (kind !in x.kinds) kind = x.kinds[0]; hours = if (x === Sense.SILENT) 2 else 3; picking = false }; TextButton(done) { Text("Cancel") }; return }
    Row(verticalAlignment = Alignment.CenterVertically) { Text(s.name, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f)); TextButton({ picking = true }) { Text("Change") } }
    if (!now.isNaN()) Text("Now ${s.say(now)}", color = c.soft, fontSize = 13.sp)
    if (s.kinds.size > 1) FlowRow { s.kinds.forEach { Choice(it.label, it == kind) { kind = it } } }
    if (s.field != null && s.words == null) Row(verticalAlignment = Alignment.CenterVertically) { if (s.kinds.size == 1) Text(s.kinds[0].label + " ", color = c.soft, fontSize = 13.sp)
        Hold("\u2212", "Less") { limit = s.round(value, -1, diff) }; Text(if (diff) s.by(value, s.stepDec) else s.say(value, s.stepDec), color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.Medium); Hold("+", "More") { limit = s.round(value, 1, diff) } }
    if (diff && kind != Sense.Kind.DAY || s === Sense.SILENT) Scroller { (if (s === Sense.SILENT) listOf(1, 2, 3, 6, 12, 24) else listOf(1, 3, 6, 12, 24)).forEach { n -> Choice((if (diff) "within " else "for ") + if (n == 1) "1 hour" else "$n hours", n == hours) { hours = n } } }
    if (s.again) { Text("Tell me", color = c.soft, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)); FlowRow { Watch.Often.entries.forEach { Choice(it.label, it == often) { often = it } } }; Text(often.note + if (often == Watch.Often.EACH && s.field == Field.GUST) " A gust that is still in the next reading counts once." else "", color = c.soft, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp)) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Button({ Watch.put(db.sql, Watch.Rule(start?.id ?: 0, s.key, kind, value, hours, if (s.again) often else Watch.Often.ONCE)); done() }) { Text("Save alert") }; TextButton(done) { Text("Cancel") } }
}

/** Settings: the alerts, each with how it stands, and a way to add one. */
@Composable
fun WatchChoice(db: Db, seen: Set<Field>) {
    val c = look(); val senses = remember(seen, Units.celsius, Names.ids(seen).map(Names::given)) { Sense.all(seen) }; var edit by remember { mutableStateOf<Int?>(null) }; val last = remember(Watch.states) { db.lastTime() ?: 0 }
    LaunchedEffect(db) { withContext(Dispatchers.IO) { Watch.load(db.sql) } }
    Text(watchNote, color = c.soft, fontSize = 13.sp); if (Watch.rules.isNotEmpty()) NotesBlocked()
    Watch.rules.forEach { r -> val s = (senses + Sense.BATTERY + Sense.SILENT).firstOrNull { it.key == r.sense }; val st = Watch.states[r.id]
        if (edit == r.id && s != null) Card { WatchEdit(db, senses, r, last) { edit = null } } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(s != null) { edit = r.id }.padding(vertical = 6.dp)) {
                Text(if (s == null) "A sensor not heard for a month" else "${s.name} ${Watch.words(r, s)}".trim(), color = c.ink, fontSize = 15.sp)
                val told = st?.takeIf { it.told > 0 }?.let { "Last: ${it.what}, ${Daily.dayOf(it.told, zone).format(DateTimeFormatter.ofPattern("d MMM"))} at ${clockTime(it.told)}" }
                Text(listOfNotNull(r.often.label.takeIf { r.often != Watch.Often.ONCE }, if (st?.on == true) "True now" else null, told ?: if (st?.on == true) null else "Has not gone off yet").joinToString(". "), color = if (st?.on == true) c.s2 else c.soft, fontSize = 12.sp) }
            TextButton({ Watch.remove(db.sql, r.id) }) { Text("Remove") } } }
    if (edit == 0) Card { WatchEdit(db, senses, null, last) { edit = null } } else TextButton({ edit = 0 }) { Text("+ Add an alert") }
    if (Watch.rules.isNotEmpty()) Text("When each went off, or would have, is under Days, Alerts.", color = c.soft, fontSize = 13.sp)
}

/** The front page: the alerts that are true now. */
@Composable
fun WatchCard(h: Home, open: () -> Unit) {
    val c = look(); val on = Watch.rules.filter { Watch.states[it.id]?.on == true }; if (on.isEmpty()) return; val by = remember(h, Units.celsius) { (Sense.all(h.seen) + Sense.BATTERY + Sense.SILENT).associateBy { it.key } }
    Card(Modifier.clickable(onClick = open)) { on.forEach { r -> by[r.sense]?.let { s -> Text("${s.name} ${Watch.words(r, s)}".trim(), color = c.s2, fontSize = 14.sp, fontWeight = FontWeight.Bold) } } }
}
