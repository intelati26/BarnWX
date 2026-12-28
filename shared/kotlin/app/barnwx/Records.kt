package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter

private val date = DateTimeFormatter.ofPattern("d MMM yyyy")
private val short = DateTimeFormatter.ofPattern("d MMM")

/** A run of calendar days in a row that all passed. */
class Run(val from: LocalDate, val to: LocalDate, val days: Int)

/**
 * Runs of days for which [passes] is true, oldest first, after StationComparisonScripts' consecutive_days.py: a missing day ends a run.
 * [passes] returns null for a day too incomplete to tell. That ends a run too, unless it is the newest day, which is still under way.
 */
fun runs(newestFirst: List<Day>, passes: (Day) -> Boolean?): List<Run> {
    val out = ArrayList<Run>(); var from: LocalDate? = null; var to: LocalDate? = null
    fun close() { val a = from; val b = to; if (a != null && b != null) out += Run(a, b, (b.toEpochDay() - a.toEpochDay()).toInt() + 1); from = null; to = null }
    for (i in newestFirst.indices.reversed()) {
        val d = newestFirst[i]; val ok = passes(d)
        if (ok == null && i == 0) break
        if (to != null && to != d.date.minusDays(1)) close()
        if (ok == true) { if (from == null) from = d.date; to = d.date } else close()
    }
    close()
    return out
}

/** What days can be counted by. [high] and [low] ends of a day can only move one way as it goes on, so part of a day can already settle them. */
private class Measure(val key: String, val name: String, val of: (Day) -> Float, val sure: (Day) -> Boolean, val settled: (above: Boolean, passed: Boolean) -> Boolean)
private val measures = listOf(
    Measure("high", "High", { it.tmax }, { it.whole && !it.highOpen }, { above, passed -> above == passed }),
    Measure("low", "Low", { it.tmin }, { it.whole && !it.lowOpen }, { above, passed -> above != passed }),
    Measure("mean", "Mean", { it.tmean }, { it.whole }, { _, _ -> false }),
)

private fun Measure.test(d: Day, above: Boolean, limit: Float): Boolean? {
    val v = of(d); val ok = if (above) v >= limit else v <= limit
    return if (sure(d) || settled(above, ok)) ok else null
}

/** Dry: no rain at all. A wet reading settles the day; a dry one needs the whole day. */
private fun dry(d: Day): Boolean? = if (d.rain.isNaN()) null else if (d.rain > 0.001f) false else if (d.whole) true else null

/** Station records, runs of days past a temperature, and this date in each year. */
@Composable
fun Records(h: Home, open: (Int) -> Unit) {
    val gauge = h.days.any { !it.rain.isNaN() }
    val index = remember(h) { h.days.withIndex().associate { it.value.date to it.index } }
    val go = { d: LocalDate -> index[d]?.let(open); Unit }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > 700.dp
        Page {
            if (wide) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) { Card { Extremes(h, go) } }
                Column(Modifier.weight(1f)) { Climate.normals?.let { n -> Card { Against(h, n, go) } }; Card { Counted(h, go) }; if (gauge) Card { Spells(h, go) }; Card { ThisDate(h, go) } }
            } else { Card { Extremes(h, go) }; Climate.normals?.let { n -> Card { Against(h, n, go) } }; Card { Counted(h, go) }; if (gauge) Card { Spells(h, go) }; Card { ThisDate(h, go) } }
        }
    }
}

@Composable
private fun Title(text: String, note: String = "") {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(text, color = look().ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        if (note.isNotEmpty()) Text("  $note", color = look().soft, fontSize = 12.sp)
    }
}

