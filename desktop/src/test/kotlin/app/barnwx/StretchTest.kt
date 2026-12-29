package app.barnwx

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.*
import kotlin.test.*

/** Graphs made taller by hand: how far the handle goes, and the closer scale they get. */
class StretchTest {
    private val all = panels(Field.entries.toSet()).associateBy { it.id }
    private fun close(id: String, vararg v: Float): Scale { val p = all.getValue(id); return p.close(p.series.map { v }, 6) }

    @Test fun theHandleFollowsTheFinger() { assertEquals(2f, stretched(1f, 128f, 128f)); assertEquals(1.5f, stretched(2f, -64f, 128f)) }
    @Test fun neverBelowTheUsualHeightNorOverFiveTimes() { assertEquals(1f, stretched(1.2f, -900f, 128f)); assertEquals(5f, stretched(4.5f, 900f, 128f)) }
    @Test fun aTapGoesThereAndBack() { assertEquals(3f, toggled(1f)); assertEquals(1f, toggled(3f)); assertEquals(1f, toggled(1.4f)) }
    /** 44 to 52 percent fills most of the graph instead of a twelfth of it. */
    @Test fun humidityIsNoLongerZeroToHundred() { val s = close("rh", 44f, 52f); assertTrue(s.lo in 40f..44f && s.hi in 52f..55f, "${s.lo} to ${s.hi}"); assertTrue(s.marks.size >= 6) }
    @Test fun humidityNeverPassesHundredOrZero() { close("rh", 99f, 100f).let { assertEquals(100f, it.hi, 0.01f); assertTrue(it.lo >= 93f) }; close("rh", 0f, 1f).let { assertEquals(0f, it.lo, 0.01f) } }
    @Test fun dustNeverStartsBelowZero() { for (v in listOf(0f, 0.3f, 2f, 40f)) assertTrue(close("pm25", v, v + 0.4f).lo >= 0f, "$v") }
    /** Every value stays on the graph, whatever the sensor; a state is only ever 0, 1 or 2. */
    @Test fun nothingFallsOff() { for (p in all.values.filter { it.words == null }) for ((a, b) in listOf(0f to 0f, 0f to 1f, 3.2f to 3.3f, 12f to 24f)) { val s = p.close(p.series.map { floatArrayOf(a, b) }, 6); assertTrue(s.lo <= a + 0.01f && s.hi >= b - 0.01f, "${p.id}: $a to $b on ${s.lo} to ${s.hi}") } }
    /** A bar's length is its value, so it has to begin at zero. */
    @Test fun barsStillBeginAtZero() { for (id in listOf("wind", "rain", "strikes")) assertEquals(0f, close(id, 12f, 14f).lo, id) }
    @Test fun directionsAndStatesKeepTheirScale() { assertEquals(360f, close("dir", 170f, 190f).hi); assertEquals(0f, close("dir", 170f, 190f).lo); assertEquals(2f, close("leak1", 0f, 0f).hi) }
    @Test fun aFlatLineIsNotAllNoise() { val s = close("tin", 70f, 70.1f); assertTrue(s.hi - s.lo >= 1.2f) }
    @Test fun noReadings() { for (p in all.values) p.close(p.series.map { floatArrayOf(Float.NaN) }, 6).let { assertTrue(it.hi > it.lo, p.id) } }
    /** A finger on the handle stretches the graph and does not scroll the page; a tap puts it back. */
    @OptIn(ExperimentalComposeUiApi::class) @Test fun aFingerOnTheHandle() {
        val times = mutableFloatStateOf(1f); var scrolled = 0
        val s = ImageComposeScene(300, 300, Density(1f)) { val scroll = rememberScrollState(); scrolled = scroll.value; Column(Modifier.fillMaxSize().verticalScroll(scroll)) { Spacer(Modifier.height(100.dp * times.floatValue)); Grip(times, 100.dp); Spacer(Modifier.height(900.dp)) } }
        try { var at = 0L; fun send(e: PointerEventType, y: Float) { s.sendPointerEvent(e, Offset(150f, y), timeMillis = at / 1_000_000, type = PointerType.Touch); at += 20_000_000L; s.render(at).close() }
            s.render(0).close(); send(PointerEventType.Press, 110f); for (y in 120..230 step 10) send(PointerEventType.Move, y.toFloat()); send(PointerEventType.Release, 230f)
            assertTrue(times.floatValue in 1.8f..2.3f, "${times.floatValue}"); assertEquals(0, scrolled)
            val y = 100 * times.floatValue + 11; at += 1_000_000_000L; send(PointerEventType.Press, y); send(PointerEventType.Release, y); assertEquals(1f, times.floatValue)
        } finally { s.close() }
    }
}
