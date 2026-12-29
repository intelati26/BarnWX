package app.barnwx

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import java.time.LocalDate
import kotlin.test.*

/** Hiding lines by their legend, and pictures of what is left. */
@OptIn(ExperimentalComposeUiApi::class)
class PictureTest {
    private val l = lightLook; private var clock = 0L; private val given = ArrayList<Pair<String, ByteArray>>()
    private fun scene(content: @Composable () -> Unit) = ImageComposeScene(500, 700, Density(1f)) { CompositionLocalProvider(LocalGive provides { n, b -> given += n to b }) { Column(Modifier.fillMaxSize()) { content() } } }.also { themeChoice = "light" }
    private fun ImageComposeScene.frames(n: Int = 6): Bitmap { repeat(n) { clock += 50_000_000L; render(clock).close(); Thread.sleep(15) }; clock += 50_000_000L; return Bitmap.makeFromImage(render(clock)) }
    private fun ImageComposeScene.tap(x: Float, y: Float) { for (e in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) sendPointerEvent(e, Offset(x, y), timeMillis = clock / 1_000_000) }
    private fun Bitmap.where(c: Color): List<Pair<Int, Int>> { val k = c.toArgb(); return (0 until height).flatMap { y -> (0 until width).filter { getColor(it, y) == k }.map { it to y } } }
    @AfterTest fun end() { themeChoice = "auto" }

    @Test fun theLastLineStays() { val h = Hidden(); val all = listOf("a", "b"); h.toggle("a", all); assertTrue("a" in h); h.toggle("b", all); assertFalse("b" in h); h.toggle("a", all); assertFalse("a" in h) }
    @Test fun aLegendsGrayIsTheGraphsGray() { assertTrue(Sift.same(l.usualKey, l.usual, l)); assertTrue(Sift.same(l.farKey, l.far, l)); assertFalse(Sift.same(l.farKey, l.usual, l)); assertFalse(Sift.same(Color.Black, l.usual, l)); assertTrue(Sift.same(l.s1, l.s1.copy(alpha = 0.5f), l)); assertFalse(Sift.same(l.s1, l.s2, l)) }
    @Test fun theReachOfWhatIsLeft() { val r = Reach(); assertNull(r.of { true }); r.add(l.s1, 0f, 10f); r.add(l.s2, 90f, 100f); r.add(l.s2, Float.NaN, 5f); r.done(); assertEquals(0f to 100f, r.of { true }); assertEquals(0f to 10f, r.of { it == l.s1 }); assertNull(r.of { false }) }
    @Test fun fileNames() { val d = LocalDate.of(2026, 12, 29); assertEquals("barnwx-indoor-co2-2026-12-29.png", pictureName("Indoor CO\u2082", d)); assertEquals("barnwx-heating-degree-days-so-far-2026-12-29.png", pictureName("Heating degree days, so far", d)); assertEquals("barnwx-graph-2026-12-29.png", pictureName("\u00B0/..", d)) }

    /** Any graph with a legend: what is tapped goes, and the scale closes in on the rest. */
    @Test fun aTapOnTheLegendHidesTheLine() { val at = mutableStateOf<Int?>(null)
        val s = scene { Card { Head("Two lines"); Marks { Tag(l.s1, "Low line"); Tag(l.s2, "High line") }; Frame(10, List(10) { it / 9f * 5 } + List(10) { 90f + it }, emptyList(), at, "") { x, y, _ -> curve(FloatArray(10) { it / 9f * 5 }, l.s1, 3f, x, y); curve(FloatArray(10) { 90f + it }, l.s2, 3f, x, y) } } }
        try { val a = s.frames(); val low = a.where(l.s1).filter { it.second > 80 }; assertTrue(low.maxOf { it.second } - low.minOf { it.second } < 30); assertTrue(a.where(l.s2).any { it.second > 80 })
            val tag = a.where(l.s2).first { it.second < 80 }; s.tap(tag.first + 5f, tag.second + 1f); val b = s.frames(); assertTrue(b.where(l.s2).none { it.second > 80 })
            val now = b.where(l.s1).filter { it.second > 80 }; assertTrue(now.maxOf { it.second } - now.minOf { it.second } > 120, "the scale did not close in")
            val only = b.where(l.s1).first { it.second < 80 }; s.tap(only.first + 5f, only.second + 1f); assertTrue(s.frames().where(l.s1).any { it.second > 80 }, "the last line went too")
            s.tap(tag.first + 5f, tag.second + 1f); assertTrue(s.frames().where(l.s2).any { it.second > 80 }) } finally { s.close() } }

