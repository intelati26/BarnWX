package app.barnwx

import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val dayMonth = DateTimeFormatter.ofPattern("d MMM")
private val fullDate = DateTimeFormatter.ofPattern("d MMM yyyy")

/** The sets the graphs are sorted into, so the page opens with two short rows. */
private enum class Kind(val label: String) { YEARS("Years"), USUAL("Usual"), LIMITS("Extremes"), RAIN("Rain"), WIND("Wind"), HOURS("Hours"), NEAR("Nearby") }
private enum class View(val label: String, val kind: Kind, val about: String) {
    YEARS("By year", Kind.YEARS, "Every year as one number"), PACE("So far", Kind.YEARS, "This year against every other, day by day"), LATELY("Lately", Kind.YEARS, "The last weeks or months against what is usual"),
    EVERY("Every month", Kind.YEARS, "Each month of each year against its average"), DATE("This date", Kind.YEARS, "One date in every year: how unusual this one is"),
    USUAL("Usual range", Kind.USUAL, "What is normal for each day, and the records"), MONTHS("By month", Kind.USUAL, "The usual temperatures, rain and snow of each month"), OFTEN("How often", Kind.USUAL, "How often each temperature comes up"),
    PAIRS("High and low", Kind.USUAL, "Which highs come with which lows"), STEPS("Day to day", Kind.USUAL, "How much a day differs from the one before"), THEN("Then and now", Kind.USUAL, "The first years of a long record against the last"),
    CHANCE("Chance", Kind.LIMITS, "How many years each day passed the limit"), ENDS("First and last", Kind.LIMITS, "When the first and last day past the limit came"), SPELLS("Streaks", Kind.LIMITS, "The longest runs of days past the limit"),
    ROW("In a row", Kind.LIMITS, "The highest and lowest over some days in a row"), SETS("Record years", Kind.LIMITS, "Which years set the records that still stand"),
    BIG("Big days", Kind.RAIN, "How much of the rain comes from a few large days"), WET("Hours of rain", Kind.RAIN, "How often it rains at your station, by month, time of day and temperature"),
    WIND("Wind rose", Kind.WIND, "Where your wind comes from"), MOIST("Humid wind", Kind.WIND, "Which wind brings humid air, and which dry"), BLOWS("When it blows", Kind.WIND, "Your wind by month, time of day and temperature"),
    HOURLY("By hour", Kind.HOURS, "Each hour of the day in each month at your station"), SEASONS("Through the year", Kind.HOURS, "What is usual for a reading in each week of the year at your station"), CHANGES("Rise and fall", Kind.HOURS, "The largest changes within some hours, and how common each is"),
    RUNS("Hours in a row", Kind.HOURS, "The longest runs of hours past a limit at your station"), FELT("Heat and chill", Kind.HOURS, "How many hours reached each heat index and wind chill"), DAMP("Heat and damp", Kind.HOURS, "How often each temperature and humidity come together at your station"),
    GAPS("You and nearby", Kind.NEAR, "Your station against the ones around it");
    /** From the user's own readings, by months and hours. */
    val readings get() = this == WIND || this == DAMP || this == MOIST || this == FELT
    /** Only ever the user's own station. */
    val own get() = kind == Kind.HOURS || kind == Kind.WIND || this == WET || this == GAPS
    /** Needs a limit of days, whatever way was picked. */
    val limit get() = this == CHANCE || this == ENDS || this == SPELLS
    /** A year becomes one number, in a way that can be picked. */
    val ways get() = this == YEARS || this == PACE
    /** For chosen months only. */
    val months get() = this == YEARS || this == OFTEN || this == PAIRS || this == THEN || readings
    /** What it can be about; a single one is not offered. */
    fun values(snow: Boolean): List<Value> { val white = if (snow) listOf(Value.SNOW) else emptyList(); val temps = listOf(Value.HIGH, Value.LOW, Value.MEAN)
        return when (this) { USUAL, OFTEN, STEPS, THEN -> temps; CHANCE, SPELLS, ENDS, ROW, SETS -> temps + Value.RAIN + white; LATELY -> temps + Value.RAIN; PAIRS, MONTHS -> listOf(Value.HIGH); BIG -> listOf(Value.RAIN); else -> Value.entries.filter { it != Value.SNOW || snow } } }
}

private val spans = listOf("Year" to emptySet(), "Winter" to setOf(12, 1, 2), "Spring" to setOf(3, 4, 5), "Summer" to setOf(6, 7, 8), "Fall" to setOf(9, 10, 11)) + (1..12).map { m -> java.time.Month.of(m).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US) to setOf(m) }
private val dayParts = listOf("All hours" to null, "Morning" to 6..11, "Afternoon" to 12..17, "Evening" to 18..23, "Night" to 0..5)

/** Everything picked on the page; kept as one setting. */
private data class Picked(val view: View, val site: String, val value: Value, val way: Way, val above: Boolean, val limit: Float, val span: Int, val part: Int) {
    fun text() = listOf(view, site, value, way, above, limit, span, part).joinToString("|")
    companion object {
        val first = Picked(View.YEARS, "", Value.HIGH, Way.AVG, true, 90f, 0, 0)
        fun of(s: String?): Picked = try { s!!.split('|').let { Picked(View.valueOf(it[0]), it[1], Value.valueOf(it[2]), Way.valueOf(it[3]), it[4].toBoolean(), it[5].toFloat(), it[6].toInt().also { k -> spans[k] }, it[7].toInt().also { k -> dayParts[k] }) } } catch (e: RuntimeException) { first }
    }
}
private fun amount(v: Float, a: Value, way: Way = Way.TOTAL) = if (v.isNaN()) "-" else if (way == Way.DAYS) "${num(v, 0)} days" else a.show(v, if (a.temp && way == Way.AVG) 1 else a.dec) + if (a >= Value.HEAT) " degree days" else ""

