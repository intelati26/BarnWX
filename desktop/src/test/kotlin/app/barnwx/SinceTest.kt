package app.barnwx

import java.time.LocalDate
import kotlin.test.*

/** The front card's two lines on the last six weeks: how far from normal, and since when. The record is made up: every year alike but for the years a test changes. */
class SinceTest {
    private val end = LocalDate.of(2026, 12, 30); private val today = LocalDate.of(2026, 12, 31)
    /** 50 degrees and 0.1 inch every day since 1961, with [temp] and [rain] added to the days of the given years. */
    private fun run(temp: Map<Int, Float> = emptyMap(), rain: Map<Int, Float> = emptyMap(), gone: Set<Int> = emptySet()): Rarity.Run {
        val from = LocalDate.of(1961, 1, 1); val n = (end.toEpochDay() - from.toEpochDay()).toInt() + 1; val year = IntArray(n) { from.plusDays(it.toLong()).year }
        fun t(add: Float) = FloatArray(n) { if (year[it] in gone) Float.NaN else 50f + add + (temp[year[it]] ?: 0f) }
        val near = Past("X", "Made Up", from.toEpochDay(), t(10f), t(-10f), FloatArray(n) { if (year[it] in gone) Float.NaN else 0.1f + (rain[year[it]] ?: 0f) }, FloatArray(n))
        return Rarity.run(Past("me", "Mine", end.toEpochDay(), FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0)), near, emptyMap(), last = end)!!
    }

    @Test fun theLineSaysHowFarFromNormalAndSinceWhen() { val (t, r) = weekLines(run(mapOf(2026 to 3f, 2025 to 3.2f), mapOf(2026 to 0.03f, 2015 to 0.05f)), today)
        assertEquals("+3.0\u00B0F compared to 1991\u20132020" to "as warm as last year", t); assertEquals("wettest since 2015", r!!.second); assertTrue(r.first.startsWith("+1.") && r.first.endsWith(" in"), r.first) }
    @Test fun aWarmerYearBeforeIsNotCalledAlike() = assertEquals("last year was warmer", weekLines(run(mapOf(2026 to 3f, 2025 to 6f)), today).first!!.second)
    @Test fun twoYearsAgoIsSaidToo() = assertEquals("warmest since 2024", weekLines(run(mapOf(2026 to 3f, 2024 to 4f)), today).first!!.second)
    /** 2012 is one of the thirty years of the normal: its -5 lowers that by 0.17. */
    @Test fun coldAndDryAreSaidTheSameWay() { val (t, r) = weekLines(run(mapOf(2026 to -3f, 2012 to -5f), mapOf(2026 to -0.05f, 2025 to -0.08f)), today)
        assertEquals("\u22122.8\u00B0F compared to 1991\u20132020" to "coolest since 2012", t); assertEquals("\u22122.1 in" to "last year was drier", r) }
    /** On January 1 the six weeks end in the year before, and "last year" would name the wrong one. */
    @Test fun onNewYearsDayTheYearIsWritten() = assertEquals("as warm as 2025", weekLines(run(mapOf(2026 to 3f, 2025 to 3.2f)), LocalDate.of(2027, 1, 1)).first!!.second)
    @Test fun yearsWithoutReadingsAreCounted() = assertEquals("warmest since 2023, 2 years unknown", weekLines(run(mapOf(2026 to 3f, 2023 to 4f), gone = setOf(2024, 2025)), today).first!!.second)
    @Test fun neverSoWarmInTheRecord() = assertEquals("warmest in the record used, from 1961", weekLines(run(mapOf(2026 to 3f)), today).first!!.second)
    /** Without a difference in temperature the rain says what it is compared to. 2015 raises the normal by 42 x 0.08 / 30 = 0.11 inch. */
    @Test fun theYearsStandOnTheFirstDifference() { val (t, r) = weekLines(run(rain = mapOf(2026 to 0.05f, 2015 to 0.08f)), today); assertEquals("Normal temperature", t!!.first); assertEquals("+2.0 in compared to 1991\u20132020" to "wettest since 2015", r) }
    @Test fun thePageSaysItInASentence() { val r = run(mapOf(2026 to 3f, 2015 to 4f)); assertEquals("Warmest for the date since 2015", sinceText(Rarity.since(r, r.temp)!!, "cool", "warm", LIKE_TEMP)) }
}
