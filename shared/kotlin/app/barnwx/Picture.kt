package app.barnwx

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

// Choosing what a graph shows, by tapping its legend, and giving a card with graphs away as a picture (PNG) of just that.

/** The lines of one graph that the user has hidden, by the names in its legend. Kept until the app is closed. */
class Hidden {
    private val names = mutableStateMapOf<String, Unit>()
    operator fun contains(name: String) = name in names
    /** Hides [name] or shows it again; the last of [all] that is shown stays. */
    fun toggle(name: String, all: List<String>) { if (name in names) names.remove(name) else if (all.any { it != name && it !in names }) names[name] = Unit }
}
private val kept = HashMap<String, Hidden>()
@Composable internal fun hidden(id: String): Hidden = remember(id) { kept.getOrPut(id) { Hidden() } }

/** A card, or a stack of them, that a picture can be made of. While [taking], handles and hidden names are left out. */
class Shot(private val outer: Shot?, val sift: Sift = Sift()) {
    var taking by mutableStateOf(false); internal set
    /** Bumped to ask for a picture. It is not [taking] itself: that goes off as soon as the image is there, and would stop the work that is still to be done with it. */
    internal var asked by mutableIntStateOf(0)
    fun take() { if (!taking) { taking = true; asked++ } }
    internal var layer by mutableStateOf<GraphicsLayer?>(null)
    /** What it is of, for the file's name. */
    var name = "graph"
    var said by mutableStateOf("")
    /** This card is being taken, by itself or with others. */
    val still: Boolean get() = taking || outer?.still == true
}
val LocalShot = staticCompositionLocalOf<Shot?> { null }

/** Where pictures go instead of to the platform's window; for the tests. */
internal val LocalGive = staticCompositionLocalOf<(suspend (String, ByteArray) -> Unit)?> { null }

/** The file name for a picture of [name] made on [day]: letters and digits only, as every system takes them. */
internal fun pictureName(name: String, day: LocalDate = LocalDate.now()) = "barnwx-" + name.lowercase().replace('\u2082', '2').replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { "graph" } + "-$day.png"

/** Something a picture can be made of; its [Modifier.taken] goes around what is to be in it. */
@Composable
internal fun rememberShot(): Shot {
    val outer = LocalShot.current; val sift = rememberSaveable(saver = Sift.saver) { Sift() }; val shot = remember(outer, sift) { Shot(outer, sift) }; val give = LocalGive.current ?: rememberGive(); val made = LocalGraphicsContext.current
    LaunchedEffect(shot.asked) { if (!shot.taking) return@LaunchedEffect
        val layer = made.createGraphicsLayer(); shot.layer = layer; shot.said = ""
        try {
            repeat(3) { withFrameNanos {} }          // once without the handles, and drawn into the layer
            val image = layer.toImageBitmap(); shot.taking = false; val data = withContext(Dispatchers.Default) { image.png() }; give(pictureName(shot.name), data)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { shot.said = "No picture: ${e.real().why}" } finally { shot.taking = false; shot.layer = null; made.releaseGraphicsLayer(layer) } }
    return shot
}
@Composable
internal fun Modifier.taken(shot: Shot): Modifier { val page = look().page
    return drawWithContent {
        val l = shot.layer; val card = this
        if (l == null) drawContent() else { l.record { drawRect(page); card.drawContent() }; drawLayer(l) }
    }
}
/** The same on a line of its own, for graphs without a handle. */
@Composable
internal fun PictureLine() = Box(Modifier.fillMaxWidth()) { MakePicture(Modifier.align(androidx.compose.ui.Alignment.CenterEnd)) }

/** Makes the picture of the card it stands in. */
@Composable
internal fun MakePicture(modifier: Modifier = Modifier, text: String = "PNG", shot: Shot? = LocalShot.current) { if (shot == null || shot.still) return
    Text(text, color = look().soft, fontSize = 12.sp, modifier = modifier.clickable(!shot.taking, onClickLabel = "Make a picture of this", role = Role.Button) { shot.take() }.padding(horizontal = 8.dp, vertical = 4.dp)) }

/** A name in a legend: a tap hides what it stands for, and it stays there faintly to bring it back. In a picture it is left out. */
@Composable
internal fun Legend(hide: Hidden, name: String, all: List<String>, content: @Composable () -> Unit) {
    val off = name in hide; if (off && LocalShot.current?.still == true) return
    Box(Modifier.clickable(onClickLabel = if (off) "Show" else "Hide", role = Role.Checkbox) { hide.toggle(name, all) }.alpha(if (off) 0.4f else 1f).padding(vertical = 3.dp)) { content() }
}

private val moment = DateTimeFormatter.ofPattern("d MMM yyyy")
/** "28 Dec 2026, 3:49 PM to 29 Dec 2026, 3:49 PM", under a picture: the times on the graph do not tell the year. */
internal fun stretchOf(from: Long, to: Long) = listOf(from, to).joinToString(" to ") { t -> "${Instant.ofEpochSecond(t).atZone(zone).format(moment)}, ${clockTime(t)}" }