/** Long records in many ways: the user's own station, and the long-term ones around it. */
@Composable
fun Explore(h: Home, open: (Int) -> Unit) {
    val c = look(); val scope = rememberCoroutineScope()
    var k by remember { mutableStateOf(Picked.of(Settings.get(h.db.sql, "explore"))) }
    fun pick(n: Picked) { if (n != k) { k = n; Settings.set(h.db.sql, "explore", n.text()) } }
    val mine = remember(h) { Past.mine(h.days) }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(h) { Nearby.load(h.db); ready = true }
    val site = Nearby.sites.firstOrNull { it.first == k.site }          // a backup may name a station that is not near this one
    val own = site == null
    LaunchedEffect(site, ready) { if (ready && site != null) Nearby.freshen(site.first) }
    val past = if (own) mine else Nearby.records[k.site]
    val values = k.view.values(past?.snows == true); val value = if (k.value in values) k.value else values[0]
    val way = if (k.view.limit) Way.DAYS else if (k.way in value.ways) k.way else value.ways[0]
    val span = if (k.view.months) spans[k.span].second else emptySet()
    val limit = if (value.temp) Units.ofDegree(Units.degree(k.limit)) else amounts(value).minBy { abs(it - k.limit) }          // one that can be picked in the unit shown
    val ask = Ask(value, way, k.above || !value.temp && k.view != View.SPELLS, limit, span)          // only streaks can be of dry days
    val typing = remember { mutableStateOf<TextFieldValue?>(null) }; var adding by remember { mutableStateOf(false) }
    val index = remember(h) { h.days.withIndex().associate { it.value.date to it.index } }
    /** A tapped date opens its day if the user's station has it. */
    val go = { d: LocalDate -> index[d]?.let(open); Unit }
    fun value(v: Value) { val w = if (k.way in v.ways) k.way else v.ways[0]
        pick(if (v.temp == value.temp && v.temp && v != Value.LOW && value != Value.LOW) k.copy(value = v, way = w) else k.copy(value = v, way = w, above = v != Value.LOW, limit = when (v) { Value.LOW -> 32f; Value.RAIN, Value.SNOW -> 1f; else -> 90f })) }

    Page {
        val views = View.entries.filter { (it != View.WIND || Field.DIR in h.seen) && (it != View.DAMP || Field.RH in h.seen) && (it != View.MOIST || Field.DIR in h.seen && Field.DEW in h.seen) && (it != View.WET || Field.RDAY in h.seen) }
        Scroller { Kind.entries.forEach { d -> Choice(d.label, d == k.view.kind) { if (d != k.view.kind) pick(k.copy(view = views.first { it.kind == d })) } } }
        Scroller { views.filter { it.kind == k.view.kind }.forEach { v -> Choice(v.label, v == k.view) { pick(k.copy(view = v)) } } }
        // the graph comes first: which kind it is stays in two rows, and what it is of is folded in one line
        val limited = !k.view.own && values.size > 1 && way == Way.DAYS && (k.view.ways || k.view.limit); val dry = k.view == View.SPELLS
        val now = listOfNotNull(if (k.view == View.GAPS) "Stations" else if (k.view.own) null else site?.let { plain(it.second) } ?: "Your station", value.label.takeIf { !k.view.own && values.size > 1 },
            (if (way == Way.TOP && !value.temp) "Most in a day" else way.label).takeIf { !k.view.own && values.size > 1 && k.view.ways && value.ways.size > 1 && !limited },
            if (!limited) null else (if (k.view.ways) "days " else "") + if (value.temp) (if (ask.above) "at least " else "at most ") + "${Units.degree(limit)}\u00B0" else (if (!dry) "with " else if (ask.above) "at least " else "less than ") + if (limit == amounts(value)[0]) "any" else amountText(limit, value),
            spans[k.span].first.takeIf { k.view.months }, dayParts[k.part].first.takeIf { k.view.readings })
        val unfolded = now.isNotEmpty() && Folds.open("explore")
        if (now.isNotEmpty()) Row(Modifier.folds("explore").padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) { Text(if (unfolded) "Done  \u25B4" else now.joinToString(" \u00B7 ") + "  \u25BE", color = c.s1, fontSize = 13.sp) }
        if (unfolded && (!k.view.own || k.view == View.GAPS)) {
            Scroller { if (ready) Choice(if (adding) "Close" else "+ Add", adding) { adding = !adding }; if (!k.view.own) { Choice("Your station", own) { pick(k.copy(site = "")) }; Nearby.sites.forEach { (id, name) -> Choice(plain(name), id == site?.first) { pick(k.copy(site = id)) } } } }
            if (adding) AddStation { s -> Nearby.add(h.db.sql, s); pick(k.copy(site = s.id)); adding = false }
        }
        if (!unfolded) Text(k.view.about, color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp, bottom = 6.dp)) else Card {
            Text(k.view.about, color = c.soft, fontSize = 12.sp)
            if (!k.view.own && values.size > 1) {
                Scroller { values.forEach { Choice(it.label, it == value) { value(it) } } }
                if (k.view.ways && value.ways.size > 1) Scroller { value.ways.forEach { Choice(if (it == Way.TOP && !value.temp) "Most in a day" else it.label, it == way) { pick(k.copy(way = it)) } } }
                if (way == Way.DAYS && (k.view.ways || k.view.limit)) Limit(value, ask.above, limit, typing, k.view == View.SPELLS) { a, l -> pick(k.copy(above = a, limit = l)) }
            }
            if (k.view.months) Scroller { spans.forEachIndexed { i, s -> Choice(s.first, i == k.span) { pick(k.copy(span = i)) } } }
            if (k.view.readings) Scroller { dayParts.forEachIndexed { i, s -> Choice(s.first, i == k.part) { pick(k.copy(part = i)) } } }
        }
        when {
            k.view == View.WIND -> Card { Wind(h, span, k.part) }
            k.view == View.DAMP -> Card { Damp(h, span, dayParts[k.part].second) }
            k.view == View.HOURLY -> HourOfDay(h)
            k.view == View.CHANGES -> RiseAndFall(h, go)
            k.view == View.MOIST -> Card { MoistWind(h, span, dayParts[k.part].second) }
            k.view == View.WET -> WetHours(h)
            k.view == View.SEASONS -> Seasons(h)
            k.view == View.RUNS -> LongRuns(h, go)
            k.view == View.BLOWS -> WindTimes(h)
            k.view == View.FELT -> FeltHours(h, span, dayParts[k.part].second)
            k.view == View.GAPS -> Gaps(mine) { id -> scope.launch { Nearby.fetch(id) } }
            past == null && !ready -> Text("Reading stored records", color = c.soft, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
            past == null -> Card { Get(site!!) { scope.launch { Nearby.fetch(site.first) } }; if (site.first in Nearby.added && Nearby.busy == null) Text("Remove from the list", color = c.soft, fontSize = 13.sp, modifier = Modifier.clickable { Nearby.remove(h.db.sql, site.first); pick(k.copy(site = "")) }.padding(vertical = 8.dp)) }
            else -> {
                key(k.view, ask, past.id) { when (k.view) {
                    View.DATE -> ThisDate(past, mine, value, own, site?.let { plain(it.second) } ?: "Your station")
                    View.MONTHS -> ByMonth(past, mine, own)
                    View.YEARS -> Years(past, mine, ask, own)
                    View.LATELY -> Lately(past, mine, if (own) Nearby.sites.firstNotNullOfOrNull { Nearby.records[it.first] } else past, value, own, site?.let { plain(it.second) } ?: "Your station")
                    View.EVERY -> EveryMonth(past, value)
                    View.PAIRS -> HighLow(past, span, own, go)
                    View.STEPS -> DayToDay(past, value, own, go)
                    View.THEN -> ThenAndNow(past, value, span)
                    View.ROW -> InARow(past, value, own, go)
                    View.SETS -> RecordYears(past, value)
                    View.BIG -> BigDays(past)
                    View.PACE -> Pacing(past, mine, ask, own)
                    View.USUAL -> Range(past, mine, ask, own)
                    View.CHANCE -> Chances(past, ask)
                    View.ENDS -> FirstLast(past, mine, ask, own)
                    View.SPELLS -> Streaks(past, mine, ask, own, go)
                    else -> Often(past, mine, ask, own)
                } }
                Source(past, site?.second)
                if (site != null && site.first in Nearby.added && Nearby.busy == null) Text("Remove ${plain(site.second)}", color = c.s1, fontSize = 13.sp, modifier = Modifier.clickable { Nearby.remove(h.db.sql, site.first); pick(k.copy(site = "")) }.padding(horizontal = 10.dp, vertical = 8.dp))
            }
        }
    }
}

