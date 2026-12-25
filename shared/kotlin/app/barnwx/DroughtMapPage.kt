package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** The Drought Monitor's maps and discussions, fetched a week at a time when looked at. The last weeks looked at are kept as files; nothing about the station is sent. */
private object Maps {
    private const val KEPT = 30
    private val name = DateTimeFormatter.BASIC_ISO_DATE
    private const val HOST = "https://droughtmonitor.unl.edu"
    private fun file(db: Db, d: LocalDate, end: String) = File(File(db.folder, "nearby").resolve("usdm").also { it.mkdirs() }, "${d.format(name)}.$end")
    private fun put(f: File, write: (File) -> Unit) { val part = File(f.path + ".part"); write(part); f.delete(); part.renameTo(f)
        f.parentFile.listFiles { x -> x.extension == f.extension }?.sortedByDescending { it.lastModified() }?.drop(KEPT)?.forEach { it.delete() } }

    /** Null when there is no map of that week. */
    suspend fun map(db: Db, d: LocalDate): DroughtMap? = withContext(Dispatchers.IO) {
        val f = file(db, d, "map"); if (f.isFile) try { return@withContext DroughtMap.read(d, f.inputStream()) } catch (e: Exception) { f.delete() }
        val m = Drought.ask("$HOST/data/shapefiles_m/USDM_${d.format(name)}_M.zip")?.use { DroughtMap.shapes(d, it) } ?: return@withContext null
        put(f) { m.write(it.outputStream()) }; m }
    suspend fun talk(db: Db, d: LocalDate): Talk? = withContext(Dispatchers.IO) {
        val f = file(db, d, "xml"); if (f.isFile) Talk.parse(f.readText(), d)?.let { return@withContext it }
        val s = Drought.ask("$HOST/services/data/summary/xml/usdm_summary_${d.format(name)}.xml")?.use { it.reader().readText() } ?: return@withContext null
        Talk.parse(s, d)?.also { put(f) { p -> p.writeText(s) } } }
}

private class Piece(val path: Path, val left: Float, val top: Float, val right: Float, val bottom: Float)
private fun path(all: List<Ring>, area: Boolean) = Path().apply { if (area) fillType = PathFillType.EvenOdd
    for (r in all) { moveTo(r.p[0], r.p[1]); for (i in 2 until r.p.size step 2) lineTo(r.p[i], r.p[i + 1]); if (area) close() } }
/** Lines in squares of 500 km by their middle, so that a zoomed map draws only those in view. */
private fun pieces(all: List<Ring>) = all.groupBy { ((it.left + it.right) / 1000).toInt() to ((it.top + it.bottom) / 1000).toInt() }.values.map { g -> Piece(path(g, false), g.minOf { it.left }, g.minOf { it.top }, g.maxOf { it.right }, g.maxOf { it.bottom }) }
/** The areas ready to draw: near, and thinned for the whole country. */
private class Drawn(val map: DroughtMap) { val near = map.areas.map { path(it, true) }; val far = map.areas.map { a -> path(a.mapNotNull { it.thin(3f) }, true) } }
private class Lines(o: Outlines) { val states = pieces(o.states); val far = path(o.states.mapNotNull { it.thin(3f) }, false); val counties = pieces(o.counties) }

private const val WIDE = 4900f          // km across the lower 48, with a margin
private const val TALL = 3100f
private const val CLOSE = 600f

/** The middle of the view and its width in km. */
private class Sight { var x by mutableFloatStateOf(0f); var y by mutableFloatStateOf(0f); var wide by mutableFloatStateOf(0f)
    fun whole(s: IntSize) { x = -60f; y = -20f; wide = max(WIDE, TALL * s.width / s.height) }
    fun to(px: Float, py: Float, km: Float) { x = px; y = py; wide = km }
    /** Zooms by [by] with the point under [at] staying where it is, then moves by [pan]. */
    fun move(at: Offset, pan: Offset, by: Float, s: IntSize) { if (s.width == 0) return
        val old = wide / s.width; wide = (wide / by).coerceIn(60f, 9000f); val now = wide / s.width; val dx = at.x - s.width / 2f; val dy = at.y - s.height / 2f
        x = (x + dx * (old - now) - pan.x * now).coerceIn(-6500f, 3600f); y = (y + dy * (old - now) - pan.y * now).coerceIn(-4200f, 2800f) } }

private val long = DateTimeFormatter.ofPattern("d MMM yyyy")

