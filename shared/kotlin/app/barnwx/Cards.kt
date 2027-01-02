package app.barnwx

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The cards of the front page: their order, how large each is and which are hidden, as the user wants them. Kept as one setting, so it is in backups; without one the
 * page is as it comes. Warnings (a leak, an alert, an error) are no cards: they always show.
 */
object Cards {
    /** [size]: thirds of the width; 4 is the whole width and taller. */
    data class One(val key: String, val size: Int, val hidden: Boolean = false)
    private const val KEY = "front_cards"
    const val GRAPH = "24h"; const val TODAY = "today"; const val WEEKS = "weeks"; const val SUN = "sunmoon"; const val INDOORS = "indoors"; const val OTHERS = "beside"
    /** Those that are about more than one sensor. */
    val pages = setOf(GRAPH, TODAY, WEEKS, SUN, INDOORS, OTHERS)
    var saved by mutableStateOf(emptyList<One>()); private set

    fun load(db: Sql) { saved = parse(Settings.get(db, KEY).orEmpty()) }
    fun parse(s: String) = s.split(';').mapNotNull { x -> x.removePrefix("-").split(':').let { p -> val n = p.getOrNull(1)?.toIntOrNull(); if (p.size == 2 && p[0].isNotEmpty() && n != null) One(p[0], n.coerceIn(1, 4), x.startsWith("-")) else null } }.distinctBy { it.key }
    fun text(l: List<One>) = l.joinToString(";") { "${if (it.hidden) "-" else ""}${it.key}:${it.size}" }
    fun set(db: Sql, l: List<One>) { saved = l; Settings.set(db, KEY, text(l)) }
    fun reset(db: Sql) { saved = emptyList(); Settings.remove(db, KEY) }

    /** The sizes a card can have, and their names. */
    fun sizes(key: String): List<Pair<Int, String>> = when (key) { GRAPH, OTHERS -> listOf(3 to "Normal", 4 to "Tall"); TODAY, WEEKS, SUN, INDOORS -> listOf(3 to "Large"); else -> listOf(1 to "Small", 2 to "Medium", 3 to "Large") }
    fun usual(key: String) = sizes(key)[0].first
    fun span(o: One) = minOf(3, fit(o).size)
    private fun fit(o: One) = if (sizes(o.key).any { it.first == o.size }) o else o.copy(size = usual(o.key))

    /** [saved] with the cards of [now] it does not know, such as a new sensor's, each after the one it comes after by itself. Those that are not there now keep their places. */
    fun order(saved: List<One>, now: List<String>): List<One> {
        val out = saved.map(::fit).toMutableList()
        now.forEachIndexed { i, k -> if (out.none { it.key == k }) { val before = now.take(i).lastOrNull { b -> out.any { it.key == b } }; out.add(if (before == null) 0 else out.indexOfFirst { it.key == before } + 1, One(k, usual(k))) } }
        return out
    }
    /** [key] takes the place of [target], which makes room towards where [key] came from. */
    fun move(l: List<One>, key: String, target: String): List<One> { val a = l.indexOfFirst { it.key == key }; val b = l.indexOfFirst { it.key == target }; if (a < 0 || b < 0 || a == b) return l; return l.toMutableList().apply { add(b, removeAt(a)) } }
    /** Which cards, by number, stand in each row when each takes up so many thirds. */
    fun rows(spans: List<Int>): List<List<Int>> { val out = ArrayList<ArrayList<Int>>(); var room = 0; spans.forEachIndexed { i, s -> if (s > room) { out += ArrayList<Int>(); room = 3 }; out.last() += i; room -= s }; return out }
}

/** Cards side by side in thirds of the width, in one layout, so that one that is moved stays the same one. One child for each of [spans]. */
@Composable
internal fun Board(spans: List<Int>, modifier: Modifier = Modifier, content: @Composable () -> Unit) = Layout(content, modifier.fillMaxWidth()) { kids, room ->
    val gap = 8.dp.roundToPx(); val third = (room.maxWidth - 2 * gap) / 3
    val all = kids.mapIndexed { i, k -> val w = if (spans[i] >= 3) room.maxWidth else third * spans[i] + gap * (spans[i] - 1); k.measure(Constraints.fixedWidth(w)) }
    val rows = Cards.rows(spans); val tall = rows.map { r -> r.maxOf { all[it].height } }
    layout(room.maxWidth, tall.sum()) { var y = 0; rows.forEachIndexed { n, r -> var x = 0; r.forEach { i -> all[i].place(x, y); x += all[i].width + gap }; y += tall[n] } }
}