private fun plain(name: String) = name.removeSuffix(" Airport").replace(" Airport,", ",").replace(" Regional,", ",")

private val LocalRow = staticCompositionLocalOf<ScrollState?> { null }
@Composable internal fun Scroller(content: @Composable RowScope.() -> Unit) { val s = rememberScrollState(); CompositionLocalProvider(LocalRow provides s) { Row(Modifier.fillMaxWidth().fading(s).horizontalScroll(s), content = content) } }
/** Fades a row out at the side where there is more of it, over as much as is hidden: cut off between two names it would look complete. */
internal fun Modifier.fading(s: ScrollState) = graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }.drawWithContent {
    drawContent(); val most = 36.dp.toPx(); val before = minOf(most, s.value.toFloat()); val after = minOf(most, (s.maxValue - s.value).toFloat()); val clear = listOf(Color.Transparent, Color.Black)
    if (s.canScrollBackward) drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(clear, 0f, before), size = Size(before, size.height), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
    if (s.canScrollForward) drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(clear.reversed(), size.width - after, size.width), Offset(size.width - after, 0f), Size(after, size.height), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
}
/** One of a row of choices; the chosen one is moved into view when the page opens, with a little of the one before it. Only the row moves, never the page. */
@Composable internal fun Choice(text: String, on: Boolean, least: androidx.compose.ui.unit.Dp = 0.dp, go: () -> Unit) {
    val row = LocalRow.current; val first = remember { on }; var x by remember { mutableStateOf<Float?>(null) }; val before = with(LocalDensity.current) { 48.dp.toPx() }
    LaunchedEffect(x) { x?.let { row?.scrollTo((it - before).roundToInt()) } }
    Text(text, color = if (on) look().ink else look().soft, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, fontSize = 13.sp, maxLines = 1, textAlign = TextAlign.Center,
        modifier = (if (row != null && first && x == null) Modifier.onGloballyPositioned { x = it.positionInParent().x } else Modifier).widthIn(min = least).clickable(onClick = go).padding(horizontal = 8.dp, vertical = 10.dp)) }
@Composable internal fun Head(text: String, note: String = "") { val shot = LocalShot.current; SideEffect { shot?.name = text }; Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) { Text(text, color = look().ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f)); if (note.isNotEmpty()) Text(note, color = look().soft, fontSize = 12.sp) } }
@Composable internal fun Small(text: String) = Text(text, color = look().soft, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
@Composable internal fun Tag(col: Color, text: String, value: String = "", dot: Boolean = false) = Sifting(col) { Row(verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(12.dp, 8.dp)) { if (dot) drawCircle(col) else drawRect(col, Offset(0f, size.height / 2 - 1.5.dp.toPx()), Size(size.width, 3.dp.toPx())) }; Text(" $text ", color = look().soft, fontSize = 12.sp); if (value.isNotEmpty()) Text(value, color = look().ink, fontSize = 13.sp, fontWeight = FontWeight.Medium) } }
@Composable internal fun Marks(content: @Composable FlowRowScope.() -> Unit) = FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), content = content)
@Composable internal fun Cells(vararg cells: String, head: Boolean = false, go: (() -> Unit)? = null) = Row(Modifier.fillMaxWidth().then(if (go != null) Modifier.clickable(onClick = go) else Modifier).padding(vertical = 4.dp)) {
    cells.forEachIndexed { i, t -> Text(t, color = if (i == 0 || head) look().soft else look().ink, fontSize = if (head) 11.sp else 13.sp, textAlign = if (i == 0) TextAlign.Start else TextAlign.End, modifier = Modifier.weight(if (i == 0) 1.3f else 1f)) } }

/** The amounts of rain or snow a day can be counted by, inches: any at all, then round numbers of the unit shown. */
private fun amounts(v: Value): List<Float> = if (v == Value.SNOW) listOf(0.1f) + (if (Units.metric) listOf(1f, 2f, 5f, 10f, 15f, 25f) else listOf(1f, 2f, 4f, 6f, 10f)).map(Show.SNOW::back)
    else listOf(0.01f) + (if (Units.metric) listOf(1f, 5f, 10f, 25f, 50f, 75f) else listOf(0.1f, 0.25f, 0.5f, 1f, 2f, 3f)).map(Show.RAIN::back)
private fun amountText(l: Float, v: Value) = num(v.show.to(l), 2).trimEnd('0').trimEnd('.') + v.show.unit

@Composable
private fun Limit(v: Value, above: Boolean, limit: Float, typing: MutableState<TextFieldValue?>, dry: Boolean = false, set: (Boolean, Float) -> Unit) {
    if (!v.temp) { val all = amounts(v)
        if (dry) Row { Choice("At least", above) { set(true, limit) }; Choice("Less than", !above) { set(false, limit) } }
        Scroller { all.forEach { l -> Choice(if (l == all[0]) "Any" else amountText(l, v), l == limit) { set(above, l) } } }; return }
    val shown = Units.degree(limit); fun to(d: Int) = set(above, Units.ofDegree(d.coerceIn(Units.limits)))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Choice(if (above) "at least" else "at most", true) { set(!above, limit) }
        Hold("\u2212", "One degree lower") { typing.value = null; to(shown - 1) }
        Degrees(shown, typing) { to(it) }
        Hold("+", "One degree higher") { typing.value = null; to(shown + 1) }
    }
}

