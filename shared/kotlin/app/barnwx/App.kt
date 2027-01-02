package app.barnwx

import androidx.compose.ui.graphics.compositeOver
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.YearMonth
import kotlin.math.abs

/** As many columns of cards as fit: one on a phone, more in a wide window. */
private val Columns = GridCells.Adaptive(350.dp)
private val Gap = Arrangement.spacedBy(8.dp)

/** Everything the first screen needs, read in one go from the stored database. */
class Home(val db: Db, val count: Long, val last: Long, val now: Readings, val dayAgo: Float?, val days: List<Day>, val ctx: DayContext, val seen: Set<Field>) {
    private fun over(from: java.time.LocalDate, to: java.time.LocalDate) = days.filter { it.date in from..to }
    private val today = Instant.ofEpochSecond(last).atZone(zone).toLocalDate()
    private val periods = listOf("today" to over(today, today), "yesterday" to over(today.minusDays(1), today.minusDays(1)), "7 days" to over(today.minusDays(6), today),
        "month" to over(today.withDayOfMonth(1), today), "year" to over(today.withDayOfYear(1), today))
    val spans = periods.filter { it.second.isNotEmpty() }.map { (k, v) -> k to Span(v.minOf { it.tmin }, (v.sumOf { it.tmean.toDouble() * it.n } / v.sumOf { it.n }).toFloat(), v.maxOf { it.tmax }) }
    val rain get() = periods.filter { it.first != "yesterday" }.joinToString(" \u00B7 ") { (k, v) -> "$k ${rainSum(v)}" }
}

/** How many of the days had rain: 0.01 inch, one tip of the gauge, or more, as NOAA counts them. */
fun rainDays(days: List<Day>): String = days.count { it.rain >= 0.005f }.let { if (it == 1) "1 day" else "$it days" }
/** The days' rain together; NaN where there is no gauge. */
fun rained(days: List<Day>): Float = days.filter { !it.rain.isNaN() }.let { d -> if (d.isEmpty()) Float.NaN else d.sumOf { it.rain.toDouble() }.toFloat() }

/** The same as text, with ≥ when the gauge was marked as not working on some of them. */
fun rainSum(days: List<Day>): String = rained(days).let { if (it.isNaN()) "-" else (if (days.any { d -> d.gaugeOff }) "\u2265" else "") + Show.RAIN.n(it, 2) }

/**
 * Creates everything the screens watch; to be called before the first one is drawn. Otherwise the widget or a reading thread can be the first
 * to use one of these, in the middle of a drawing, which cannot see things made after it began and fails.
 */
fun prepare() { listOf<Any?>(Sun, themeChoice, Names, Places, Unused, Climate, Nearby, Area, Live, Today, Alerts, Forecast, Drought, SixWeeks, Gauge, Neighbors, Units, Airport, Updates, Watch, Cards, GraphPicks, Elsewhere, Around, NowNote, Folds) }

/** Buttons, switches and dialogs in the app's own blue and grays: one color says "tap this". */
internal fun accented(l: Look, dark: Boolean) = (if (dark) darkColorScheme() else lightColorScheme()).let { s ->
    val on = if (dark) Color.Black else Color.White; val raised = if (dark) Color(0xFF232323) else Color.White; val soft = l.s1.copy(alpha = 0.22f).compositeOver(raised)
    s.copy(primary = l.s1, onPrimary = on, primaryContainer = soft, onPrimaryContainer = l.ink, inversePrimary = l.s1, secondary = l.s1, onSecondary = on, secondaryContainer = soft, onSecondaryContainer = l.ink,
        tertiary = l.s1, onTertiary = on, tertiaryContainer = soft, onTertiaryContainer = l.ink, surfaceTint = l.s1, surface = raised, onSurface = l.ink, surfaceVariant = l.grid, onSurfaceVariant = l.soft, outline = l.soft, outlineVariant = l.grid,
        surfaceContainerLowest = raised, surfaceContainerLow = raised, surfaceContainer = raised, surfaceContainerHigh = raised, surfaceContainerHighest = l.grid) }

