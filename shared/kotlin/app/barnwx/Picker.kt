package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.IOException
import kotlin.math.abs

// The graphs the user picks to see together, one under the other, and the ones that put other places beside the user's station.

/** Which graphs were picked, in that order, and whether only they are shown. Both are in backups. */
object GraphPicks {
    private const val KEY = "graphs_picked"; private const val ON = "graphs_only_picked"
    var ids by mutableStateOf(emptyList<String>()); private set
    var on by mutableStateOf(false); private set
    fun load(db: Sql) { ids = Settings.get(db, KEY).orEmpty().split(',').filter { it.isNotEmpty() }.distinct(); on = Settings.get(db, ON) == "1" }
    fun only(db: Sql, yes: Boolean) { on = yes; if (yes) Settings.set(db, ON, "1") else Settings.remove(db, ON) }
    /** Adds a graph after the others, or takes it away. */
    fun toggle(db: Sql, id: String) { ids = if (id in ids) ids - id else ids + id; if (ids.isEmpty()) Settings.remove(db, KEY) else Settings.set(db, KEY, ids.joinToString(",")) }
    /** Those of [all] that were picked. One whose sensor is silent for now keeps its place among the [ids]. */
    fun shown(all: List<Panel>) = ids.mapNotNull { id -> all.firstOrNull { it.id == id } }
}

/**
 * An airport beside the user's own station: its reports for the time the graphs show, and for the last days the wind and pressure of every five minutes where there are any, kept in memory only and never mixed with the user's readings.
 * Which one it is tells about where the user lives, so it is stored as a secret and stays out of backups.
 */
object Elsewhere {
    private const val KEY = "beside_airport_key"
    /** No longer stretch is asked for at once: it is a megabyte or more a year. */
    const val MOST = 120 * 86400L
    private const val AGAIN = 600L
    var site by mutableStateOf<Airport.Site?>(null); private set
    var lines by mutableStateOf(emptyMap<Field, Pair<LongArray, FloatArray>>()); private set
    var said by mutableStateOf(""); private set
    private var have = 0L..-1L; private var asked = 0L; private var reports = emptyList<Pair<Long, Array<Long?>>>()
    private var fast = emptyList<Pair<Long, Array<Long?>>>(); private var held = 0L..-1L; private var tried = 0L; private var failed = 0L; private var none = false          // the five-minute ones; none: this airport has none

    fun load(db: Sql) { val s = Settings.get(db, KEY)?.let(Airport::site); if (s?.id != site?.id) forget(); site = s }
    fun choose(db: Sql, s: Airport.Site?) { if (s == null) Settings.remove(db, KEY) else Settings.set(db, KEY, s.text()); forget(); site = s }
    private fun forget() { lines = emptyMap(); reports = emptyList(); said = ""; have = 0L..-1L; asked = 0; fast = emptyList(); held = 0L..-1L; tried = 0; failed = 0; none = false }

    private fun draw() { val all = (reports + fast.filter { it.first in have }).distinctBy { it.first }.sortedBy { it.first }
        lines = listOf(Field.TEMP, Field.DEW, Field.RH, Field.WIND, Field.PRES).associateWith { f -> all.filter { it.second[f.ordinal] != null }.let { l -> l.map { it.first }.toLongArray() to l.map { it.second[f.ordinal]!! / f.scale }.toFloatArray() } } }

    /** Fetches the reports between two times, unless they are here. The newest are asked for again after ten minutes. [close]: with those of every five minutes, which only the graphs of wind and pressure need. */
    suspend fun fetch(db: Sql, from: Long, to: Long, now: Long = System.currentTimeMillis() / 1000, close: Boolean = false) { regular(db, from, to, now); if (close && lines.isNotEmpty()) closer(db, from, to, now) }

    /** The five-minute reports of the last days, added to the others once those are drawn. Without them the graph is as good as before, so a failure is not mentioned. */
    private suspend fun closer(db: Sql, from: Long, to: Long, now: Long) {
        val s = site ?: return; val a = from - 7200; val b = minOf(to + 7200, now); if (none || now - a > Airport.RECENT) return
        if (now - failed < AGAIN || a >= held.first && (b <= held.last || now - tried < AGAIN)) return
        val more = a >= held.first && b > held.last && now - held.last < Airport.RECENT; val since = if (more) held.last - 7200 else a          // they can come in half an hour late
        try { val new = Airport.fast(db, s, since, b); if (site?.id != s.id) return
            if (new.isEmpty() && b - since >= 6 * 3600) none = true
            fast = if (more) (new + fast).distinctBy { it.first } else new; held = (if (more) held.first else a)..b; tried = now; draw()
        } catch (e: IOException) { if (site?.id == s.id) failed = now }
    }