@Composable
private fun Get(site: Pair<String, String>, go: () -> Unit) {
    val c = look()
    Text(site.second, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    Text("Its daily highs, lows, rain and snow since its first day are not on this $deviceName yet: one download of about 1 MB from ACIS, the climate service behind NOAA's stations. ACIS is told which station, not where you are.", color = c.soft, fontSize = 13.sp)
    Button(site.first, "Download", go)
}
@Composable
private fun Button(id: String, text: String, go: () -> Unit) {
    val c = look(); val mine = Nearby.busy == id
    if (Nearby.said?.first == id && Nearby.busy == null) Text(Nearby.said!!.second, color = c.ink, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
    Text(if (mine) "Downloading" else text, color = if (Nearby.busy == null) c.s1 else c.soft, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable(Nearby.busy == null, onClick = go).padding(vertical = 10.dp))
}

@Composable
private fun Source(p: Past, name: String?) = Text(if (name == null) "From your station's whole days since ${p.date(0).format(fullDate)}. Two or three years say little about what is usual; a nearby station can."
    else "$name, ${p.firstYear} to ${p.date(p.size - 1).format(fullDate)}, from ACIS." + if (p.id.startsWith("USC")) " Read once a day by a volunteer, often in the morning, so a day's high can be the day before's, and the newest days come late." else "", color = look().soft, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))

/** The frame every graph here shares: [n] places across, a scale over [values] in the unit that [show] gives them, [names] under their places, and the place picked by finger or mouse. */
@Composable
internal fun Frame(n: Int, values: List<Float>, names: List<Pair<Int, String>>, at: MutableState<Int?>, unit: String, zero: Boolean = false, tall: Int = 220, show: Show = Show.PLAIN, draw: DrawScope.(x: (Int) -> Float, y: (Float) -> Float, w: Float) -> Unit) = Column {
    val times = tallness(); val marks = max(4, marksFor(times.floatValue)); val c = look(); val m = rememberTextMeasurer(); val style = TextStyle(fontSize = 10.sp, color = c.soft)
    val shot = LocalShot.current; val sift = remember(shot) { shot?.sift ?: Sift() }; val reach = remember(values) { Reach() }; val part = if (sift.any) reach.of { !sift.out(it, c) } else null          // what is left when some of it is hidden
    val yt = remember(values, marks, part) { val v = part?.toList() ?: values.filter { !it.isNaN() }; var lo = v.minOrNull() ?: 0f; var hi = v.maxOrNull() ?: 1f; if (zero) lo = min(0f, lo); if (hi - lo < 1e-3f) hi = lo + 1; fitted(lo, hi, show, zero && lo == 0f, marks) }
    val left = with(LocalDensity.current) { 40.dp.toPx() }; var width by remember { mutableIntStateOf(1) }
    fun place(x: Float) = floor((x - left) / ((width - left) / n)).toInt().coerceIn(0, n - 1)
    Canvas(Modifier.fillMaxWidth().padding(top = 6.dp).height(tall.dp * times.floatValue).pointed(n) { at.value = it?.let(::place) }.onSizeChanged { width = it.width }
        .pointerInput(n) { detectTapGestures { at.value = place(it.x) } }.pointerInput(n) { detectHorizontalDragGestures { e, _ -> e.consume(); at.value = place(e.position.x) } }) {
        val top = 6.dp.toPx(); val h = size.height - top - 18.dp.toPx(); val w = (size.width - left) / n
        val x = { i: Int -> left + (i + 0.5f) * w }; val y = { v: Float -> top + h * (1 - yt.up(v)) }
        levels(m, style, c.grid, yt.marks, left, y) { yt.say(it) + unit }
        var free = left
        names.forEach { (i, s) -> val t = m.measure(s, style); val p = (x(i) - t.size.width / 2f).coerceAtMost(size.width - t.size.width); if (p >= free) { drawText(t, topLeft = Offset(p, top + h + 3.dp.toPx())); free = p + t.size.width + 5.dp.toPx() } }
        draw(Sifted(this, sift, c, reach) { yt.lo + (yt.hi - yt.lo) * (1 - (it - top) / h) }, x, y, w); reach.done()
        at.value?.let { drawLine(c.ink, Offset(x(it), top), Offset(x(it), top + h), 1.dp.toPx()) }
    }
    Grip(times, tall.dp)
}
internal fun DrawScope.curve(v: FloatArray, col: Color, w: Float, x: (Int) -> Float, y: (Float) -> Float) { val p = Path(); var on = false; v.forEachIndexed { i, f -> if (f.isNaN()) on = false else { if (on) p.lineTo(x(i), y(f)) else p.moveTo(x(i), y(f)); on = true } }; drawPath(p, col, style = Stroke(w.dp.toPx(), join = StrokeJoin.Round)) }
internal fun DrawScope.band(lo: FloatArray, hi: FloatArray, col: Color, x: (Int) -> Float, y: (Float) -> Float) { val on = lo.indices.filter { !lo[it].isNaN() && !hi[it].isNaN() }; if (on.size < 2) return; val p = Path(); on.forEachIndexed { j, i -> if (j == 0) p.moveTo(x(i), y(hi[i])) else p.lineTo(x(i), y(hi[i])) }; on.reversed().forEach { p.lineTo(x(it), y(lo[it])) }; p.close(); drawPath(p, col) }
/** The middle of each month, for the graphs over a year. */
private fun monthNames(july: Boolean) = (0 until 366).mapNotNull { k -> slotDate(k, july).let { if (it.dayOfMonth == 15) k to it.format(DateTimeFormatter.ofPattern("MMM")) else null } }
private fun days(k: Int, july: Boolean) = slotDate(k, july).format(dayMonth)
private fun words(a: Ask) = if (a.value.temp) "${if (a.above) "at least" else "at most"} ${Units.degree(a.limit)}\u00B0" else if (a.limit < 0.1f || a.value == Value.SNOW && a.limit == 0.1f) "${if (a.above) "with any" else "without"} ${a.value.label.lowercase()}" else if (a.above) "with ${amountText(a.limit, a.value)} or more" else "with less than ${amountText(a.limit, a.value)}"

/** Works out [make] away from the screen; null until it is there. */
@Composable internal fun <T> figured(vararg on: Any?, make: () -> T): T? { val r by produceState<Pair<List<Any?>, T>?>(null, *on) { value = on.toList() to withContext(Dispatchers.Default) { make() } }; return r?.takeIf { it.first == on.toList() }?.second }
@Composable internal fun Wait() = Text("Working it out", color = look().soft, fontSize = 13.sp, modifier = Modifier.height(300.dp))
@Composable internal fun None(text: String) = Card { Text(text, color = look().soft, fontSize = 13.sp) }

@Composable
private fun Years(p: Past, mine: Past, a: Ask, own: Boolean) {
    val c = look(); val at = remember { mutableStateOf<Int?>(null) }
    val got = figured(p, mine, a) { Study.years(p, a) to if (own) emptyList() else Study.years(mine, a) }; if (got == null) { Wait(); return }; val (all, me) = got
    if (all.isEmpty()) return None("No year has enough days of this")
    val whole = all.filter { !it.open }; val avg = if (whole.isEmpty()) Float.NaN else whole.map { it.value }.average().toFloat(); val zero = a.way == Way.TOTAL || a.way == Way.DAYS || !a.value.temp
    val from = all.first().year; val n = all.last().year - from + 1; val by = all.associateBy { it.year }; val your = me.associateBy { it.year }
    val i = at.value; val y = (i?.plus(from) ?: all.last().year).let { by[it] }; val yr = i?.plus(from) ?: all.last().year
    Card {
        Head(title(a), if (whole.size > 1) "average ${amount(avg, a.value, a.way)}" else "")
        Marks { Tag(if (zero) c.s1 else if ((y?.value ?: avg) >= avg) c.s2 else c.s1, a.name(yr) + if (y?.open == true) " so far" else "", y?.let { amount(it.value, a.value, a.way) } ?: "not enough days"); if (me.isNotEmpty()) Tag(c.s3, "Your station", your[yr]?.let { amount(it.value, a.value, a.way) } ?: "", true) }
        Frame(n, all.map { it.value } + me.map { it.value } + avg, (from..all.last().year).filter { n <= 12 || it % (if (n > 60) 20 else if (n > 25) 10 else 5) == 0 }.map { it - from to a.name(it) }, at, if (a.way == Way.DAYS) "" else if (a.value.temp) "\u00B0" else "", zero, show = a.scale) { x, yy, w ->
            val b = max(1f, min(w * 0.8f, 28.dp.toPx())); val base = if (zero) yy(0f) else yy(if (avg.isNaN()) all[0].value else avg)
            all.forEach { v -> val t = yy(v.value); val col = if (zero) c.s1 else if (v.value >= avg) c.s2 else c.s1; drawRect(col.copy(alpha = if (v.open) 0.5f else 1f), Offset(x(v.year - from) - b / 2, min(t, base)), Size(b, max(if (avg.isNaN() && !zero) 4.dp.toPx() else 1f, abs(t - base)))) }          // with no whole year there is no average to rise from
            if (whole.size > 1) drawLine(c.ink, Offset(x(0) - w / 2, yy(avg)), Offset(size.width, yy(avg)), 1.5.dp.toPx())
            me.forEach { v -> if (v.year - from in 0 until n) { val o = Offset(x(v.year - from), yy(v.value)); drawCircle(c.card, 6.dp.toPx(), o); drawCircle(c.s3, 4.dp.toPx(), o) } }
        }
        if (all.any { it.open }) Small("The paler bar is not over yet.")
        Record.trend(whole).let { t -> if (!t.isNaN()) Small("Trend: ${if (a.way == Way.DAYS) off(t, 1) + " days" else (if (a.value.temp) Show.GAP else a.value.show).off(t, if (a.value.temp) 1 else a.value.dec)} every ten years, from a straight line through ${whole.size} of them.") }
    }
    if (whole.size > 2) Card {
        Head("Highest and lowest", "${whole.size} years"); val s = whole.sortedByDescending { it.value }
        Cells("", "Highest", "", "Lowest", "", head = true)
        for (j in 0 until min(5, whole.size / 2)) { val u = s[j]; val d = s[s.size - 1 - j]; Cells("${j + 1}", a.name(u.year), short(u.value, a), a.name(d.year), short(d.value, a)) }
        all.last().let { l -> if (!l.open || a.way != Way.AVG || l.days * 2 >= whole.last().days) Small("${a.name(l.year)}${if (l.open) " so far" else ""} is number ${whole.count { it.year != l.year && it.value > l.value } + 1} from the top of ${whole.count { it.year != l.year } + 1}.") }
    }
}
private fun short(v: Float, a: Ask) = if (a.way == Way.DAYS) num(v, 0) else a.value.show.n(v, if (a.value.temp && a.way == Way.AVG) 1 else a.value.dec) + if (a.value.temp) "\u00B0" else ""
/** What the numbers of a graph are: days, or the value itself. */
private val Ask.scale get() = if (way == Way.DAYS) Show.PLAIN else value.show
private fun title(a: Ask): String = when {
    a.way == Way.DAYS -> if (a.value.temp) "Days with a ${a.value.label.lowercase()} of ${words(a)}" else "Days ${words(a)}"
    a.value >= Value.HEAT -> "${a.value.label} degree days"
    !a.value.temp -> if (a.way == Way.TOP) "Most ${a.value.label.lowercase()} in a day" else "${a.value.label}, ${a.value.show.word}"
    else -> "${a.way.label} ${a.value.label.lowercase()}"
}

@Composable
internal fun Pacing(p: Past, mine: Past, a: Ask, own: Boolean, note: String? = null) {
    val c = look(); val at = remember { mutableStateOf<Int?>(null) }
    val r = figured(p, mine, a) { Study.pace(p, a).let { it to if (own || it == null) null else Study.running(mine, a, it.year) } }; if (r == null) { Wait(); return }; val (s, me) = r; if (s == null) return None("No year has enough days of this")
    if (s.years == 0) return None("No whole year of this yet")
    val end = s.now.indexOfLast { !it.isNaN() }; val i = at.value ?: end
    fun t(v: Float) = amount(v, a.value, a.way)
    Card {
        Head(title(a) + ", so far", days(i, s.july))
        // whose year and average it is: beside the user's own line, "2026-27" could be either's
        val town = if (own) null else plain(p.place).substringBefore(',')
        Marks { Tag(c.s2, listOfNotNull(town, a.name(s.year)).joinToString(" "), t(s.now[i])); if (me != null) Tag(c.s3, "Your station", t(me[i])); Tag(c.ink, if (s.years == 1) "The other year" else if (town != null) "$town average" else "Average", t(s.avg[i]))
            if (s.years >= 5) Tag(c.usualKey, "8 of 10 years", "${short(s.p10[i], a)} to ${short(s.p90[i], a)}"); if (s.years > 2) Tag(c.farKey, "All ${s.years} years", "${short(s.low[i], a)} to ${short(s.high[i], a)}") }
        Frame(366, listOf(*s.low.toTypedArray(), *s.high.toTypedArray(), *s.now.toTypedArray(), *(me ?: FloatArray(0)).toTypedArray()), monthNames(s.july), at, if (a.value.temp && a.way != Way.DAYS) "\u00B0" else "", !(a.value.temp && a.way != Way.DAYS), show = a.scale) { x, y, _ ->
            if (s.years > 2) { band(s.low, s.high, c.far, x, y); band(s.p10, s.p90, c.usual, x, y) }
            curve(s.avg, c.ink, 1.5f, x, y); me?.let { curve(it, c.s3, 2f, x, y) }; curve(s.now, c.s2, 2.5f, x, y)
        }
        note?.let { Small(it) }
        if (s.years == 1) Small("Only one whole year to compare with so far.") else Small((if (s.years > 2) "The outer gray reaches the lowest and highest of ${s.years} years" else "The average is of 2 years") + (if (s.july) ", each from 1 July." else ".") + " On ${days(i, s.july)} they run from ${short(s.low[i], a)} to ${short(s.high[i], a)}.")
        if (me != null && me[0].isNaN() && me.any { !it.isNaN() }) Small("Your station's line starts with its first whole day of that year.")
    }
}

@Composable
private fun Range(p: Past, mine: Past, a: Ask, own: Boolean) {
    val c = look(); val at = remember { mutableStateOf<Int?>(null) }
    val r = figured(p, mine, a) { Triple(Study.usual(p, a.value), Study.latest(p, a.value), if (own) null else Study.latest(mine, a.value)) }; if (r == null) { Wait(); return }; val (u, now, me) = r
    val i = at.value ?: (now.indexOfLast { !it.isNaN() }.coerceAtLeast(0)); val year = p.on.last() / 10000
    fun t(v: Float) = if (v.isNaN()) "-" else Show.TEMP(v)
    // a home station's own average is of a few years only; the 1991-2020 normal beside it says what is usual here
    val n = if (own) Climate.normals else null; val normal = remember(n, a.value) { n?.let { FloatArray(366) { k -> val d = slotDate(k, false); when (a.value) { Value.HIGH -> it.high(d); Value.LOW -> it.low(d); else -> (it.high(d) + it.low(d)) / 2 } } } }
    Card {
        Head(a.value.label + " through the year", days(i, false))
        val town = if (own) null else plain(p.place).substringBefore(',')
        Marks { Tag(c.s2, listOfNotNull(town, "$year").joinToString(" "), t(now[i])); if (me != null) Tag(c.s3, "Your station", t(me[i])); if (normal != null) Tag(c.s1, "Normal, 1991\u20132020", t(normal[i])); Tag(c.ink, if (own) "Your average" else "$town average", t(u.mid[i])); Tag(c.usualKey, "8 of 10 days", "${t(u.p10[i])} to ${t(u.p90[i])}"); Tag(c.farKey, "Records", "${t(u.low[i])} to ${t(u.high[i])}") }
        Frame(366, listOf(*u.low.toTypedArray(), *u.high.toTypedArray(), *(me ?: FloatArray(0)).toTypedArray(), *(normal ?: FloatArray(0)).toTypedArray()), monthNames(false), at, "\u00B0", show = Show.TEMP) { x, y, _ ->
            band(u.low, u.high, c.far, x, y); band(u.p10, u.p90, c.usual, x, y); curve(u.mid, c.ink, 1.5f, x, y); normal?.let { curve(it, c.s1, 2.5f, x, y) }
            me?.let { curve(it, c.s3, 1.2f, x, y) }; curve(now, c.s2, 1.2f, x, y)
        }
        Small((if (u.low[i].isNaN()) "No ${days(i, false)} is stored yet. " else "Records for ${days(i, false)}: ${t(u.low[i])} in ${u.lowYear[i]} and ${t(u.high[i])} in ${u.highYear[i]}. ") + "The outer gray reaches the records; the inner band holds 8 of 10 days within a week of the date." + (n?.let { " The normal is for ${it.name}." } ?: ""))
    }
}

@Composable
private fun Chances(p: Past, a: Ask) {
    val c = look(); val at = remember { mutableStateOf<Int?>(null) }
    val s = figured(p, a) { Study.chance(p, a) }; if (s == null) { Wait(); return }
    val i = at.value ?: slot(p.on.last(), s.july)
    Card {
        Head(title(a), days(i, s.july))
        Marks { Tag(c.s1, "Years", if (s.of[i] == 0) "-" else "${s.hit[i]} of ${s.of[i]}"); Tag(c.ink, "Week around it", if (s.smooth[i].isNaN()) "-" else num(s.smooth[i], 0) + "%") }
        Frame(366, listOf(0f, *FloatArray(366) { if (s.of[it] == 0) 0f else 100f * s.hit[it] / s.of[it] }.toTypedArray()), monthNames(s.july), at, "%", true) { x, y, w ->
            for (k in 0 until 366) if (s.hit[k] > 0) drawRect(c.s1.copy(alpha = 0.6f), Offset(x(k) - w / 2, y(100f * s.hit[k] / s.of[k])), Size(w, y(0f) - y(100f * s.hit[k] / s.of[k])))
            curve(s.smooth, c.ink, 1.5f, x, y)
        }
        val best = s.smooth.indices.filter { !s.smooth[it].isNaN() }.maxByOrNull { s.smooth[it] }
        if (best != null && s.smooth[best] > 0) Small("Likeliest around ${days(best, s.july)}: ${num(s.smooth[best], 0)}% of days.") else Small("It has never happened here.")
    }
}

@Composable
private fun FirstLast(p: Past, mine: Past, a: Ask, own: Boolean) {
    val c = look(); val at = remember { mutableStateOf<Int?>(null) }
    val got = figured(p, mine, a) { Study.ends(p, a) to if (own) emptyList() else Study.ends(mine, a) }; if (got == null) { Wait(); return }; val (all, me) = got
    val whole = all.filter { !it.open }; val july = a.copy(way = Way.DAYS).cold
    val f = remember(whole) { whole.map { it.first }.filter { it >= 0 }.sorted() }; val l = remember(whole) { whole.map { it.last }.filter { it >= 0 }.sorted() }
    if (whole.isEmpty()) return None("No whole year of this yet"); if (f.isEmpty()) return None("It has never happened here in a whole year")
    val i = at.value ?: slot(p.on.last(), july); val by = { v: List<Int> -> FloatArray(366) { k -> 100f * v.count { it <= k } / whole.size } }; val cf = remember(f) { by(f) }; val cl = remember(l) { by(l) }
    Card {
        Head(title(a), "by ${days(i, july)}")
        Marks { Tag(c.s1, "First has come", num(cf[i], 0) + "%"); Tag(c.s2, "Last has passed", num(cl[i], 0) + "%") }
        Frame(366, listOf(0f, 100f), monthNames(july), at, "%", true) { x, y, _ -> curve(cf, c.s1, 2f, x, y); curve(cl, c.s2, 2f, x, y) }
        Small("Share of ${whole.size} ${if (whole.size == 1) "year" else "years"}." + if (f.size < whole.size) " ${whole.size - f.size} had no such day." else "")
    }
    Card {
        fun d(k: Int) = if (k < 0) "none" else days(k, july)
        fun q(v: List<Int>, x: Float) = d(quantile(FloatArray(v.size) { v[it].toFloat() }, x).roundToInt())
        fun y(v: List<Study.Ends>, of: (Study.Ends) -> Int, k: Int) = v.filter { of(it) == k }.maxOf { it.year } - if (july && k < 184) 1 else 0
        Cells("", "First", "Last", head = true)
        Cells("Earliest", "${d(f.first())} ${y(whole, { it.first }, f.first())}", "${d(l.first())} ${y(whole, { it.last }, l.first())}")
        if (whole.size >= 10) Cells("1 year in 10 by", q(f, 0.1f), q(l, 0.1f)); Cells("Middle", q(f, 0.5f), q(l, 0.5f)); if (whole.size >= 10) Cells("9 years in 10 by", q(f, 0.9f), q(l, 0.9f))
        Cells("Latest", "${d(f.last())} ${y(whole, { it.first }, f.last())}", "${d(l.last())} ${y(whole, { it.last }, l.last())}")
        all.takeLast(2).reversed().forEach { Cells(a.name(it.year), d(it.first), if (it.open && it.last >= 0) "${d(it.last)} so far" else d(it.last)) }
        if (me.isNotEmpty()) { Text("Your station", color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)); me.reversed().take(3).forEach { Cells(a.name(it.year), d(it.first), if (it.open && it.last >= 0) "${d(it.last)} so far" else d(it.last)) } }
    }
}

