package app.ambienttest

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.math.abs

private const val TAG = "BENCH"

/** Everything the first screen needs, read in one go from the stored database. */
class Home(val db: Db, val last: Long, val now: Readings, val dayAgo: Float?, val days: List<Day>, val ctx: DayContext) {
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
            MaterialTheme {
                var home by remember { mutableStateOf<Home?>(null) }
                LaunchedEffect(Unit) {
                    home = withContext(Dispatchers.IO) {
                        val db = Db(applicationContext)
                        db.lastTime()?.let { last ->
                            val days = db.days()
                            Home(db, last, db.readings(last - 86400 + 1, last + 1, "24 h, every sensor"), db.tempNear(last - 86400), days, DayContext(days))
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
                    if (h == null) Text("Reading stored data", color = look().soft, modifier = Modifier.padding(16.dp)) else App(h, bench)
                }
            }
        }
    }
}

@Composable
private fun App(h: Home, bench: Boolean) {
    var open by rememberSaveable { mutableStateOf<Int?>(null) }          // the day shown in full, as an index into h.days
    val list = rememberLazyListState()
    val i = open
    if (i == null) HomeScreen(h, list, bench) { open = it }
    else {
        BackHandler { open = null }
        DayScreen(h, i, { open = it }) { open = null }
    }
}

@Composable
private fun Tab(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = look()
    Text(text, color = if (enabled) c.ink else c.grid, fontSize = 14.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 12.dp))
}

/** The picked time, with a way to clear it. */
@Composable
private fun CursorTag(cursor: MutableState<Long?>, r: Readings) {
    val at = cursor.value ?: return
    val t = r.t[nearest(r.t, at)]
    Tab("${clockTime(t)}  \u2715") { cursor.value = null }
}

private fun LazyListScope.panelItems(r: Readings, cursor: MutableState<Long?>, rainNote: String?) {
    items(panels.filter { !(it.hideWhenEmpty && it.empty(r)) }, key = { it.title }, contentType = { "panel" }) { p ->
        Card { PanelView(p, r, cursor); if (p.title == "Rain" && rainNote != null) Text("$rainNote in", color = look().soft, fontSize = 12.sp) }
    }
    item(key = "batteries") { Card { Batteries(r) } }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(RoundedCornerShape(12.dp)).background(look().card).padding(12.dp)) { content() }
}

@Composable
private fun HomeScreen(h: Home, state: LazyListState, bench: Boolean, open: (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    val cursor = remember { mutableStateOf<Long?>(null) }
    val cache = remember { HashMap<Int, Readings>() }
    val firstDay = 1 + panels.count { !(it.hideWhenEmpty && it.empty(h.now)) } + 1        // tile, panels, batteries
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tab("24 hours") { scope.launch { state.scrollToItem(0) } }
            Tab("Days") { scope.launch { state.scrollToItem(firstDay) } }
            Spacer(Modifier.weight(1f))
            CursorTag(cursor, h.now)
        }
        LazyColumn(state = state, contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            item(key = "tile") { Card { OutdoorsTile(h) } }
            panelItems(h.now, cursor, h.rain)
            itemsIndexed(h.days, key = { _, d -> d.day }, contentType = { _, _ -> "day" }) { i, d ->
                val pts by produceState(cache[d.day], d.day) {
                    if (value == null) value = withContext(Dispatchers.IO) { h.db.readings(d.start, d.end, "day line", listOf(Field.TEMP, Field.DEW)) }.also { cache[d.day] = it }
                }
                DayCard(d, i, h.ctx, pts) { open(i) }
            }
        }
    }
    if (bench) ScrollBench(state, firstDay)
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
            r?.takeIf { it.from == d.start && it.size > 0 }?.let { panelItems(it, cursor, null) }
        }
    }
}

@Composable
private fun OutdoorsTile(h: Home) {
    val c = look(); val r = h.now
    val temp = r.last(Field.TEMP); val feels = r.feels10.lastOrNull { !it.isNaN() } ?: Float.NaN
    val age by produceState(0L) { while (true) { value = (System.currentTimeMillis() / 1000 - h.last).coerceAtLeast(0) / 60; delay(30_000) } }
    Text("Outdoors", color = c.soft, fontSize = 13.sp)
    Text("${num(temp, 1)}\u00B0", color = c.ink, fontSize = 52.sp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Stat("Dew point", "${num(r.last(Field.DEW), 1)}\u00B0")
        Stat("From yesterday", h.dayAgo?.let { val x = temp - it; "${if (x >= 0) "\u2191" else "\u2193"} ${num(abs(x), 1)}\u00B0" } ?: "-")
        Stat(if (temp >= 80f) "Heat index" else if (feels != temp) "Wind chill" else "Feels like", "${num(feels, 1)}\u00B0")
        Stat("Humidity", "${num(r.last(Field.RH), 0)}%")
    }
    val ago = if (age < 60) "$age min ago" else if (age < 2880) "${age / 60} h ${age % 60} min ago" else "${age / 1440} days ago"
    Text("Last stored reading ${Instant.ofEpochSecond(h.last).atZone(zone).format(dayName)} ${clockTime(h.last)}, $ago", color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
    val lo = h.spans.minOf { it.second.lo }; val hi = h.spans.maxOf { it.second.hi }
    h.spans.forEach { (label, s) -> RangeRow(label, s, lo, hi) }
}

@Composable
private fun Stat(label: String, value: String) {
    Column { Text(label, fontSize = 12.sp, color = look().soft); Text(value, fontSize = 18.sp, color = look().ink, fontWeight = FontWeight.Medium) }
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
private fun ScrollBench(state: LazyListState, firstDay: Int) {
    val px = with(LocalDensity.current) { 7920.dp.toPx() }
    LaunchedEffect(Unit) {
        delay(1500)
        val frames = ArrayList<Long>(4000); var prev = 0L
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(t: Long) { if (prev != 0L) frames += (t - prev); prev = t; Choreographer.getInstance().postFrameCallback(this) }
        }
        suspend fun run(name: String, block: suspend () -> Unit) {
            frames.clear(); prev = 0L
            Choreographer.getInstance().postFrameCallback(cb); block(); Choreographer.getInstance().removeFrameCallback(cb)
            val ms = frames.map { it / 1e6 }.sorted(); fun p(q: Double) = ms[((ms.size - 1) * q).toInt()]
            Log.i(TAG, "scroll $name: ${ms.size} frames, ms p50 %.1f p95 %.1f p99 %.1f max %.1f; over 20 ms: %d; over 34 ms: %d".format(p(.5), p(.95), p(.99), ms.last(), ms.count { it > 20 }, ms.count { it > 34 }))
        }
        state.scrollToItem(0)
        run("panels, first time down") { state.animateScrollBy(px / 3, tween(2000)) }
        run("panels, back up") { state.animateScrollBy(-px / 3, tween(2000)) }
        state.scrollToItem(firstDay)
        delay(500)
        run("day cards, down and back") { repeat(6) { state.animateScrollBy(px, tween(1400)) }; repeat(6) { state.animateScrollBy(-px, tween(1400)) } }
    }
}
