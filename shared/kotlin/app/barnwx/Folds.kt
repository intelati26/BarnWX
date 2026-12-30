package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// What is not needed every time stands folded in one line that says what is inside.

/** Which folds are open, until the app is closed. */
object Folds {
    private val open = mutableStateMapOf<String, Boolean>()
    /** Everything open: for the check that draws every page. */
    var all by mutableStateOf(false)
    fun open(id: String, first: Boolean = false) = all || open[id] ?: first
    fun show(id: String) { open[id] = true }
    fun toggle(id: String, first: Boolean = false) { open[id] = !(open[id] ?: first) }
}

/** The line that folds and unfolds, as high as a thumb needs. */
@Composable
internal fun Modifier.folds(id: String, first: Boolean = false): Modifier { val on = Folds.open(id, first)
    return fillMaxWidth().semantics { stateDescription = if (on) "Open" else "Folded" }.clickable(role = Role.Button, onClickLabel = if (on) "Fold" else "Open") { Folds.toggle(id, first) }.heightIn(min = 48.dp) }

/** A part of Settings: its name and, folded, how it is set [now]. */
@Composable
internal fun Section(title: String, now: String, first: Boolean = false, color: Color = look().ink, content: @Composable ColumnScope.() -> Unit) {
    val c = look(); val on = Folds.open(title, first)
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.folds(title, first).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = color, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                if (!on && now.isNotEmpty()) Text(now, color = c.soft, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(if (on) "\u25B4" else "\u25BE", color = c.soft, fontSize = 13.sp, modifier = Modifier.padding(start = 12.dp))
        }
        if (on) Column(Modifier.fillMaxWidth().padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

/** An explanation in a line or two, and the rest of it for whoever asks. What is downloaded and who learns where the user is belongs in [short]. */
@Composable
internal fun Brief(short: String, more: String) {
    val c = look(); var on by remember(short) { mutableStateOf(false) }
    Small(if (on) "$short $more" else short)
    if (!on && !Folds.all) Text("More", color = c.s1, fontSize = 12.sp, modifier = Modifier.clickable(role = Role.Button) { on = true }.padding(top = 6.dp, bottom = 6.dp, end = 24.dp))
}