@Composable
private fun Streaks(p: Past, mine: Past, a: Ask, own: Boolean, go: (LocalDate) -> Unit) {
    val c = look(); val at = remember { mutableStateOf<Int?>(null) }
    val got = figured(p, mine, a) { Study.spells(p, a) to if (own) emptyList() else Study.spells(mine, a) }; if (got == null) { Wait(); return }; val (all, me) = got
    if (all.isEmpty()) return None("It has never happened here")
    val best = remember(all) { all.groupBy { it.year }.mapValues { e -> e.value.maxBy { it.days } } }; val last = a.copy(way = Way.DAYS).year(p.on.last()); val from = min(p.firstYear, best.keys.min()); val n = last - from + 1
    val yr = (at.value ?: (n - 1)) + from
    fun len(k: Int) = if (k == 1) "1 day" else "$k days"
    Card {
        Head("Longest streak each year", words(a)); Marks { Tag(c.s1, a.copy(way = Way.DAYS).name(yr), best[yr]?.let { "${len(it.days)} from ${it.from.format(dayMonth)}" } ?: "none") }
        Frame(n, listOf(0f) + best.values.map { it.days.toFloat() }, (from..last).filter { n <= 12 || it % (if (n > 60) 20 else if (n > 25) 10 else 5) == 0 }.map { it - from to a.copy(way = Way.DAYS).name(it) }, at, "", true) { x, y, w ->
            val b = max(1f, min(w * 0.8f, 28.dp.toPx())); best.forEach { (k, s) -> drawRect(c.s1, Offset(x(k - from) - b / 2, y(s.days.toFloat())), Size(b, y(0f) - y(s.days.toFloat()))) } }
    }
    Card {
        Head("Longest of all", "since ${p.firstYear}")
        fun list(s: List<Study.Spell>, k: Int) = s.sortedWith(compareByDescending<Study.Spell> { it.days }.thenByDescending { it.from }).take(k)
        list(all, 8).forEach { s -> Line(s.from.format(fullDate) + if (s.days == 1) "" else " to ${s.from.plusDays(s.days - 1L).format(if (s.from.year == s.from.plusDays(s.days - 1L).year) dayMonth else fullDate)}", len(s.days), if (own) s.from else null, go, dayMonth) }
        if (me.isNotEmpty()) { Text("Your station", color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)); list(me, 3).forEachIndexed { j, s -> Line(listOf("Longest", "Second", "Third")[j], len(s.days), s.from, go) } }
    }
}