/** The whole app. [bars] is told whether the theme is dark, [drawn] is called once the first screen with data is up. */
@Composable
fun Root(place: Place, bench: Boolean = false, bars: (Boolean) -> Unit = {}, drawn: () -> Unit = {}) {
    val dark = isDark()
    SideEffect { bars(dark) }
    MaterialTheme(colorScheme = accented(look(), dark)) {
        var db by remember { mutableStateOf<Db?>(null) }
        var home by remember { mutableStateOf<Home?>(null) }
        var loaded by remember { mutableStateOf(false) }
        var version by remember { mutableIntStateOf(0) }          // bumped when an import adds readings
        var wrong by remember { mutableStateOf<Exception?>(null) }
        LaunchedEffect(version) { try {
            home = withContext(Dispatchers.IO) {
                val d = db ?: Db.shared(place).also { db = it }
                Store.cut(d.sql)
                themeChoice = Settings.get(d.sql, "theme") ?: "auto"; Units.load(d.sql); Names.load(d.sql); Places.load(d.sql); Unused.load(d.sql); Climate.load(d.sql); Area.load(d.sql); Today.load(d.sql); Gauge.load(d.sql); Neighbors.load(d.sql); Watch.load(d.sql); Cards.load(d.sql); GraphPicks.load(d.sql); Elsewhere.load(d.sql); NowNote.load(d.sql)
                d.lastTime()?.let { last ->
                    val days = d.days()
                    val now = d.readings(last - 86400 + 1, last + 1, "24 h, every sensor").let { r -> Live.latest?.takeIf { (t, _) -> t > last && t - last < 7200 }?.let { (t, row) -> r.plus(t, row) } ?: r }.also { it.change = d.change24(it) }
                    Home(d, d.count(), last, now, d.tempNear(now.t.last() - 86400), days, DayContext(days), d.seen(last) + now.seen)
                }
            }
            loaded = true; wrong = null
        } catch (e: Exception) { wrong = e.real(); logBench("not opened: $e") } }
        var told by remember { mutableStateOf(false) }
        LaunchedEffect(home != null) { if (home != null && !told) withFrameNanos { told = true; drawn() } }
        val added = { version++; place.updated() }
        db?.let { d -> if (loaded) { Live.Keep(d.sql, home?.last ?: 0, added); Live.Fresh(d.sql, added); Live.Listen(d.sql, added); Area.Keep(d.sql); Updates.Keep(d.sql) } }
        LaunchedEffect(Live.stored) { if (Live.stored > 0) added() }
        LaunchedEffect(Gauge.changes) { if (Gauge.changes > 0) added() }
        LaunchedEffect(Live.want != null) { if (Live.want != null) place.downloading() }
        // after every update, and now and then without one: that readings stay away can be an alert too
        LaunchedEffect(db, loaded, version, Watch.changes) { val d = db ?: return@LaunchedEffect; if (!loaded) return@LaunchedEffect
            while (true) { try { withContext(Dispatchers.IO) { Watch.check(d) }.let { if (it.isNotEmpty()) place.tell(it) } } catch (e: java.io.IOException) { logBench("alerts: ${e.why}") }; delay(300_000) } }
        LaunchedEffect(Watch.changes) { if (Watch.changes > 0) place.watching() }
        Box(Modifier.fillMaxSize().background(look().page).statusBarsPadding()) {
            val h = home; val d = db
            when {
                h != null -> App(h, bench, added)
                wrong != null -> Unopened(wrong!!, place, { db = null; loaded = false; version++ }) { version++ }
                d != null && loaded -> Page {          // nothing is stored yet
                    Text("No readings yet. Choose where they come from, or import a backup below.", color = look().ink, modifier = Modifier.padding(16.dp))
                    DataScreen(d, 0, emptySet(), added)
                }
                else -> Text("Reading stored data", color = look().soft, modifier = Modifier.padding(16.dp))
            }
        }
    }
}