    private suspend fun regular(db: Sql, from: Long, to: Long, now: Long) {
        val s = site ?: return
        if (to - from > MOST) { lines = emptyMap(); have = 0L..-1L; said = "${s.name} is drawn for up to ${MOST / 86400} days at once"; return }
        val a = from - 7200; val b = minOf(to + 7200, now)
        if (a >= have.first && (b <= have.last || now - asked < AGAIN)) return
        delay(400)          // the user may be on the way to another time
        try { said = "Fetching ${s.name}"
            // what is here stays, and only what came since is asked for; two hours again, for late reports
            val more = a >= have.first && b > have.last && now - have.last < Airport.RECENT; val since = if (more) have.last - 7200 else a
            val new = if (now - since <= Airport.RECENT) Airport.recent(db, s, since, b, now) else Airport.reports(db, s, since, b); if (site?.id != s.id) return
            val got = if (more) (reports + new).distinctBy { it.first }.sortedBy { it.first } else new; reports = got
            have = (if (more) have.first else a)..b; asked = now; draw(); said = if (got.isEmpty()) "${s.name} has no reports for then" else ""
        } catch (e: IOException) { said = "${s.name} not fetched: ${e.why}" } catch (e: CancellationException) { said = ""; throw e }
    }
}

private const val BESIDE = "beside_"
internal fun isBeside(id: String) = id.startsWith(BESIDE)

/** A graph for each thing that the user's station and at least one other place can be compared by. */
internal fun besides(seen: Set<Field>): List<Panel> {
    val near = Neighbors.picks.takeIf { Neighbors.ready }.orEmpty(); val port = Elsewhere.site; if (near.isEmpty() && port == null) return emptyList()
    val temps = Neighbors.lines; val more = Neighbors.more; val hours = Elsewhere.lines
    fun one(f: Field, title: String, show: Show, unit: String, dec: Int, least: Float, from: Float? = null, to: Float? = null, limits: List<Limit> = emptyList()): Panel? {
        if (f !in seen) return null
        val others = near.mapIndexed { k, p -> Series(p.name, pickColor(k), need = f, extra = true) { between(if (f == Field.TEMP) temps[p.id] else more[p.id]?.get(f), it.t, 1800, 600) } } +
            listOfNotNull(port?.takeIf { f != Field.GUST }?.let { s -> Series(s.name, { it.ink }, need = f, extra = true) { between(hours[f], it.t, 9000, 5400) } })          // airports name a gust only when there is one
        if (others.isEmpty()) return null
        return Panel(BESIDE + f.col, "$title beside others", show, unit, dec, listOf(Series("Yours", slotColor(1), need = f) { it[f] }) + others, emptyList(), from, to, least, false, false, null,
            { r -> others.singleOrNull()?.let { o -> apart(r[f], o.get(r)) }?.let { "yours ${show.apart(it, dec)}" } }, limits = limits)
    }
    return listOfNotNull(
        one(Field.TEMP, "Temperature", Show.TEMP, Show.TEMP.short, 1, 5f, limits = freezing), one(Field.DEW, "Dew point", Show.TEMP, Show.TEMP.short, 1, 5f), one(Field.RH, "Humidity", Show.PLAIN, "%", 0, 10f, 0f, 100f),
        one(Field.WIND, "Wind speed", Show.WIND, Show.WIND.short, 1, 10f, 0f), one(Field.GUST, "Gusts", Show.WIND, Show.WIND.short, 1, 10f, 0f, limits = gustLimits), one(Field.PRES, "Pressure", Show.PRESS, Show.PRESS.short, 1, 4f))
}
/** How much higher [mine] is than [other] on average, where both have a value; null with fewer than 6 of those. */
internal fun apart(mine: FloatArray, other: FloatArray): Float? { var n = 0; var sum = 0.0; for (i in mine.indices) if (!mine[i].isNaN() && !other[i].isNaN()) { n++; sum += mine[i] - other[i] }; return if (n < 6) null else (sum / n).toFloat() }
/** A difference in words: "1.2 higher". */
private fun Show.apart(d: Float, dec: Int): String { val v = abs(to(d) - to(0f)); val places = maxOf(dec, 1); return num(v, dec(places)).let { if (it.toDoubleOrNull() == 0.0) "the same on average" else "$it ${if (d < 0) "lower" else "higher"} on average" } }