@Composable
private fun Often(p: Past, mine: Past, a: Ask, own: Boolean) {
    val c = look(); val at = remember { mutableStateOf<Int?>(null) }
    val r = figured(p, mine, a) { val v = (p.of(a.value).toList() + mine.of(a.value).toList()).filter { !it.isNaN() }; val lo = floor((v.minOrNull() ?: 0f) / Study.STEP).toInt() * Study.STEP; val n = (((v.maxOrNull() ?: 1f).roundToInt() - lo) / Study.STEP) + 1
        Study.often(p, a.value, a.months, lo, n) to if (own) null else Study.often(mine, a.value, a.months, lo, n) }; if (r == null) { Wait(); return }; val (s, me) = r
    if (s.sorted.isEmpty()) return None("No days of this")
    // only the stretch where something is
    val on = s.share.indices.filter { s.share[it] > 0 || (me?.share?.get(it) ?: 0f) > 0 }; val k0 = on.first(); val n = on.last() - k0 + 1
    val i = min(at.value ?: ((s.mean - s.from) / Study.STEP - k0).toInt(), n - 1).coerceAtLeast(0); val deg = s.from + (k0 + i) * Study.STEP
    fun t(q: Float) = Show.TEMP(quantile(s.sorted, q))
    // the bars are 2 °F wide in either unit: most stations report whole °F, which would fall unevenly into steps of 1 °C
    val names = (0 until n).filter { (s.from + (k0 + it) * Study.STEP).mod(10) == 0 }.map { it to "${s.from + (k0 + it) * Study.STEP}\u00B0" }.takeIf { !Units.celsius }
        ?: (-15..15).map { d -> ((Show.TEMP.back(d * 5f) - s.from - 0.5f) / Study.STEP).roundToInt() - k0 to "${d * 5}\u00B0" }.filter { it.first in 0 until n }
    Card {
        Head("${a.value.label}s" + if (a.months.isEmpty()) ", all year" else ", " + spans.first { it.second == a.months }.first, if (Units.celsius) "${Show.TEMP.n(deg - 0.5f, 1)} to ${Show.TEMP(deg + 1.5f, 1)}" else "$deg\u00B0 or ${deg + 1}\u00B0")
        Marks { Tag(c.s1, if (own) "Your station" else "Days", num(s.share[k0 + i], 1) + "%"); me?.let { Tag(c.s3, "Your station", num(it.share[k0 + i], 1) + "%") } }
        Frame(n, listOf(0f) + (0 until n).flatMap { listOf(s.share[k0 + it], me?.share?.get(k0 + it) ?: 0f) }, names, at, "%", true) { x, y, w ->
            for (k in 0 until n) if (s.share[k0 + k] > 0) drawRect(c.s1, Offset(x(k) - w * 0.4f, y(s.share[k0 + k])), Size(w * 0.8f, y(0f) - y(s.share[k0 + k])))
            me?.let { o -> curve(FloatArray(n) { o.share[k0 + it] }, c.s3, 2f, x, y) }
        }
        Small("Coldest 1 in 10: ${t(0.1f)} or lower. Middle: ${t(0.5f)}. Warmest 1 in 10: ${t(0.9f)} or higher. Range ${t(0f)} to ${t(1f)}, ${s.sorted.size} days." + (me?.takeIf { it.sorted.isNotEmpty() }?.let { " Your station's average is ${Show.TEMP(it.mean, 1)}, against ${Show.TEMP(s.mean, 1)}; it has only ${it.sorted.size} such days." } ?: ""))
    }
}