/** Shown when the stored readings cannot be read: why, and what can be done. */
@Composable
private fun Unopened(e: Exception, place: Place, start: () -> Unit, again: () -> Unit) {
    val c = look(); val scope = rememberCoroutineScope(); var said by remember { mutableStateOf("") }; val bad = Store.damaged(e)
    Page { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("The stored readings could not be opened: ${if (bad) "their file is damaged" else e.why}.", color = c.ink, fontSize = 16.sp)
        Button(again) { Text("Try again") }
        if (bad) {
            Text("Or start again with an empty app, then import a backup or add your keys. The damaged file is kept under another name, not deleted.", color = c.soft, fontSize = 14.sp)
            TextButton({ scope.launch { try { withContext(Dispatchers.IO) { Db.again(place) }; start() } catch (x: Exception) { said = "Not possible: ${x.real().why}" } } }) { Text("Start again") }
        }
        if (said.isNotEmpty()) Text(said, color = c.ink, fontSize = 14.sp)
    } }
}

/** The three sizes of calendar: the page, and what it is called there. */
private val calendars = mapOf("Calendar" to "One month", "Months" to "All months", "Years" to "Years")

@Composable
private fun App(h: Home, bench: Boolean, changed: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(if (bench) "Days" else "Now") }
    var group by rememberSaveable { mutableStateOf<String?>(null) }       // the front tile opened, if any: its key
    var open by rememberSaveable { mutableStateOf<Int?>(null) }           // the day shown in full, as its number: an update can add a day in front
    val graphs = rememberLazyGridState(); val days = rememberLazyGridState()
    var view by rememberSaveable { mutableStateOf(if (bench) "List" else "Calendar") }   // within the Days tab
    var sensor by rememberSaveable { mutableStateOf("temp") }          // whose lows and highs are shown
    var month by rememberSaveable { mutableStateOf(YearMonth.from(Daily.dayOf(h.last, zone)).toString()) }
    val cursor = remember(group, page) { mutableStateOf<Long?>(null) }
    var long by rememberSaveable { mutableLongStateOf(Zoom.DAY) }; var start by rememberSaveable { mutableStateOf<Long?>(null) }          // what the graphs show
    val zoom = Zoom(long, start); val set = { z: Zoom -> long = z.long; start = z.start }
    val i = h.days.indexOfFirst { it.day == open }; val g = group; val own = remember(h, g) { g?.let { Own.sense(it, h.seen) } }          // a card the user made
    LaunchedEffect(h, Climate.normals) { Sun.load(h.db.sql) }
    val show = { at: Int -> open = h.days[at].day }
    if (i >= 0) {
        Back { open = null }
        DayScreen(h, i, show, { set(it); group = null; page = "Graphs"; open = null }) { open = null }
        return
    }
    if (g != null) Back { group = null } else if (page != "Now") Back { page = "Now" }
    val graphed = g != "drought" && degreeOf(g ?: "") == null && (g != null || page == "Graphs"); val (r, ready) = if (graphed) zoomed(h, zoom) else null to true
    // which graphs there are is worked out again only when the readings or a setting change, not on each move of the finger
    val all by remember(h, r) { derivedStateOf { if (r == null || r.size == 0) emptyList() else panels(h.seen + r.seen, Daily.dayOf(r.t.last(), zone)).filter { !(it.hideWhenEmpty && it.empty(r)) } } }
    val picking = g == null && page == "Graphs" && GraphPicks.on
    val telling by remember(h, r) { derivedStateOf { r?.let { telling(all, it) }.orEmpty() } }
    val offered by remember(h, r) { derivedStateOf { if (r == null || r.size == 0) emptyList() else offered(all, h.seen + r.seen) } }
    if ((g == OTHERS || picking && GraphPicks.ids.any(::isBeside)) && r != null && r.size > 0) LaunchedEffect(r.from, r.to, Elsewhere.site) { Elsewhere.fetch(h.db.sql, r.from, r.to, close = true) }
    if (Area.on && graphed && (g == "temp" || g == null) && zoom.start == null) LaunchedEffect(h, Area.hours.first.size) { Area.newest(h.db.sql) }
    if (graphed && (g == "temp" || g == OTHERS || g == null) && zoom.start == null) LaunchedEffect(h, Neighbors.picks) { Neighbors.graphs(h.db.sql) }
    val wind = (if (zoom.start == null) "Wind, past " else "Wind, these ") + Zoom.words(zoom.long)
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (g != null) { Tab("Back") { group = null }; Text(if (g == "drought") "Drought" else if (g == OTHERS) "Yours beside others" else degreeOf(g)?.let { "${it.label} degree days" } ?: own?.name ?: tiles(h.now, h.seen).firstOrNull { it.key == g }?.name ?: "Temperature", color = look().ink, fontSize = 16.sp, fontWeight = FontWeight.Medium) }
            else listOf("Now", "Graphs", "Days", "Settings").forEach { name -> Tab(name, selected = page == name) { page = name } }
            Spacer(Modifier.weight(1f))
            if (cursor.value?.let { r != null && r.size > 0 && it in r.from..r.to } == true) CursorTag(cursor, r!!)
            else if ((page == "Now" || page == "Graphs") && remember(Live.asked) { Live.ready(h.db.sql) }) Tab(if (Live.fetching) "Updating" else "Refresh", !Live.fetching) { Live.tap() }
        }
        if (graphed) ZoomBar(h, zoom, cursor.value, ready, { if (g == null) Choice("Picked", GraphPicks.on) { GraphPicks.only(h.db.sql, !GraphPicks.on) } }, set)
        when {
            g == "drought" -> DroughtPage(h)
            degreeOf(g ?: "") != null -> PageGrid(Columns) { degreePage(h, degreeOf(g!!)!!) }
            graphed && r == null -> Text("Reading stored data", color = look().soft, modifier = Modifier.padding(16.dp))
            graphed && r!!.size == 0 -> Text("No readings are stored for then.", color = look().ink, modifier = Modifier.padding(16.dp))
            g == OTHERS -> PageGrid(GridCells.Fixed(1)) {
                items(offered.filter { isBeside(it.id) }, key = { it.id }) { p -> PanelCard(p, h, r!!, zoom.start == null, cursor) }
                item(key = "places") { Card { PlacesSaid(r!!); Another(h.db.sql) } }
                if (Elsewhere.site != null) item(key = "agree") { AgreeCard(h) { on -> h.days.indexOfFirst { it.date == on }.takeIf { it >= 0 }?.let(show) } }
                if (Neighbors.ready && Neighbors.picks.isNotEmpty()) item(key = "around") { AroundCard(h) { on -> h.days.indexOfFirst { it.date == on }.takeIf { it >= 0 }?.let(show) } }
            }
            g != null -> PageGrid(Columns) {
                items(if (own != null) listOf(Own.graph(own, all)) else telling.filter { g in it.tiles }, key = { it.id }) { p -> PanelCard(p, h, r!!, zoom.start == null, cursor) }
                if (g == "wind") rose(r!!, wind)
                if (g == "temp" && h.spans.isNotEmpty()) item { Card { Ranges(h) } }
                item(key = "highs") { HighsCard(h, if (own != null) setOfNotNull(own.field) else all.filter { g in it.tiles }.flatMap { p -> p.series.map { it.need } }.toSet(), if (own?.key == Heat.KEY) "wbgt" else g, if (h.days.isEmpty()) null else { k -> sensor = k; group = null; page = "Days"; view = "Highs" }, show) }
            }
            picking -> PageGrid(GridCells.Fixed(1)) {          // one under the other, so that the same time is in the same place
                item(key = "picker") { Picker(h.db.sql, offered, r!!) }
                val some = GraphPicks.shown(offered)          // in one piece, so that a picture has them all, on the screen or not
                if (some.isNotEmpty()) item(key = "stack") { Stack(r!!, some.size) { some.forEach { p -> key(p.id) { PanelCard(p, h, r, zoom.start == null, cursor) } } } }
            }
            page == "Graphs" -> PageGrid(Columns, state = graphs) {
                allPanels(r!!, h.seen + r.seen, telling, wind) { p -> PanelCard(p, h, r, zoom.start == null, cursor) }
            }
            page == "Days" && h.days.isEmpty() -> Text("The calendar and records are built from the outdoor temperature, and this station has not sent one yet.", color = look().ink, modifier = Modifier.padding(16.dp))
            page == "Days" -> Column {
                val along = rememberScrollState(); Row(Modifier.fading(along).horizontalScroll(along)) { (listOf("Calendar", "List", "Records", "Highs", "Explore", "Drought") + (if (Area.on) listOf("Area") else emptyList()) + (if (Neighbors.ready) listOf("Nearby") else emptyList()) + (if (Watch.rules.isNotEmpty()) listOf("Alerts") else emptyList())).forEach { name -> Tab(name, selected = if (name == "Calendar") view in calendars else view == name) { if (name != "Calendar" || view !in calendars) view = name } } }
                if (view in calendars) Scroller { calendars.forEach { (name, label) -> Choice(label, view == name) { view = name } } }
                when (view) {
                    "List" -> DayList(h, days, bench, show)
                    "Records" -> Records(h, show)
                    "Highs" -> HighsPage(h, sensor, { sensor = it }, show)
                    "Alerts" -> TimesPage(h, { Folds.show("Your alerts"); page = "Settings" }, show)
                    "Area" -> if (Area.on) Compare(h, show) else view = "Calendar"
                    "Nearby" -> if (Neighbors.ready) NeighborsPage(h) else view = "Calendar"
                    "Explore" -> Explore(h, show)
                    "Drought" -> DroughtPage(h)
                    "Years" -> Years(h, show)
                    "Months" -> MonthList(h) { month = it.toString(); view = "Calendar" }
                    else -> MonthCalendar(h, YearMonth.parse(month), { month = it.toString() }, show)
                }
            }
            page == "Settings" -> Page { DataScreen(h.db, h.count, h.seen, changed) }
            else -> Front(h, { page = "Settings" }, { page = "Days"; view = "Alerts" }) { set(Zoom()); group = it }
        }
    }
}

