package app.barnwx

import java.time.LocalDate
import kotlin.test.*

/** What the graphs draw from odd stations: slow ones, counters with holes, records of a few days. */
class DrawTest {
    /** The length of all pieces of the line, which runs level. */
    private fun wide(t: LongArray, v: FloatArray): Float { var s = 0f; var x = 0f
        for (p in linePath(t, v, { it.toFloat() }, { it })) when (p.type) { androidx.compose.ui.graphics.PathSegment.Type.Move -> x = p.points[0]; androidx.compose.ui.graphics.PathSegment.Type.Line -> { s += p.points[2] - p.points[0]; x = p.points[2] }; else -> {} }
        return s }
    private fun flat(n: Int) = FloatArray(n) { 5f }

    @Test fun aStationThatStoresEveryHalfHourHasALine() { val t = LongArray(48) { 1000 + it * 1800L }; assertEquals(47 * 1800f, wide(t, flat(48)), 1f) }
    @Test fun aHoleStaysAHole() { val t = LongArray(24) { 1000 + it * 300L + if (it >= 12) 3600 else 0 }; assertEquals(22 * 300f, wide(t, flat(24)), 1f)
        val slow = LongArray(48) { 1000 + it * 1800L + if (it >= 24) 7200 else 0 }; assertEquals(46 * 1800f, wide(slow, flat(48)), 1f) }
    @Test fun oneReadingAloneIsSeen() { assertTrue(wide(longArrayOf(100), flat(1)) in 0.5f..4f); assertEquals(0f, wide(longArrayOf(1, 2), FloatArray(2) { Float.NaN })) }

    @Test fun rainOfEarlierDaysIsNotDrawnAgain() {
        val total = floatArrayOf(0f, 1.5f, Float.NaN, 1.5f, 1.6f); val t = longArrayOf(0, 300, 85800, 86400, 90000)
        val h = rainHours(t, total, 3, 5, 86400); assertEquals(0.1f, h[0], 1e-4f); assertEquals(0f, h[1]); assertEquals(0.1f, h.sum(), 1e-4f) }
    /** Steady rain from 3 to 5 PM is in two bars, not three: the reading at 5:00 tells what fell before it. */
    @Test fun rainUntilTheHourStaysInIt() { val t = LongArray(288) { it * 300L }; val total = FloatArray(288) { ((it - 180) * 0.05f).coerceIn(0f, 1.2f) }
        val h = rainHours(t, total, 0, 288, 0); assertEquals(listOf(15, 16), h.indices.filter { h[it] > 0.001f }); assertEquals(0.6f, h[15], 1e-4f); assertEquals(0.6f, h[16], 1e-4f) }

    private fun day(n: Int, lo: Float, hi: Float, rain: Float = 0f) = Day(n, 0, 1, 288, lo, 0, hi, 0, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 0, 1f, 1f, 1f, 1f, 1f, 0, rain, 0, 1f, 1f, 0f, 1f, 1f, 0, false, false, false)
    @Test fun aNewStationsYearHasRoomForTheAverages() { val (lo, hi) = yearRange(listOf(day(20261220, 51f, 58f)), listOf(24f, 91f)); assertTrue(lo <= 24f && hi >= 91f); val (a, b) = yearRange(listOf(day(20261220, 60f, 60f)), emptyList()); assertTrue(b > a) }
    @Test fun aHundredthOfAnInchIsRain() { assertEquals("2 days", rainDays(listOf(day(1, 1f, 2f, 0.01f), day(2, 1f, 2f, 0.3f), day(3, 1f, 2f), day(4, 1f, 2f, Float.NaN)))); assertEquals("1 day", rainDays(listOf(day(1, 1f, 2f, 0.02f)))) }
}