/** The user's station beside every nearby one that is stored; the others can be fetched from here. */
@Composable
private fun Gaps(mine: Past, get: (String) -> Unit) {
    val c = look(); val have = Nearby.sites.mapNotNull { Nearby.records[it.first] }
    if (Nearby.sites.isEmpty()) { None("No long-term station is known near you yet. The nearest are found when readings are updated with your Ambient keys; or choose one in Settings, under Climate average."); return }
    val all = figured(mine, have) { have.map { it to Study.gaps(mine, it) } }; if (all == null) { Wait(); return }
    fun g(v: Float) = if (v.isNaN()) "-" else Show.GAP.off(v, 1)
    if (all.isNotEmpty()) Card {
        Head("Your station minus each", if (Nearby.added.isEmpty()) "nearest first" else "nearest first, then added")
        Cells("", "Highs", "Lows", "Rain, you", "Rain, there", head = true)
        all.forEach { (p, s) -> Cells(plain(Nearby.sites.first { it.first == p.id }.second), g(s[0].high), g(s[0].low), Show.RAIN.n(s[0].mine, 1), Show.RAIN.n(s[0].theirs, 1)) }
        Small("Averages over the days both have; rain in ${Show.RAIN.word} over the days both measured it. If you differ from all of them the same way, it is your spot or your sensor. If only one stands out, it is probably that one.")
    }
    all.forEach { (p, s) -> Card {
        Head(plain(Nearby.sites.first { it.first == p.id }.second), "${s[0].days} days"); val at = remember { mutableStateOf<Int?>(null) }; val m = at.value
        Marks { Tag(c.s2, "Highs", g(s[(m ?: -1) + 1].high)); Tag(c.s1, "Lows", g(s[(m ?: -1) + 1].low)); Text(if (m == null) "all year" else "${spans[m + 5].first}, ${s[m + 1].days} days", color = c.soft, fontSize = 12.sp) }
        Frame(12, listOf(0f) + s.drop(1).flatMap { listOf(it.high, it.low) }, (0 until 12).map { it to spans[it + 5].first }, at, "\u00B0", true, 170, Show.GAP) { x, y, w ->
            for (k in 0 until 12) for ((v, col, side) in listOf(Triple(s[k + 1].high, c.s2, -1), Triple(s[k + 1].low, c.s1, 1))) if (!v.isNaN()) { val b = min(w * 0.36f, 14.dp.toPx()); val l = x(k) + if (side < 0) -b - 1.dp.toPx() else 1.dp.toPx(); drawRect(col, Offset(l, min(y(v), y(0f))), Size(b, max(1f, abs(y(v) - y(0f))))) }
            drawLine(c.soft, Offset(x(0) - w / 2, y(0f)), Offset(size.width, y(0f)), 1.5.dp.toPx())
        }
        Small("Above 0 your station is warmer. Your high was the warmer one on ${num(s[(m ?: -1) + 1].warm, 0)}% of days.")
    } }
    Nearby.sites.filter { it.first !in Nearby.records }.let { left -> if (left.isNotEmpty()) Card {
        Head("Compare with more"); Small("About 1 MB each, from ACIS, the climate service behind NOAA's stations. ACIS is told which station, not where you are.")
        left.forEach { (id, name) -> Button(id, "Download $name") { get(id) } }
    } }
}