/** The front page while it is arranged: every card as a small sign with its name, at the width it has on the page. [names] are those that are there now, [more] the readings that can have a card made. */
@Composable
internal fun Arrange(db: Sql, names: Map<String, String>, more: List<Sense>, done: () -> Unit) {
    val c = look(); var list by remember { mutableStateOf(Cards.order(Cards.saved, names.keys.toList())) }; var chosen by remember { mutableStateOf<String?>(null) }; var held by remember { mutableStateOf<String?>(null) }
    fun keep(l: List<Cards.One>) { list = l; Cards.set(db, l) }
    val there = list.filter { it.key in names }; val shown = there.filter { !it.hidden }; val gone = there.filter { it.hidden }; val rects = remember { HashMap<String, Rect>() }
    Back(done)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text("Arrange cards", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f).padding(start = 4.dp))
        TextButton({ Cards.reset(db); chosen = null; list = Cards.order(emptyList(), names.keys.filterNot(Own::made)) }) { Text("Reset") }; TextButton(done) { Text("Done") } }
    val one = shown.firstOrNull { it.key == chosen }
    Card { if (one == null) Text("Drag a card by its dots, or tap one to resize, move or hide it.", color = c.soft, fontSize = 13.sp, modifier = Modifier.heightIn(min = 88.dp).wrapContentHeight())
        else Column(Modifier.heightIn(min = 88.dp)) { val i = shown.indexOf(one)
            Row(verticalAlignment = Alignment.CenterVertically) { Text(names[one.key].orEmpty(), color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Act("Earlier", i > 0) { keep(Cards.move(list, one.key, shown[i - 1].key)) }; Act("Later", i < shown.size - 1) { keep(Cards.move(list, one.key, shown[i + 1].key)) } }
            Row(verticalAlignment = Alignment.CenterVertically) { Cards.sizes(one.key).let { s -> if (s.size > 1) s.forEach { (n, name) -> Choice(name, n == one.size) { keep(list.map { if (it.key == one.key) it.copy(size = n) else it }) } } }
                Spacer(Modifier.weight(1f)); if (Own.made(one.key)) Act("Remove", true) { keep(list - one); chosen = null } else Act("Hide", true) { keep(list.map { if (it.key == one.key) it.copy(hidden = true) else it }); chosen = null } } } }
    var adding by remember { mutableStateOf(false) }; val free = more.filter { s -> list.none { it.key == Own.key(s) } }
    if (free.isNotEmpty()) TextButton({ adding = !adding }) { Text(if (adding) "Close" else "+ Add a card for any reading") }
    if (adding) Card { SensePick(free) { s -> val k = Own.key(s); keep(Own.add(list, k)); chosen = k; adding = false } }
    val now by rememberUpdatedState(shown)
    Board(shown.map(Cards::span), Modifier.pointerInput(Unit) { awaitEachGesture {
        // the drag is followed here and not on the card, which moves away under the finger
        val down = awaitFirstDown(false); val key = now.firstOrNull { o -> rects[o.key]?.let { it.contains(down.position) && down.position.x < it.left + 40.dp.toPx() } == true }?.key ?: return@awaitEachGesture
        var past: String? = null
        try { drag(down.id) { e -> e.consume(); held = key
            val over = now.firstOrNull { rects[it.key]?.contains(e.position) == true }?.key
            if (over == null || over == key) past = null else if (over != past) { list = Cards.move(list, key, over); past = over } }          // a card just passed can still be under the finger: not back again
        } finally { if (held != null) { held = null; Cards.set(db, list) } }
    } }) {
        shown.forEach { o -> key(o.key) { val on = o.key == held || o.key == chosen; val shape = RoundedCornerShape(12.dp)
            Row(Modifier.onGloballyPositioned { rects[o.key] = it.boundsInParent() }.padding(vertical = 4.dp).fillMaxWidth().clip(shape).background(c.card).border(if (on) 2.dp else 1.dp, if (on) c.s1 else c.grid, shape).clickable { chosen = if (chosen == o.key) null else o.key }.height(if (o.size == 4) 72.dp else 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("\u22EE\u22EE", color = c.soft, fontSize = 16.sp, modifier = Modifier.padding(start = 10.dp, end = 8.dp))
                Text(names[o.key].orEmpty(), color = c.ink, fontSize = 13.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 6.dp)) } } }
    }
    if (gone.isNotEmpty()) { Text("Hidden: tap to show again", color = c.soft, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 10.dp))
        FlowRow { gone.forEach { o -> TextButton({ keep(list.map { if (it.key == o.key) it.copy(hidden = false) else it }) }) { Text("+ " + names[o.key].orEmpty()) } } } }
    Small("A hidden sensor is still stored, and on the Graphs page. Warnings such as a leak or your alerts always show.")
}
@Composable private fun Act(text: String, on: Boolean, go: () -> Unit) = Text(text, color = if (on) look().s1 else look().grid, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable(on, onClick = go).padding(horizontal = 8.dp, vertical = 10.dp))
