package app.barnwx

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.YearMonth
import kotlin.math.abs

private const val TAG = "BENCH"

/** Everything the first screen needs, read in one go from the stored database. */
class Home(val db: Db, val count: Long, val last: Long, val now: Readings, val dayAgo: Float?, val days: List<Day>, val ctx: DayContext) {
    private fun over(from: java.time.LocalDate, to: java.time.LocalDate) = days.filter { it.date in from..to }
    private val today = Instant.ofEpochSecond(last).atZone(zone).toLocalDate()
    private val periods = listOf("today" to over(today, today), "yesterday" to over(today.minusDays(1), today.minusDays(1)), "7 days" to over(today.minusDays(6), today),
        "month" to over(today.withDayOfMonth(1), today), "year" to over(today.withDayOfYear(1), today))
    val spans = periods.filter { it.second.isNotEmpty() }.map { (k, v) -> k to Span(v.minOf { it.tmin }, (v.sumOf { it.tmean.toDouble() * it.n } / v.sumOf { it.n }).toFloat(), v.maxOf { it.tmax }) }
    val rain = periods.filter { it.first != "yesterday" }.joinToString(" \u00B7 ") { (k, v) -> "$k ${num(v.sumOf { it.rain.toDouble() }.toFloat(), 2)}" }
}

class MainActivity : ComponentActivity() {
    private var drawnLogged = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val sinceProcess = { SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() }
        Log.i(TAG, "onCreate at +${sinceProcess()} ms since process start")
        val bench = intent.getBooleanExtra("bench", false)
        setContent {
            val dark = isDark()
            SideEffect {          // status and navigation bar icons must contrast with the chosen theme, not the phone's
                val bars = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(bars, bars)
            }
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                var home by remember { mutableStateOf<Home?>(null) }
                var version by remember { mutableIntStateOf(0) }          // bumped when an import adds readings
                LaunchedEffect(version) {
                    home = withContext(Dispatchers.IO) {
                        val db = home?.db ?: Db(applicationContext)
                        themeChoice = Settings.get(db.sql, "theme") ?: "auto"
                        db.lastTime()?.let { last ->
                            val days = db.days()
                            Home(db, db.count(), last, db.readings(last - 86400 + 1, last + 1, "24 h, every sensor"), db.tempNear(last - 86400), days, DayContext(days))
                        }
                    }
                }
                LaunchedEffect(home != null) {
                    if (home != null) withFrameNanos {
                        if (!drawnLogged) {
                            drawnLogged = true
                            Log.i(TAG, "first frame with data at +${sinceProcess()} ms since process start")
                            reportFullyDrawn()
                        }
                    }
                }
                Box(Modifier.fillMaxSize().background(look().page).statusBarsPadding()) {
                    val h = home
                    if (h == null) Text("Reading stored data", color = look().soft, modifier = Modifier.padding(16.dp)) else App(h, bench) { version++ }
                }
            }
        }
    }
}

@Composable
private fun App(h: Home, bench: Boolean, changed: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(if (bench) "Days" else "Now") }
    var group by rememberSaveable { mutableStateOf<String?>(null) }       // the front tile opened, if any
    var open by rememberSaveable { mutableStateOf<Int?>(null) }           // the day shown in full, as an index into h.days
    val graphs = rememberLazyListState(); val days = rememberLazyListState()
    var view by rememberSaveable { mutableStateOf(if (bench) "List" else "Calendar") }   // within the Days tab
    var month by rememberSaveable { mutableStateOf(YearMonth.from(h.days.first().date).toString()) }
    val cursor = remember(h, group, page) { mutableStateOf<Long?>(null) }
    val i = open; val g = group
    if (i != null) {
        BackHandler { open = null }
        DayScreen(h, i, { open = it }) { open = null }
        return
    }
    if (g != null) BackHandler { group = null } else if (page != "Now") BackHandler { page = "Now" }
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (g != null) { Tab("Back") { group = null }; Text(g, color = look().ink, fontSize = 16.sp, fontWeight = FontWeight.Medium) }
            else listOf("Now", "Graphs", "Days", "Settings").forEach { name -> Tab(name, selected = page == name) { page = name } }
            Spacer(Modifier.weight(1f))
            CursorTag(cursor, h.now)
        }
        when {
            g != null -> LazyColumn(contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
                items(panels.filter { it.title in groups.getValue(g) && !(it.hideWhenEmpty && it.empty(h.now)) }, key = { it.title }) { p -> PanelCard(p, h, cursor) }
                if (g == "Temperature") item { Card { Ranges(h) } }
            }
            page == "Graphs" -> LazyColumn(state = graphs, contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
                items(panels.filter { !(it.hideWhenEmpty && it.empty(h.now)) }, key = { it.title }, contentType = { "panel" }) { p -> PanelCard(p, h, cursor) }
                item(key = "batteries") { Card { Batteries(h.now) } }
            }
            page == "Days" -> Column {
                Row { listOf("Calendar", "Months", "List").forEach { name -> Tab(name, selected = view == name) { view = name } } }
                when (view) {
                    "List" -> DayList(h, days, bench) { open = it }
                    "Months" -> MonthList(h) { month = it.toString(); view = "Calendar" }
                    else -> MonthCalendar(h, YearMonth.parse(month), { month = it.toString() }) { open = it }
                }
            }
            page == "Settings" -> Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) { DataScreen(h.db, h.count, changed) }
            else -> Front(h) { group = it }
        }
    }
}

