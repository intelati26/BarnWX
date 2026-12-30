package app.barnwx

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Bitmap
import kotlin.test.*

/** Rows of choices show that they go on, and arrows are big enough to find. */
@OptIn(ExperimentalComposeUiApi::class)
class RowsTest {
    private fun row(wide: Int): Bitmap { val s = ImageComposeScene(200, 40, Density(1f)) { Box(Modifier.fillMaxSize().background(Color.White)) { Scroller { Box(Modifier.size(wide.dp, 40.dp).background(Color.Black)) } } }
        try { s.render(0).close(); return Bitmap.makeFromImage(s.render(50_000_000L)) } finally { s.close() } }
    private fun Bitmap.gray(x: Int) = getColor(x, 20) and 0xFF

    @Test fun aLongRowFadesWhereItGoesOn() { val b = row(500); assertEquals(0, b.gray(5)); assertEquals(0, b.gray(150)); assertTrue(b.gray(182) in 90..165); assertTrue(b.gray(198) > 225) }
    @Test fun aShortRowDoesNot() { val b = row(200); assertEquals(listOf(0, 0, 0), listOf(1, 100, 198).map { b.gray(it) }) }

    /** What is cut off by only a little is dimmed over only that little. */
    @Test fun aLittleMoreFadesALittle() { val b = row(210); assertEquals(0, b.gray(185)); assertTrue(b.gray(199) > 200) }

    private fun taps(on: Boolean, at: List<Offset>): Int { var n = 0; val s = ImageComposeScene(100, 100, Density(1f)) { Arrow("\u2039", "Earlier", on, 48.dp) { n++ } }
        try { s.render(0).close(); for (p in at) for (e in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) s.sendPointerEvent(e, p); return n } finally { s.close() } }
    @Test fun anArrowTakesTapsAllOver() = assertEquals(4, taps(true, listOf(Offset(2f, 2f), Offset(46f, 2f), Offset(2f, 46f), Offset(46f, 46f))))
    @Test fun anArrowThatIsOffTakesNone() = assertEquals(0, taps(false, listOf(Offset(24f, 24f))))
}