@Composable
private fun Wind(h: Home, months: Set<Int>, part: Int) {
    val r = produceState<Pair<Any, Study.Rose>?>(null, h, months, part) { value = (months to part) to withContext(Dispatchers.IO) { Study.rose(h.db.sql, months, dayParts[part].second) } }.value?.takeIf { it.first == months to part }?.second; if (r == null) { Wait(); return }
    RoseView(r)
}

/** The wind of the past 24 hours or of one day: the rose, and where the strongest gust came from. */
@Composable
fun DayWind(r: Readings, title: String) {
    val gust = remember(r) { val g = r[Field.GUST]; g.indices.filter { !g[it].isNaN() && g[it] > 0 }.maxByOrNull { g[it] }?.let { i -> val d = r[Field.GDIR][i].let { if (it.isNaN()) r[Field.DIR][i] else it }
        "Strongest gust ${Show.WIND(g[i])}" + (if (d.isNaN()) "" else " from the ${compass(d)}") + " at ${stamp(r.t[i], r.to - r.from)}." } }
    Text(title, color = look().ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    RoseView(remember(r) { Study.rose(r) }, 250, gust)
}

/** A wind rose with its numbers. [more] is said under it. */
@Composable
private fun RoseView(r: Study.Rose, tall: Int = 300, more: String? = null) {
    val c = look(); val m = rememberTextMeasurer(); var at by remember(r) { mutableStateOf<Int?>(null) }
    if (r.n == 0) { Text("No wind readings then", color = c.soft, fontSize = 13.sp); return }
    val sum = FloatArray(16) { r.share[it].sum() }; if (sum.max() == 0f) { Head("Calm"); Small("${Show.WIND(Study.CALM, 1)} or less in all ${"%,d".format(java.util.Locale.US, r.n)} readings."); return }
    val best = sum.indices.maxBy { sum[it] }; val i = at ?: best; val names = (0 until 16).map { compass(it * 22.5f) }
    val shades = listOf(0.3f, 0.55f, 0.8f, 1f).map { c.s1.copy(alpha = it) }; val classes = Units.speeds.let { (a, b, d) -> listOf("under $a", "$a to $b", "$b to $d", "$d or more") }
    Head(if (at == null) "Mostly from the ${names[best]}" else "From the ${names[i]}", "${num(sum[i], 1)}% of readings")
    Marks { classes.forEachIndexed { k, s -> Tag(shades[k], s + Show.WIND.unit, num(r.share[i][k], 1) + "%", true) } }
    val rings = fitted(0f, sum.max(), true); val outer = rings.hi
    Canvas(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(tall.dp).pointerInput(r) { detectTapGestures { o -> at = direction(o, size.width, size.height) } }) {
        val mid = Offset(size.width / 2, size.height / 2); val hole = 24.dp.toPx(); val far = size.minDimension / 2 - 18.dp.toPx(); val px = (far - hole) / outer; val style = TextStyle(fontSize = 10.sp, color = c.soft)
        for (t in rings.marks.drop(1)) drawCircle(c.grid, hole + t * px, mid, style = Stroke(1.dp.toPx()))
        for (d in 0 until 16) { var from = hole; for (k in classes.indices) { val w = r.share[d][k] * px; if (w <= 0f) continue; petal(mid, from, from + w, d, shades[k]); from += w }
            if (d == at) drawArc(c.ink, d * 22.5f - 90 - 9.5f, 19f, false, Offset(mid.x - from - 3.dp.toPx(), mid.y - from - 3.dp.toPx()), Size(2 * from + 6.dp.toPx(), 2 * from + 6.dp.toPx()), style = Stroke(2.dp.toPx())) }
        for (d in 0 until 16 step 2) { val t = m.measure(names[d], style.copy(color = c.ink)); val a = Math.toRadians(d * 22.5); val q = far + 10.dp.toPx(); drawText(t, topLeft = Offset(mid.x + (sin(a) * q).toFloat() - t.size.width / 2, mid.y - (cos(a) * q).toFloat() - t.size.height / 2)) }
        for (t in rings.marks.drop(1)) { val s = m.measure(num(t, 0) + "%", style); val a = Math.toRadians(11.25); val q = hole + t * px; drawText(s, topLeft = Offset(mid.x + (sin(a) * q).toFloat() - s.size.width / 2, mid.y - (cos(a) * q).toFloat() - s.size.height / 2)) }
        listOf("calm", num(r.calm, 0) + "%").forEachIndexed { k, s -> val t = m.measure(s, style.copy(color = c.ink)); drawText(t, topLeft = Offset(mid.x - t.size.width / 2, mid.y + (k - 1) * t.size.height)) }
    }
    PictureLine()
    Small("${"%,d".format(java.util.Locale.US, r.n)} readings, average ${Show.WIND(r.mean, 1)}. Each wedge points to where the wind comes from; its length is how often. Tap one to read it. Calm is ${Show.WIND(Study.CALM, 1)} or less, as at airports, and has no direction.")
    more?.let { Small(it) }
}
