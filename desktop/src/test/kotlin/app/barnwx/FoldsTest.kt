package app.barnwx

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Bitmap
import kotlin.test.*

/** What is folded away opens at a tap, and colors that can be read. */
@OptIn(ExperimentalComposeUiApi::class)
class FoldsTest {
    @Test fun aFoldOpensAndCloses() { assertFalse(Folds.open("a test")); Folds.toggle("a test"); assertTrue(Folds.open("a test")); Folds.toggle("a test"); assertFalse(Folds.open("a test")) }
    @Test fun oneThatStartsOpenCloses() { assertTrue(Folds.open("another test", true)); Folds.toggle("another test", true); assertFalse(Folds.open("another test", true)) }

    @Test fun aSectionShowsItsContentAfterATap() { val mark = Color(0xFF12AB34); val s = ImageComposeScene(300, 200, Density(1f)) { Column(Modifier.fillMaxSize().background(Color.White)) { Section("A section for a test", "how it is set") { Box(Modifier.size(40.dp).background(mark)) } } }
        var t = 0L; fun there(): Boolean { repeat(3) { t += 50_000_000L; s.render(t).close() }; val b = Bitmap.makeFromImage(s.render(t)); return (0 until 200).any { b.getColor(10, it) == mark.toArgb() } }
        fun tap() { for (e in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) s.sendPointerEvent(e, Offset(150f, 5f), timeMillis = t / 1_000_000) }
        try { assertFalse(there()); tap(); assertTrue(there()); tap(); assertFalse(there()) } finally { s.close() } }

    /** The contrast of two colors, by the W3C's formula: 4.5 is its least for text, 3 for the lines of a graph. */
    private fun apart(a: Color, b: Color): Float { val x = a.luminance(); val y = b.luminance(); return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f) }
    @Test fun theFormulaIsRight() { assertEquals(21f, apart(Color.White, Color.Black), 0.01f); assertEquals(4.54f, apart(Color(0xFF767676), Color.White), 0.01f) }
    @Test fun theLightThemeCanBeRead() { val l = lightLook; for (on in listOf(l.page, l.card)) for (c in listOf(l.ink, l.soft, l.s1)) assertTrue(apart(c, on) >= 4.5f); for (c in listOf(l.s1, l.s2, l.s3)) assertTrue(apart(c, l.card) >= 3f) }
    @Test fun whatCanBeTappedIsInOneColor() { for (dark in listOf(true, false)) { val s = accented(lightLook, dark); assertEquals(lightLook.s1, s.primary); assertEquals(lightLook.s1, s.secondary); assertEquals(lightLook.s1, s.tertiary) }; assertTrue(apart(lightLook.s1, accented(lightLook, false).onPrimary) >= 4.5f) }
}
