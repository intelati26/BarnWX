package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlin.math.abs

// Hiding what a graph's legend names, in any graph: the legend and the drawing already share their colors, so a color is what is hidden.

/** The colors hidden in one card, and those its graphs draw with. */
class Sift {
    private val off = mutableStateMapOf<Color, Unit>(); private val drawn = mutableStateMapOf<Color, Unit>(); private val tags = HashMap<Color, Int>()
    val any get() = off.isNotEmpty()
    internal fun draws(c: Color) { if (c !in drawn) drawn[c] = Unit }
    internal fun tag(c: Color, on: Boolean) { val n = (tags[c] ?: 0) + if (on) 1 else -1; if (n > 0) tags[c] = n else tags.remove(c) }
    fun hidden(tag: Color) = tag in off
    /** Whether something is drawn in the color of this legend entry; other entries only tell a number. */
    fun can(tag: Color, l: Look) = drawn.keys.any { same(tag, it, l) }
    /** Whether a drawing in the color [c] is left out. */
    fun out(c: Color, l: Look) = off.keys.any { same(it, c, l) }
    /** Hides or shows; the last one shown stays. */
    fun toggle(tag: Color, l: Look) { if (tag in off) off.remove(tag) else if (tags.keys.any { it != tag && it !in off && can(it, l) }) off[tag] = Unit }
    companion object {
        /** So that a card scrolled away and back still hides the same. */
        internal val saver = Saver<Sift, LongArray>({ s -> s.off.keys.map { it.value.toLong() }.toLongArray() }, { a -> Sift().apply { a.forEach { off[Color(it.toULong())] = Unit } } })
        /** The legend writes the two grays as they come out on a card. Anything else may be drawn fainter than its legend. */
        internal fun same(tag: Color, c: Color, l: Look) = when { tag == l.usualKey -> c == l.usual; tag == l.farKey -> c == l.far; tag == l.mute && c == l.usual -> true; c == l.usual || c == l.far -> false; else -> c.copy(alpha = 1f) == tag.copy(alpha = 1f) }
    }
}

/** From where to where the drawings of each color go, in the graph's own values, so that the scale can fit what is left when some are hidden. */
class Reach {
    private val all = HashMap<Color, FloatArray>(); private var changes by mutableIntStateOf(0)
    internal fun add(c: Color, a: Float, b: Float) { val lo = minOf(a, b); val hi = maxOf(a, b); if (!lo.isFinite() || !hi.isFinite()) return; val r = fresh[c]; if (r == null) fresh[c] = floatArrayOf(lo, hi) else { if (lo < r[0]) r[0] = lo; if (hi > r[1]) r[1] = hi } }
    private val fresh = HashMap<Color, FloatArray>()
    /** After each drawing. Values come back from places on the screen, so a tiny difference is none. */
    internal fun done() { val near = (fresh.values.maxOfOrNull { it[1] } ?: 0f) - (fresh.values.minOfOrNull { it[0] } ?: 0f)
        val moved = fresh.keys != all.keys || fresh.any { (c, r) -> val o = all.getValue(c); abs(o[0] - r[0]) > near * 0.01f || abs(o[1] - r[1]) > near * 0.01f }
        if (moved) { all.clear(); all.putAll(fresh); changes++ }; fresh.clear() }
    /** Lowest and highest of what is shown; null before the first drawing. */
    fun of(shown: (Color) -> Boolean): Pair<Float, Float>? { changes; val some = all.filterKeys(shown).values; return if (some.isEmpty()) null else some.minOf { it[0] } to some.maxOf { it[1] } }
}

/** Draws as [to] does, but leaves out the hidden colors, and notes what each color reaches; [value] turns a height on the screen into the graph's value. */
internal class Sifted(private val to: DrawScope, private val sift: Sift, private val look: Look, private val reach: Reach?, private val value: (Float) -> Float) : DrawScope by to {
    private fun on(c: Color, a: Float, b: Float): Boolean { sift.draws(c); reach?.add(c, value(a), value(b)); return !sift.out(c, look) }
    override fun drawLine(color: Color, start: Offset, end: Offset, strokeWidth: Float, cap: StrokeCap, pathEffect: PathEffect?, alpha: Float, colorFilter: ColorFilter?, blendMode: BlendMode) { if (on(color, start.y, end.y)) to.drawLine(color, start, end, strokeWidth, cap, pathEffect, alpha, colorFilter, blendMode) }
    override fun drawRect(color: Color, topLeft: Offset, size: Size, alpha: Float, style: DrawStyle, colorFilter: ColorFilter?, blendMode: BlendMode) { if (on(color, topLeft.y, topLeft.y + size.height)) to.drawRect(color, topLeft, size, alpha, style, colorFilter, blendMode) }
    override fun drawRoundRect(color: Color, topLeft: Offset, size: Size, cornerRadius: CornerRadius, style: DrawStyle, alpha: Float, colorFilter: ColorFilter?, blendMode: BlendMode) { if (on(color, topLeft.y, topLeft.y + size.height)) to.drawRoundRect(color, topLeft, size, cornerRadius, style, alpha, colorFilter, blendMode) }
    override fun drawCircle(color: Color, radius: Float, center: Offset, alpha: Float, style: DrawStyle, colorFilter: ColorFilter?, blendMode: BlendMode) { if (on(color, center.y, center.y)) to.drawCircle(color, radius, center, alpha, style, colorFilter, blendMode) }
    override fun drawPath(path: Path, color: Color, alpha: Float, style: DrawStyle, colorFilter: ColorFilter?, blendMode: BlendMode) { if (path.isEmpty) return; val b = path.getBounds(); if (on(color, b.top, b.bottom)) to.drawPath(path, color, alpha, style, colorFilter, blendMode) }
    override fun drawPoints(points: List<Offset>, pointMode: PointMode, color: Color, strokeWidth: Float, cap: StrokeCap, pathEffect: PathEffect?, alpha: Float, colorFilter: ColorFilter?, blendMode: BlendMode) { if (points.isEmpty()) return; if (on(color, points.minOf { it.y }, points.maxOf { it.y })) to.drawPoints(points, pointMode, color, strokeWidth, cap, pathEffect, alpha, colorFilter, blendMode) }
}

/** A legend entry in the color [col]: a tap hides what is drawn in it, and the entry stays there faintly to bring it back. In a picture a hidden one is left out. */
@Composable
internal fun Sifting(col: Color, content: @Composable () -> Unit) {
    val shot = LocalShot.current; val c = look(); if (shot == null) { content(); return }; val sift = shot.sift; val off = sift.hidden(col)
    DisposableEffect(sift, col) { sift.tag(col, true); onDispose { sift.tag(col, false) } }
    if (off && shot.still) return
    Box((if (sift.can(col, c)) Modifier.clickable(onClickLabel = if (off) "Show" else "Hide", role = Role.Checkbox) { sift.toggle(col, c) } else Modifier).alpha(if (off) 0.4f else 1f).padding(vertical = 3.dp)) { content() }
}