@Composable
private fun Tab(text: String, enabled: Boolean = true, selected: Boolean = false, onClick: () -> Unit) {
    val c = look(); val near = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }; LaunchedEffect(selected) { if (selected) near.bringIntoView() }          // the page can be opened from elsewhere, with its name off the edge
    Text(text, color = if (!enabled) c.grid else c.ink, fontSize = 14.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.bringIntoViewRequester(near).clip(RoundedCornerShape(8.dp)).clickable(enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 12.dp))
}

/** The picked time, with a way to clear it. */
@Composable
private fun CursorTag(cursor: MutableState<Long?>, r: Readings) {
    val at = cursor.value ?: return
    val t = r.t[nearest(r.t, at)]
    Tab("${stamp(t, r.to - r.from)}  \u2715") { cursor.value = null }
}

@Composable
private fun PanelCard(p: Panel, h: Home, r: Readings, latest: Boolean, cursor: MutableState<Long?>) {
    Card { PanelView(p, r, cursor); if (p.id == "rain" && latest && h.days.any { !it.rain.isNaN() }) Text(h.rain + Show.RAIN.unit, color = look().soft, fontSize = 12.sp); if (p.id == "d24") h.ctx.rare(r)?.let { Text(it, color = look().soft, fontSize = 12.sp) } }
}

