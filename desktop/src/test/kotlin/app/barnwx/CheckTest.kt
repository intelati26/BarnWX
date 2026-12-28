package app.barnwx

import java.time.ZoneId
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.*

/** The picture that checks the station against the area. */
class CheckTest {
    private val h = 3600L; private val from = 1_797_724_800L          // 20 Dec 2026, 0:00 UTC
    private val nan = Float.NaN

    /** Two days of an area at 40 and a station at 38, silent from hour 10 to 20; then a guess that is 10 too warm. */
    private fun check(): Check { val t = LongArray(48 * 12 + 18) { from + it * 300L }.filter { (it - from) / h !in 10..19 }.toLongArray(); val at = LongArray(49) { from + it * h }; val n = t.size
        return Check(from, t.last(), ZoneId.of("America/Chicago"), t, FloatArray(n) { 38f }, FloatArray(n) { 3f }, FloatArray(n) { if (it == 50) 0.1f else 0f }, FloatArray(n) { nan }, null, at, FloatArray(49) { 40f }, FloatArray(49) { if (it < 20) 0.5f else nan },
            from + 40 * h, longArrayOf(from + 48 * h, from + 49 * h, from + 50 * h), floatArrayOf(40f, 48f, 48f), { s -> Sun.height(s, 40.0, -95.0) }) }

    @Test fun modelMinusStationAndNothingMadeUp() { val c = check(); val all = c.part(from, from + 60 * h)
        assertEquals(2f, all.mean); assertEquals(0f, all.sd); assertEquals(38 * 12 + 1, all.n, "neither the silent hours nor those after the last analysis count"); assertEquals(0, c.part(from + 10 * h, from + 20 * h).n)
        assertTrue(c.summary.any { "12-19  Full Day     Bias +2.00F  SD 0.00F  n=72" in it }, "6 hours of it, up to midnight in Chicago"); assertTrue(c.summary.any { "12-20  Full Day     Bias +2.00F  SD 0.00F  n=168" in it }, c.summary.joinToString("\n")); assertTrue(c.summary.any { "Night of 12-20 into 12-21" in it }) }

    @Test fun thePictureIsWhole() { val s = check().svg(); val d = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(s.byteInputStream()); assertEquals("svg", d.documentElement.tagName)
        assertFalse("NaN" in s || "Infinity" in s); for (x in listOf("Mean: +2.00F", "+2.0F", "3mph", "URMA Frontier (16:00 UTC)", "RTMA Frontier (00:00 UTC)", "(Model - Station)")) assertTrue(x in s, x) }
}