@Composable
internal fun Line(name: String, value: String, on: LocalDate?, go: (LocalDate) -> Unit, format: DateTimeFormatter = date) {
    val c = look()
    Row(Modifier.fillMaxWidth().clickable(on != null) { on?.let(go) }.padding(vertical = 5.dp)) {
        Text(name, color = c.soft, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, color = c.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Text(on?.format(format) ?: "", color = c.soft, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(92.dp))
    }
}

@Composable
private fun Extremes(h: Home, go: (LocalDate) -> Unit) {
    Title("Station records", "since ${h.days.last().date.format(date)}")
    fun top(days: List<Day>, sign: Int, of: (Day) -> Float) = days.filter { !of(it).isNaN() }.maxByOrNull { sign * of(it) }
    val rows = remember(h) {
        val whole = h.days.filter { it.whole }
        buildList {
            fun put(name: String, days: List<Day>, sign: Int, of: (Day) -> Float, text: (Float) -> String) { top(days, sign, of)?.let { add(Triple(name, text(of(it)), it.date)) } }
            val deg = { v: Float -> Show.TEMP(v, 1) }; val gap = { v: Float -> Show.GAP(v, 1) }
            top(h.days, 1) { it.tmax }?.let { add(Triple("Highest temperature", it.high(1), it.date)) }
            top(h.days, -1) { it.tmin }?.let { add(Triple("Lowest temperature", it.low(1), it.date)) }
            put("Warmest low", whole.filter { !it.lowOpen }, 1, { it.tmin }, deg)
            put("Coolest high", whole.filter { !it.highOpen }, -1, { it.tmax }, deg)
            put("Widest day", h.days, 1, { it.tmax - it.tmin }, gap)
            put("Largest 24-hour rise", h.days.filter { it.d24 > 0 }, 1, { it.d24 }, gap)
            put("Largest 24-hour fall", h.days.filter { it.d24 < 0 }, -1, { it.d24 }, gap)
            put("Highest dew point", h.days, 1, { it.dmax }, deg)
            put("Lowest dew point", h.days, -1, { it.dmin }, deg)
            put("Wettest day", h.days.filter { it.rain > 0 }, 1, { it.rain }) { Show.RAIN(it, 2) }
            put("Strongest gust", h.days, 1, { it.gust }) { Show.WIND(it) }
            put("Highest pressure", h.days, 1, { it.pmax }) { "${num(it, 1)} hPa" }
            put("Lowest pressure", h.days, -1, { it.pmin }) { "${num(it, 1)} hPa" }
            put("Most lightning", h.days.filter { it.strikes > 0 }, 1, { it.strikes }) { "${it.toInt()} strikes" }
        }
    }
    rows.forEach { (name, value, on) -> Line(name, value, on, go) }
}

/** Days past a chosen temperature: how many each year, the longest runs, and the run under way. The choice is a setting, so it is in backups. */
@Composable
private fun Counted(h: Home, go: (LocalDate) -> Unit) {
    val c = look()
    var saved by remember { mutableStateOf(Settings.get(h.db.sql, "count_days") ?: "low below 32") }
    val p = saved.split(' ')
    val m = measures.firstOrNull { it.key == p.getOrNull(0) } ?: measures[0]
    val above = p.getOrNull(1) != "below"; val shown = Units.degree(p.getOrNull(2)?.toFloatOrNull()?.coerceIn(-60f, 130f) ?: 32f); val limit = Units.ofDegree(shown)
    fun pick(m2: Measure = m, above2: Boolean = above, to: Int = shown) { saved = "${m2.key} ${if (above2) "above" else "below"} ${num(Units.ofDegree(to), 1).removeSuffix(".0")}"; Settings.set(h.db.sql, "count_days", saved) }

    val typing = remember { mutableStateOf<TextFieldValue?>(null) }
    Title("Count days")
    Row(verticalAlignment = Alignment.CenterVertically) {
        measures.forEach { Pick(it.name, it.key == m.key) { pick(m2 = it) } }
        Spacer(Modifier.weight(1f))
        Pick(if (above) "at least" else "at most", true) { pick(above2 = !above) }
        Hold("\u2212", "One degree lower") { typing.value = null; pick(to = (shown - 1).coerceAtLeast(Units.limits.first)) }
        Degrees(shown, typing) { pick(to = it) }
        Hold("+", "One degree higher") { typing.value = null; pick(to = (shown + 1).coerceAtMost(Units.limits.last)) }
    }
    val found = remember(h, saved) { runs(h.days) { m.test(it, above, limit) } }
    val years = remember(h, saved) { h.days.groupBy { it.date.year }.toSortedMap(reverseOrder()).map { (y, d) -> y to d.count { m.test(it, above, limit) == true } } }
    Text(years.joinToString("  \u00B7  ") { (y, n) -> "$y: $n days" }, color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(vertical = 4.dp))
    RunLines(found, h, go)
}

@Composable
private fun Spells(h: Home, go: (LocalDate) -> Unit) {
    Title("Dry spells", "days in a row without rain")
    RunLines(remember(h) { runs(h.days, ::dry) }, h, go)
    Spacer(Modifier.height(8.dp))
    Title("Wet spells", "days in a row with rain")
    RunLines(remember(h) { runs(h.days) { dry(it)?.not() } }, h, go)
}

@Composable
private fun Pick(text: String, on: Boolean, go: () -> Unit) {
    val c = look()
    Text(text, color = if (on) c.ink else c.soft, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.clickable(onClick = go).padding(horizontal = 8.dp, vertical = 10.dp))
}

/** A step at a tap, and one after another while it is held. */
@Composable
internal fun Hold(text: String, says: String, step: () -> Unit) {
    val go by rememberUpdatedState(step); val scope = rememberCoroutineScope()
    Text(text, color = look().soft, fontSize = 20.sp, modifier = Modifier.semantics { role = Role.Button; contentDescription = says; onClick { go(); true } }.pointerInput(Unit) {
        var ran = false
        detectTapGestures(onPress = { ran = false; val run = scope.launch { delay(400); ran = true; while (true) { go(); delay(80) } }; tryAwaitRelease(); run.cancel() }, onTap = { if (!ran) go() })
    }.padding(horizontal = 12.dp, vertical = 8.dp))
}

/** The number itself, in the unit shown: a tap on it and it can be typed; the counts follow as it is. */
@Composable
internal fun Degrees(limit: Int, state: MutableState<TextFieldValue?>, set: (Int) -> Unit) {
    val c = look(); val style = TextStyle(color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    var typing by state
    val now = typing
    if (now == null) { Text("$limit\u00B0", style = style.copy(textDecoration = TextDecoration.Underline), modifier = Modifier.clickable(onClickLabel = "Type a temperature") { "$limit".let { typing = TextFieldValue(it, TextRange(0, it.length)) } }.padding(vertical = 8.dp)); return }
    val focus = remember { FocusRequester() }; var had by remember { mutableStateOf(false) }
    BasicTextField(now, { v -> if (Regex("[-\u2212]?[0-9]{0,3}").matches(v.text)) { typing = v; if (v.text != now.text) v.text.replace('\u2212', '-').toIntOrNull()?.takeIf { it in Units.limits }?.let(set) } },
        Modifier.width(48.dp).focusRequester(focus).onFocusChanged { if (it.isFocused) had = true else if (had) typing = null }.padding(vertical = 8.dp), textStyle = style, singleLine = true, cursorBrush = SolidColor(c.ink),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { typing = null }))
    LaunchedEffect(Unit) { focus.requestFocus() }
}

/** The three longest, and the one that reaches today or yesterday (today may not be settled yet). */
@Composable
private fun RunLines(all: List<Run>, h: Home, go: (LocalDate) -> Unit) {
    if (all.isEmpty()) { Text("None stored", color = look().soft, fontSize = 13.sp); return }
    fun text(r: Run) = if (r.days == 1) "1 day" else "${r.days} days"
    val today = h.days.first().date
    val now = all.last().takeIf { it.to >= today.minusDays(if (h.days.first().whole) 0 else 1) }
    Line("Now", now?.let(::text) ?: "none", now?.from, go)
    all.sortedWith(compareByDescending<Run> { it.days }.thenByDescending { it.from }).take(3).forEachIndexed { i, r -> Line(listOf("Longest", "Second", "Third")[i], text(r), r.from, go) }
}

@Composable
private fun ThisDate(h: Home, go: (LocalDate) -> Unit) {
    val today = h.days.first().date
    Title(today.format(short), "in each stored year")
    h.days.filter { it.date.monthValue == today.monthValue && it.date.dayOfMonth == today.dayOfMonth }.forEach { d ->
        Line("${d.date.year}" + if (d.whole) "" else if (d.date == today) ", so far" else ", part of the day", "${d.high()} / ${d.low()}" + if (d.rain > 0) ", ${Show.RAIN(d.rain, 2)}" else "", d.date, go)
    }
}