/** The graphs up to the last of the wind's own, and the ones after: the wind rose goes between. */
private fun aroundWind(all: List<Panel>) = (all.indexOfLast { it.id == "wind" || it.id == "dir" } + 1).let { all.take(it) to all.drop(it) }
/** The wind rose of these readings, if the station has a wind vane. */
private fun LazyGridScope.rose(r: Readings, title: String) { if (Field.DIR in r.seen && Field.WIND in r.seen) item(key = "rose") { Card { DayWind(r.raw ?: r, title) } } }

private fun LazyGridScope.panelItems(r: Readings, ctx: DayContext, seen: Set<Field>, cursor: MutableState<Long?>) {
    allPanels(r, seen, telling(panels(seen, Daily.dayOf(r.from, zone)).filter { !(it.hideWhenEmpty && it.empty(r)) }, r), "Wind through the day") { p -> Card { PanelView(p, r, cursor); if (p.id == "d24") ctx.rare(r)?.let { Text(it, color = look().soft, fontSize = 12.sp) } } }
}

/** Every graph, the weather first and then, under a heading of their own, the ones from inside the house. */
private fun LazyGridScope.allPanels(r: Readings, seen: Set<Field>, all: List<Panel>, wind: String, card: @Composable (Panel) -> Unit) {
    val (inside, outside) = all.partition { it.indoor }; val (first, rest) = aroundWind(outside)
    fun put(some: List<Panel>) = items(some, key = { it.id }, contentType = { "panel" }) { p -> card(p) }
    put(first); if (first.isNotEmpty()) rose(r, wind); put(rest)
    item(key = "others") { Card { Others(r, seen) } }
    item(key = "batteries") { Card { Batteries(r, seen) } }
    if (seen.none { Places.indoors(it) }) return
    item(key = "indoors", span = { GridItemSpan(maxLineSpan) }) { Text("Indoors", color = look().ink, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 2.dp)) }
    put(inside)
    if (others(r, seen, true).isNotEmpty()) item(key = "others in") { Card { Others(r, seen, true) } }
}