@Composable
private fun Tab(text: String, enabled: Boolean = true, selected: Boolean = false, onClick: () -> Unit) {
    val c = look()
    Text(text, color = if (!enabled) c.grid else c.ink, fontSize = 14.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 12.dp))
}

/** The picked time, with a way to clear it. */
@Composable
private fun CursorTag(cursor: MutableState<Long?>, r: Readings) {
    val at = cursor.value ?: return
    val t = r.t[nearest(r.t, at)]
    Tab("${clockTime(t)}  \u2715") { cursor.value = null }
}

@Composable
private fun PanelCard(p: Panel, h: Home, cursor: MutableState<Long?>) {
    Card { PanelView(p, h.now, cursor); if (p.title == "Rain") Text("${h.rain} in", color = look().soft, fontSize = 12.sp) }
}

private fun LazyListScope.panelItems(r: Readings, cursor: MutableState<Long?>) {
    items(panels.filter { !(it.hideWhenEmpty && it.empty(r)) }, key = { it.title }, contentType = { "panel" }) { p -> Card { PanelView(p, r, cursor) } }
    item(key = "batteries") { Card { Batteries(r) } }
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = look(); val shape = RoundedCornerShape(12.dp)
    Column(Modifier.padding(vertical = 4.dp).then(modifier).fillMaxWidth().clip(shape).background(c.card)
        .then(if (c.card == c.page) Modifier.border(1.dp, c.grid, shape) else Modifier).padding(10.dp), content = content)
}

@Composable
private fun DayList(h: Home, state: LazyListState, bench: Boolean, open: (Int) -> Unit) {
    val cache = remember(h) { HashMap<Int, Readings>() }
    LazyColumn(state = state, contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
        itemsIndexed(h.days, key = { _, d -> d.day }, contentType = { _, _ -> "day" }) { i, d ->
            val pts by produceState(cache[d.day], d.day, h) {
                if (value == null || cache[d.day] == null) value = withContext(Dispatchers.IO) { h.db.readings(d.start, d.end, "day line", listOf(Field.TEMP, Field.DEW)) }.also { cache[d.day] = it }
            }
            DayCard(d, i, h.ctx, pts) { open(i) }
        }
    }
    if (bench) ScrollBench(state)
}

/** The release 1 panels for one past day, midnight to midnight. */
@Composable
private fun DayScreen(h: Home, i: Int, go: (Int) -> Unit, close: () -> Unit) {
    val d = h.days[i]
    val cursor = remember(i) { mutableStateOf<Long?>(null) }
    val r by produceState<Readings?>(null, i) { value = withContext(Dispatchers.IO) { h.db.readings(d.start, d.end, "one day, every sensor") } }
    val list = rememberLazyListState()
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tab("Back", onClick = close)
            Tab("\u2039 Earlier", i < h.days.size - 1) { go(i + 1) }
            Tab("Later \u203A", i > 0) { go(i - 1) }
            Spacer(Modifier.weight(1f))
            r?.takeIf { it.from == d.start && it.size > 0 }?.let { CursorTag(cursor, it) }
        }
        LazyColumn(state = list, contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            item(key = "card") { DayCard(d, i, h.ctx, r?.takeIf { it.from == d.start }) {} }
            r?.takeIf { it.from == d.start && it.size > 0 }?.let { panelItems(it, cursor) }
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
            val a = measurer.measure(num(s.lo, 1), style); val b = measurer.measure(num(s.hi, 1), style)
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
private fun ScrollBench(state: LazyListState) {
    val px = with(LocalDensity.current) { 7920.dp.toPx() }
    LaunchedEffect(Unit) {
        delay(1500)
        val frames = ArrayList<Long>(4000); var prev = 0L
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(t: Long) { if (prev != 0L) frames += (t - prev); prev = t; Choreographer.getInstance().postFrameCallback(this) }
        }
        Choreographer.getInstance().postFrameCallback(cb)
        repeat(6) { state.animateScrollBy(px, tween(1400)) }; repeat(6) { state.animateScrollBy(-px, tween(1400)) }
        Choreographer.getInstance().removeFrameCallback(cb)
        val ms = frames.map { it / 1e6 }.sorted(); fun p(q: Double) = ms[((ms.size - 1) * q).toInt()]
        Log.i(TAG, "scroll day cards: ${ms.size} frames, ms p50 %.1f p95 %.1f p99 %.1f max %.1f; over 20 ms: %d; over 34 ms: %d".format(p(.5), p(.95), p(.99), ms.last(), ms.count { it > 20 }, ms.count { it > 34 }))
    }
}
