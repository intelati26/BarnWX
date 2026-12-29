package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Making a graph taller, so that small changes show: a handle under it to drag, or to tap.

/** How many times its usual height a graph can be, and what a tap on the handle makes it. */
const val TALLEST = 5f; const val TAPPED = 3f

/** The height, in times the usual one, after the handle of a graph [usual] pixels tall is dragged down by [by]. */
fun stretched(now: Float, by: Float, usual: Float) = (now + by / usual).coerceIn(1f, TALLEST)
/** After a tap: up from the usual height, and back to it from any other. */
fun toggled(now: Float) = if (now > 1f) 1f else TAPPED
/** The fewest marks on the scale of a graph this many times its usual height. */
fun marksFor(times: Float) = if (times >= 2f) 6 else 3

private val kept = HashMap<String, MutableFloatState>()
/** How many times its usual height a graph is. With a [key] it stays so on every page until the app is closed, else for as long as its page is open. */
@Composable
fun tallness(key: String? = null): MutableFloatState = if (key != null) remember(key) { kept.getOrPut(key) { mutableFloatStateOf(1f) } } else rememberSaveable { mutableFloatStateOf(1f) }

/** The handle under a graph that is [usual] tall when it is not stretched. It is narrow, so that a finger scrolling the page seldom starts on it. */
@Composable
fun ColumnScope.Grip(times: MutableFloatState, usual: Dp) {
    if (LocalShot.current?.still == true) return; val c = look(); val px = with(LocalDensity.current) { usual.toPx() }; val says = if (times.floatValue > 1f) "Back to the usual height" else "Make the graph taller"
    Box(Modifier.fillMaxWidth()) { MakePicture(Modifier.align(Alignment.CenterEnd))
    Canvas(Modifier.align(Alignment.Center).size(96.dp, 22.dp).clip(RoundedCornerShape(8.dp)).semantics { contentDescription = says }
        .draggable(rememberDraggableState { times.floatValue = stretched(times.floatValue, it, px) }, Orientation.Vertical)
        .clickable(onClickLabel = says, role = Role.Button) { times.floatValue = toggled(times.floatValue) }) {
        val w = 32.dp.toPx(); val h = 4.dp.toPx(); drawRoundRect(if (times.floatValue > 1f) c.soft else c.mute, Offset((size.width - w) / 2, (size.height - h) / 2), Size(w, h), CornerRadius(h / 2)) } }
    LocalShot.current?.said?.takeIf { it.isNotEmpty() }?.let { Small(it) }
}