@Composable
fun Card(modifier: Modifier = Modifier, wash: Color = Color.Transparent, content: @Composable ColumnScope.() -> Unit) {
    val c = look(); val shape = RoundedCornerShape(12.dp); val shot = rememberShot()
    Column(Modifier.padding(vertical = 4.dp).taken(shot).then(modifier).fillMaxWidth().clip(shape).background(c.card).background(wash)
        .then(if (c.card == c.page) Modifier.border(1.dp, c.grid, shape) else Modifier).padding(10.dp)) { CompositionLocalProvider(LocalShot provides shot) { content() } }
}

@Composable
private fun DayList(h: Home, state: LazyGridState, bench: Boolean, open: (Int) -> Unit) {
    val cache = remember(h) { HashMap<Int, Readings>() }; val nights = remember(h) { HashMap<Int, Night?>() }
    PageGrid(Columns, state = state) {
        itemsIndexed(h.days, key = { _, d -> d.day }, contentType = { _, _ -> "day" }) { i, d ->
            val pts by produceState(cache[d.day], d.day, h) {
                if (value == null || cache[d.day] == null) value = withContext(Dispatchers.IO) { h.db.readings(d.start, d.end, "day line", listOf(Field.TEMP, Field.DEW, Field.SOLAR)) }.also { cache[d.day] = it }
            }
            val night by produceState(nights[d.day], d.day, h) { if (d.day !in nights) value = withContext(Dispatchers.IO) { h.db.night(d) }.also { nights[d.day] = it } }
            DayCard(d, i, h.ctx, pts, night) { open(i) }
        }
    }
    if (bench) ScrollBench(state)
}

/** The release 1 panels for one past day, midnight to midnight. */
@Composable
private fun DayScreen(h: Home, i: Int, go: (Int) -> Unit, zoom: (Zoom) -> Unit, close: () -> Unit) {
    val d = h.days[i]
    val cursor = remember(d.day) { mutableStateOf<Long?>(null) }
    val r by produceState<Readings?>(null, d.day, h) { value = withContext(Dispatchers.IO) { h.db.readings(d.start, d.end, "one day, every sensor").also { it.change = h.db.change24(it) } } }
    val night by produceState<Pair<Int, Night?>?>(null, d.day, h) { value = withContext(Dispatchers.IO) { d.day to h.db.night(d) } }
    val list = rememberLazyGridState()
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tab("Back", onClick = close)
            Tab("\u2039 Earlier", i < h.days.size - 1) { go(i + 1) }
            Tab("Later \u203A", i > 0) { go(i - 1) }
            Spacer(Modifier.weight(1f))
            r?.takeIf { it.from == d.start && it.size > 0 }?.let { CursorTag(cursor, it) }
        }
        PageGrid(Columns, state = list) {
            item(key = "card", span = { GridItemSpan(maxLineSpan) }) { DayCard(d, i, h.ctx, r?.takeIf { it.from == d.start }, night?.takeIf { it.first == d.day }?.second) {} }
            item(key = "sun and moon", span = { GridItemSpan(maxLineSpan) }) { SunMoonCard(d.date, skyPlace(h.db.sql), false) }
            item(key = "zoom", span = { GridItemSpan(maxLineSpan) }) { Scroller { Text(cursor.value?.let { "Zoom in at ${clockTime(it)}:" } ?: "Zoom in:", color = look().soft, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp))
                listOf(2, 4, 8, 12).map { it * Zoom.HOUR }.forEach { n -> Choice(Zoom.name(n), false) { zoom(Zoom(Zoom.DAY, d.start).length(n, cursor.value, h.now.t.last())) } } } }
            r?.takeIf { it.from == d.start && it.size > 0 }?.let { panelItems(it, h.ctx, h.seen + it.seen, cursor) }
        }
    }
}