/** The map of one week, to pinch and drag, and what its authors wrote. */
@Composable
fun DroughtMapPage(h: Home, start: LocalDate?, close: () -> Unit) {
    Back(close)
    val c = look(); val dark = isDark(); val today = LocalDate.now(); val newest = remember { DroughtMap.newest(today) }
    var day by rememberSaveable { mutableStateOf((start?.let { DroughtMap.near(it, today) } ?: newest).toEpochDay()) }; val date = LocalDate.ofEpochDay(day)
    var last by remember { mutableStateOf(newest) }; var drawn by remember { mutableStateOf<Drawn?>(null) }; var talk by remember { mutableStateOf<Talk?>(null) }; var said by remember { mutableStateOf("") }; var asked by remember { mutableStateOf("") }; var again by remember { mutableIntStateOf(0) }
    val lines by produceState<Lines?>(null) { value = withContext(Dispatchers.IO) { Lines(Outlines.read(XZInputStream(Climate::class.java.getResourceAsStream("/outlines.xz")!!))) } }
    LaunchedEffect(date, again) {
        said = "Fetching"; asked = "Fetching"; talk = null; delay(250)          // passing over weeks fetches none of them
        try { val m = Maps.map(h.db, date)
            if (m == null) { if (date == newest && last == newest) { last = date.minusWeeks(1); day = last.toEpochDay(); return@LaunchedEffect }; drawn = null; said = "No map of this week" }          // on a Thursday morning it may not be out
            else { drawn = withContext(Dispatchers.Default) { Drawn(m) }; said = "" }
        } catch (e: IOException) { said = "Not fetched: ${e.message}" }
        try { talk = Maps.talk(h.db, date); asked = if (talk == null) "No discussion for this week" else "" } catch (e: IOException) { asked = "Not fetched: ${e.message}" }
    }
    val view = remember { Sight() }; var full by rememberSaveable { mutableStateOf(false) }; var tapped by remember { mutableStateOf<Offset?>(null) }; var size by remember { mutableStateOf(IntSize.Zero) }
    val home = Climate.place?.let { (lat, lon) -> Offset(Albers.x(lat, lon), Albers.y(lat, lon)) }
    fun step(weeks: Long) { day = DroughtMap.near(date.plusWeeks(weeks), today).coerceAtMost(last).toEpochDay() }

    @Composable fun map(m: Modifier) = Box(m.clip(RoundedCornerShape(12.dp)).background(c.card).clipToBounds().onSizeChanged { size = it; if (view.wide == 0f && it.width > 0 && it.height > 0) view.whole(it) }.semantics { contentDescription = "Drought Monitor map of ${date.format(long)}" }
        .pointerInput(Unit) { detectTransformGestures { at, pan, zoom, _ -> view.move(at, pan, zoom, size) } }
        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { view.move(it, Offset.Zero, 2f, size) }) { val k = view.wide / size.width; tapped = Offset(view.x + (it.x - size.width / 2f) * k, view.y + (it.y - size.height / 2f) * k) } }
        .pointerInput(Unit) { awaitPointerEventScope { while (true) { val e = awaitPointerEvent(); if (e.type == PointerEventType.Scroll) e.changes.firstOrNull()?.let { view.move(it.position, Offset.Zero, 1.25f.pow(-it.scrollDelta.y), size); it.consume() } } } }) {
        Canvas(Modifier.fillMaxSize()) {
            if (view.wide == 0f) return@Canvas
            val k = this.size.width / view.wide; val w = view.wide / 2; val t = w * this.size.height / this.size.width; val far = 1 / k > 2f; val midX = this.size.width / 2; val midY = this.size.height / 2
            fun seen(p: Piece) = p.right > view.x - w && p.left < view.x + w && p.bottom > view.y - t && p.top < view.y + t
            withTransform({ translate(midX, midY); scale(k, k, Offset.Zero); translate(-view.x, -view.y) }) {
                // each class has its own areas side by side; a thin edge of the same color closes the seams between them
                drawn?.let { d -> (if (far) d.far else d.near).forEachIndexed { i, p -> drawPath(p, dmShades[i]); drawPath(p, dmShades[i], style = Stroke(1.2f / k)) } }
                lines?.let { l ->
                    if (view.wide < 1600) l.counties.filter(::seen).forEach { drawPath(it.path, c.ink.copy(alpha = 0.3f), style = Stroke(0.6.dp.toPx() / k)) }
                    val states = if (far) listOf(l.far) else l.states.filter(::seen).map { it.path }; val w1 = if (far) 0.7.dp.toPx() else 1.3.dp.toPx()
                    // light lines are lost on yellow without a dark edge
                    if (dark) states.forEach { drawPath(it, Color.Black.copy(alpha = 0.6f), style = Stroke((w1 + 1.6.dp.toPx()) / k)) }
                    states.forEach { drawPath(it, c.ink.copy(alpha = 0.7f), style = Stroke(w1 / k)) }
                }
            }
            fun at(o: Offset) = Offset((o.x - view.x) * k + this.size.width / 2, (o.y - view.y) * k + this.size.height / 2)
            home?.let { drawCircle(c.card, 5.5.dp.toPx(), at(it)); drawCircle(c.s1, 4.dp.toPx(), at(it)) }
            tapped?.let { drawCircle(c.card, 7.dp.toPx(), at(it), style = Stroke(4.dp.toPx())); drawCircle(c.ink, 7.dp.toPx(), at(it), style = Stroke(1.5.dp.toPx())) }
        }
        if (said.isNotEmpty()) Text(said, color = c.ink, fontSize = 13.sp, modifier = Modifier.align(Alignment.Center).background(c.card.copy(alpha = 0.85f), RoundedCornerShape(8.dp)).padding(8.dp))
        val spot = tapped ?: home; val m = drawn?.map
        if (spot != null && m != null) Text((if (tapped == null) "Blue dot: " else "Circle: ") + dmWords[remember(spot, m) { m.level(spot.x, spot.y) }], color = c.ink, fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).background(c.card.copy(alpha = 0.85f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
    }
    @Composable fun tools() {
        Row(verticalAlignment = Alignment.CenterVertically) { Choice("Close", false, close); Choice("\u2212 year", false) { step(-52) }; Choice("\u2039 week", false) { step(-1) }
            Text(date.format(long), color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1); if (date < last) { Choice("week \u203A", false) { step(1) }; Choice("year +", false) { step(52) } } }
    }
    @Composable fun buttons() = Scroller {
        Choice("Lower 48", false) { if (size.height > 0) view.whole(size) }
        if (home != null) Choice("Near you", false) { view.to(home.x, home.y, CLOSE) }
        Choice("Zoom in", false) { view.move(Offset(size.width / 2f, size.height / 2f), Offset.Zero, 1.7f, size) }; Choice("Zoom out", false) { view.move(Offset(size.width / 2f, size.height / 2f), Offset.Zero, 1 / 1.7f, size) }
        Choice(if (full) "Show discussion" else "Map only", false) { full = !full }
        if (said.startsWith("Not") || asked.startsWith("Not")) Choice("Try again", true) { again++ }
    }
    @Composable fun text(m: Modifier) {
        val t = talk; val mine = Talk.region(Drought.county.substringAfterLast(", ", "")); var picked by rememberSaveable { mutableStateOf("Summary") }
        Column(m) {
            if (t == null) { Text(asked, color = c.soft, fontSize = 13.sp, modifier = Modifier.padding(8.dp)); return@Column }
            val order = t.parts.sortedBy { (n, _) -> when (n) { "Summary" -> 0; mine -> 1; "Looking ahead" -> 2; else -> 3 } }; val part = order.firstOrNull { it.first == picked } ?: order[0]
            Scroller { order.forEach { (n, _) -> Choice(n, n == part.first) { picked = n } } }
            key(part.first, date) { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) { SelectionContainer { Column {
                part.second.forEach { Text(it, color = c.ink, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) } } }
                Text((if (t.by.isEmpty()) "" else "Written by ${t.by}. ") + "The U.S. Drought Monitor is jointly produced by the National Drought Mitigation Center at the University of Nebraska-Lincoln, the United States Department of Agriculture, and the National Oceanic and Atmospheric Administration. Map courtesy of NDMC.", color = c.soft, fontSize = 11.sp, modifier = Modifier.padding(8.dp)) } }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) { val wide = maxWidth > 720.dp || maxWidth > maxHeight
        Column(Modifier.fillMaxSize()) {
            Scroller { tools() }; buttons()
            if (full) map(Modifier.fillMaxWidth().weight(1f).navigationBarsPadding()) else if (wide) Row(Modifier.weight(1f)) { map(Modifier.weight(1.5f).fillMaxHeight()); text(Modifier.weight(1f).fillMaxHeight()) }
            else { map(Modifier.fillMaxWidth().weight(1f)); text(Modifier.fillMaxWidth().weight(1f)) }
        }
    }
}