/** How another place compares by temperature: its last report [temp] at [t], how much higher [apart] the user's reading of that time is, and how much on average over the [line], its temperatures at the user's readings. */
internal class Rival(val name: String, val color: (Look) -> Color, val t: Long, val temp: Float, val apart: Float, val mean: Float?, val line: FloatArray)
/** The user's temperatures [r] beside every place there is to compare with. An airport reports once an hour, so it is held against the reading of its own time and not the newest. */
internal fun beside(r: Readings): List<Rival> {
    fun one(name: String, color: (Look) -> Color, l: Pair<LongArray, FloatArray>?, gap: Long, hold: Long): Rival { val mine = r[Field.TEMP]; val k = l?.first?.indexOfLast { it <= r.to + 600 } ?: -1; val line = between(l, r.t, gap, hold)
        val t = if (k < 0) 0L else l!!.first[k]; val temp = if (k < 0) Float.NaN else l!!.second[k]; val i = if (k < 0 || r.size == 0) -1 else nearest(r.t, t)
        return Rival(name, color, t, temp, if (i < 0 || abs(r.t[i] - t) > 900) Float.NaN else mine[i] - temp, apart(mine, line), line) }
    return Neighbors.picks.takeIf { Neighbors.ready }.orEmpty().mapIndexed { k, p -> one(p.name, pickColor(k), Neighbors.lines[p.id], 1800, 600) } + listOfNotNull(Elsewhere.site?.let { one(it.name, { l -> l.ink }, Elsewhere.lines[Field.TEMP], 9000, 5400) })
}
/** The page behind the front card: every graph beside other places, and the choice of them. */
internal const val OTHERS = "others"
/** Whether there is a place to compare with. */
internal fun compared(seen: Set<Field>) = Field.TEMP in seen && (Elsewhere.site != null || Neighbors.ready && Neighbors.picks.isNotEmpty())

/** The front card. It asks for new reports while it can be seen, each place at most every ten minutes. */
@Composable
internal fun BesideCard(h: Home, height: Dp, go: () -> Unit) {
    val c = look(); val r = h.now; val places = remember(h, Neighbors.picks, Neighbors.lines, Elsewhere.site, Elsewhere.lines) { beside(r) }
    LaunchedEffect(h, Neighbors.picks) { Neighbors.graphs(h.db.sql) }; LaunchedEffect(h, Elsewhere.site) { Elsewhere.fetch(h.db.sql, r.from, r.to) }
    fun off(d: Float?) = if (d == null || d.isNaN()) "-" else Show.GAP(abs(d), 1).let { if (it == Show.GAP(0f, 1)) "the same" else "$it ${if (d < 0) "colder" else "warmer"}" }
    Card(Modifier.clickable(onClick = go)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Canvas(Modifier.size(8.dp)) { drawCircle(c.s1) }; Text(" Yours beside others", color = c.soft, fontSize = 11.sp, modifier = Modifier.weight(1f)); Text("${Show.TEMP.short}, last 24 hours", color = c.soft, fontSize = 11.sp) }
        if (places.any { p -> p.line.any { !it.isNaN() } }) LastDay(r, places.asReversed().map { it.line to it.color(c) } + (r[Field.TEMP] to c.s1), 5f, Modifier.fillMaxWidth().height(height))
        @Composable fun RowScope.cell(text: String, wide: Float, color: Color, size: Int = 12) = Text(text, color = color, fontSize = size.sp, textAlign = TextAlign.End, maxLines = 2, modifier = Modifier.weight(wide))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) { Spacer(Modifier.weight(1.5f)); cell("Its last", 0.8f, c.soft, 11); cell("Yours was", 1.2f, c.soft, 11); cell("On average", 1.2f, c.soft, 11) }
        places.forEach { p -> Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1.5f), verticalAlignment = Alignment.CenterVertically) { Canvas(Modifier.size(8.dp)) { drawCircle(p.color(c)) }; Column(Modifier.padding(start = 5.dp)) { Text(p.name, color = c.ink, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis); if (p.t > 0) Text("at ${clockTime(p.t)}", color = c.soft, fontSize = 11.sp, maxLines = 1) } }
            cell(Show.TEMP(p.temp, 1).takeIf { !p.temp.isNaN() } ?: "-", 0.8f, c.ink); cell(off(p.apart), 1.2f, c.ink); cell(off(p.mean), 1.2f, c.ink) } }
        listOf(Elsewhere.said.takeIf { Elsewhere.site != null && !(it.startsWith("Fetching") && Elsewhere.lines.isNotEmpty()) }, Neighbors.said.takeIf { Neighbors.picks.isNotEmpty() }).forEach { if (!it.isNullOrEmpty()) Small(it) }
    }
}

/** Every graph there is to pick from: the page's own, then the ones beside other places. Those hold what "Yours and nearby" does and more. */
internal fun offered(all: List<Panel>, seen: Set<Field>): List<Panel> = besides(seen).let { b -> (if (b.isEmpty()) all else all.filter { it.id != "neighbors" }) + b }