/** Low to high for today, yesterday, the week, month and year. */
@Composable
private fun Ranges(h: Home) {
    val lo = h.spans.minOf { it.second.lo }; val hi = h.spans.maxOf { it.second.hi }
    h.spans.forEach { (label, s) -> RangeRow(label, s, lo, hi) }
}

/** One period as a bar from its low to its high, the mean as a dot; every row shares one scale. */
@Composable
private fun RangeRow(label: String, s: Span, scaleLo: Float, scaleHi: Float) {
    val c = look(); val measurer = rememberTextMeasurer(); val style = TextStyle(fontSize = 11.sp, color = c.ink)
    Row(Modifier.fillMaxWidth().height(38.dp)) {
        Text(label, Modifier.width(70.dp), fontSize = 12.sp, color = c.soft)
        Canvas(Modifier.weight(1f).fillMaxHeight()) {
            val pad = 8.dp.toPx(); val y = 9.dp.toPx()
            fun x(v: Float) = pad + (size.width - 2 * pad) * (v - scaleLo) / (scaleHi - scaleLo).coerceAtLeast(1f)
            drawLine(c.grid, Offset(0f, y), Offset(size.width, y), 2.dp.toPx())
            drawLine(c.s1, Offset(x(s.lo), y), Offset(x(s.hi), y), 6.dp.toPx(), StrokeCap.Round)
            drawCircle(c.card, 5.dp.toPx(), Offset(x(s.mean), y)); drawCircle(c.ink, 3.dp.toPx(), Offset(x(s.mean), y))
            val a = measurer.measure(Show.TEMP.n(s.lo, 1), style); val b = measurer.measure(Show.TEMP.n(s.hi, 1), style)
            // keep the two numbers apart on a day with a narrow range
            var ax = (x(s.lo) - a.size.width / 2f).coerceAtLeast(0f); var bx = (x(s.hi) - b.size.width / 2f).coerceAtMost(size.width - b.size.width)
            val short = ax + a.size.width + 6.dp.toPx() - bx
            if (short > 0) { ax = (ax - short / 2).coerceAtLeast(0f); bx = (ax + a.size.width + 6.dp.toPx()).coerceAtMost(size.width - b.size.width) }
            drawText(a, topLeft = Offset(ax, y + 6.dp.toPx())); drawText(b, topLeft = Offset(bx, y + 6.dp.toPx()))
        }
    }
}

/** Scrolls the day cards down and back and logs frame times. */
@Composable
private fun ScrollBench(state: ScrollableState) {
    val px = with(LocalDensity.current) { 7920.dp.toPx() }
    LaunchedEffect(Unit) {
        delay(1500)
        val frames = ArrayList<Long>(4000); var prev = 0L
        val watch = launch { while (true) withFrameNanos { t -> if (prev != 0L) frames += (t - prev); prev = t } }
        repeat(6) { state.animateScrollBy(px, tween(1400)) }; repeat(6) { state.animateScrollBy(-px, tween(1400)) }
        watch.cancel()
        val ms = frames.map { it / 1e6 }.sorted(); fun p(q: Double) = ms[((ms.size - 1) * q).toInt()]
        logBench("scroll day cards: ${ms.size} frames, ms p50 %.1f p95 %.1f p99 %.1f max %.1f; over 20 ms: %d; over 34 ms: %d".format(p(.5), p(.95), p(.99), ms.last(), ms.count { it > 20 }, ms.count { it > 34 }))
    }
}