    /** A card scrolled out of a list and back still hides what was hidden. */
    @Test fun hiddenStaysThroughAScroll() { val at = mutableStateOf<Int?>(null); val there = mutableStateOf(true)
        val s = scene { val keep = androidx.compose.runtime.saveable.rememberSaveableStateHolder(); if (there.value) keep.SaveableStateProvider("card") { Card { Marks { Tag(l.s1, "One"); Tag(l.s2, "Other") }; Frame(10, List(10) { it.toFloat() }, emptyList(), at, "") { x, y, _ -> curve(FloatArray(10) { it.toFloat() }, l.s1, 3f, x, y); curve(FloatArray(10) { 9f - it }, l.s2, 3f, x, y) } } } }
        try { val a = s.frames(); assertTrue(a.where(l.s2).any { it.second > 80 }); val tag = a.where(l.s2).first { it.second < 60 }; s.tap(tag.first + 5f, tag.second + 1f); assertTrue(s.frames().where(l.s2).none { it.second > 80 })
            there.value = false; assertTrue(s.frames().where(l.s1).isEmpty()); there.value = true; val b = s.frames(); assertTrue(b.where(l.s1).any { it.second > 80 }); assertTrue(b.where(l.s2).none { it.second > 80 }) } finally { s.close() } }

    /** The sensors' own graphs, and a PNG of one: without the handle, the button and what is hidden, and with the time it is of. */
    @Test fun aPictureOfWhatIsShown() { val n = 100; val r = Readings(1_798_000_000, 1_798_030_000, LongArray(n) { 1_798_000_000L + it * 300 }, Array(Field.entries.size) { f -> FloatArray(n) { when (Field.entries[f]) { Field.TEMP -> 50f + it % 10; Field.DEW -> 20f; Field.RH -> 40f; else -> Float.NaN } } })
        val p = panels(setOf(Field.TEMP, Field.DEW)).first { it.id == "temp" }; assertEquals(listOf("Temperature"), p.only(listOf("Temperature")).series.map { it.label }); val hide = Hidden()
        val s = scene { Card { hidden("temp").let { h -> SideEffect { if ("Dew point" !in h && !hide.contains("x")) { h.toggle("Dew point", listOf("Temperature", "Dew point")); hide.toggle("x", listOf("x", "y")) } } }; PanelView(p, r, remember { mutableStateOf(null) }) } }
        try { val a = s.frames(); val grip = a.where(l.mute).filter { it.second > 100 }; assertTrue(grip.isNotEmpty()); assertTrue(a.where(l.s3).size < 5, "dew point drawn")
            s.tap(470f, grip.map { it.second }.average().toFloat()); var tries = 0; while (given.isEmpty() && tries++ < 60) s.frames(1)
            val (name, data) = given.single(); assertTrue(name.startsWith("barnwx-temperature-2")); val png = Bitmap.makeFromImage(Image.makeFromEncoded(data)); assertEquals(500, png.width)
            assertTrue(png.where(l.s1).size > 200); assertTrue(png.where(l.s3).isEmpty()); assertEquals(l.page.toArgb(), png.getColor(0, 0))
            assertTrue(png.where(l.mute).none { it.second > 100 }, "the handle is in the picture"); assertTrue(s.frames().where(l.mute).any { it.second > 100 }, "the handle did not come back") } finally { s.close() } }
}