/** The picked graphs, one under the other, and a picture of them all. */
@Composable
internal fun Stack(r: Readings, n: Int, graphs: @Composable () -> Unit) {
    Column { val shot = rememberShot(); SideEffect { shot.name = "graphs" }
    if (n > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { if (shot.said.isNotEmpty()) Small(shot.said); MakePicture(text = "PNG of all $n", shot = shot) }
    Column(Modifier.taken(shot)) { CompositionLocalProvider(LocalShot provides shot) { graphs(); if (shot.taking) Text(stretchOf(r.from, r.to), color = look().soft, fontSize = 12.sp, modifier = Modifier.padding(10.dp)) } }
    }
}

/** What can be picked; folded away once something is. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Picker(db: Sql, all: List<Panel>, r: Readings) {
    val c = look(); var open by rememberSaveable { mutableStateOf(GraphPicks.ids.isEmpty()) }; val far = GraphPicks.ids.any(::isBeside)
    Card {
        Row(Modifier.fillMaxWidth()) {
            Text(if (open) "Tap the graphs to see together. They stand in the order you tap them.  \u25B4" else "Change what is shown  \u25BE", color = if (open) c.soft else c.s1, fontSize = 13.sp, modifier = Modifier.weight(1f).clickable { open = !open }.padding(vertical = 10.dp))
            Text("All graphs", color = c.s1, fontSize = 13.sp, modifier = Modifier.clickable { GraphPicks.only(db, false) }.padding(start = 14.dp, top = 10.dp, bottom = 10.dp))
        }
        if (open) {
            val (beside, own) = all.partition { isBeside(it.id) }; val (inside, outside) = own.partition { it.indoor }
            @Composable fun group(name: String, some: List<Panel>) { if (some.isEmpty()) return
                Small(name); FlowRow { some.forEach { p -> val k = GraphPicks.ids.indexOf(p.id); Choice((if (k >= 0) "${k + 1}. " else "") + p.title.removeSuffix(" beside others"), k >= 0) { GraphPicks.toggle(db, p.id) } } } }
            group("Your station", outside); group("Indoors", inside); group("Yours beside other places", beside)
            Another(db)
        }
        if (far) PlacesSaid(r)
    }
}
@Composable
internal fun PlacesSaid(r: Readings) { if (Elsewhere.said.isNotEmpty()) Small(Elsewhere.said); if (Neighbors.ready && Neighbors.picks.isNotEmpty() && Neighbors.lines.isNotEmpty() && !Neighbors.covers(r)) Small("Nearby stations are only drawn for the last day.") }

/** Chooses the airport, and says where nearby stations come from. */
@Composable
internal fun Another(db: Sql) {
    val c = look(); val scope = rememberCoroutineScope(); val site = Elsewhere.site
    var typing by remember { mutableStateOf(false) }; var typed by remember { mutableStateOf("") }; var some by remember { mutableStateOf("") }
    var found by remember { mutableStateOf(emptyList<Airport.Site>()) }; var said by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }
    if (site != null) Row { Text("Airport: ${site.name} (${site.id})", color = c.ink, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(vertical = 10.dp)); Choice("Remove", false) { Elsewhere.choose(db, null) } }
    else if (!typing) Text("Add an airport to compare with", color = c.s1, fontSize = 13.sp, modifier = Modifier.clickable { typing = true }.padding(horizontal = 8.dp, vertical = 12.dp))
    else {
        Small("Type your state's two letters to see its airports, or an airport's code. The Aviation Weather Center and the Iowa Environmental Mesonet are told the airport and the time shown, not where you are.")
        OutlinedTextField(typed, { typed = it.take(4) }, Modifier.fillMaxWidth(), label = { Text("State or airport code, such as IA or KDSM") }, singleLine = true)
        Row { TextButton({ busy = true; said = "Looking"; found = emptyList(); some = ""; scope.launch { try { found = Airport.find(db, typed); said = "" } catch (e: IOException) { said = "Not found: ${e.why}" } finally { busy = false } } }, enabled = !busy && typed.trim().length >= 2) { Text("Find airports") }
            TextButton({ typing = false }) { Text("Cancel") } }
        if (said.isNotEmpty()) Small(said)
        if (found.size > 12) OutlinedTextField(some, { some = it }, Modifier.fillMaxWidth(), label = { Text("Search these ${found.size}") }, singleLine = true)
        found.filter { some.isBlank() || some.trim().uppercase() in "${it.name} ${it.id}".uppercase() }.forEach { s ->
            Text("${s.name} (${s.id})", color = c.s1, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().clickable { Elsewhere.choose(db, s); typing = false; found = emptyList() }.padding(vertical = 9.dp)) }
    }
    if (Neighbors.picks.isEmpty()) Small(if (Neighbors.ready) "Nearby stations: pick up to ${Neighbors.MOST} on the Nearby page under Days, and they join in here." else "Weather Underground stations can join in too: add your key in Settings, then pick them on the Nearby page under Days.")
}
