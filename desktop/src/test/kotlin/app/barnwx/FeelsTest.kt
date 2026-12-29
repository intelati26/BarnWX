package app.barnwx

import kotlin.test.*

/** The graph of what it feels like. The expected values are read off the National Weather Service's wind chill chart and its heat index table. */
class FeelsTest {
    private val panel = panels(setOf(Field.TEMP, Field.RH, Field.WIND)).first { it.id == "feels" }
    private fun lines(lo: Float, hi: Float) = panel.reached(scaleFor(panel, listOf(floatArrayOf(lo, hi)))).map { panel.name(it) }
    /** Readings five minutes apart, each a temperature and a wind. */
    private fun day(vararg v: Pair<Float, Float>) = Readings(0, v.size * 300L, LongArray(v.size) { it * 300L }, Array(Field.entries.size) { f -> FloatArray(v.size) { when (Field.entries[f]) { Field.TEMP -> v[it].first; Field.WIND -> v[it].second; Field.RH -> 50f; else -> Float.NaN } } })

    @Test fun summerHasTheHeatSteps() = assertEquals(listOf("Caution from 80", "Extreme caution from 90", "Danger from 103"), lines(72f, 108f))
    @Test fun extremeDanger() = assertEquals("Extreme danger from 125", lines(80f, 130f).last())
    @Test fun winterHasOneLine() = assertEquals(1, lines(-40f, 10f).size)
    @Test fun theWinterLineIsAtNineteenBelow() { val l = panel.limits.first(); assertEquals(-19f, l.at); assertTrue(l.name.startsWith("Frostbite in 30 min")) }
    @Test fun ordinaryDaysHaveNone() = assertEquals(emptyList(), lines(52f, 74f))
    /** The chart's own example: 0 degrees with 15 mph is a wind chill of -19, and skin freezes in 30 minutes. */
    @Test fun theChartsExample() { assertEquals(-19f, feelsLike(0f, 50f, 15f), 0.5f); assertEquals(30, frostbite(0f, 15f)); assertNull(frostbite(5f, 15f)) }
    /** -30 with 5 mph and -10 with 45 mph feel almost the same (-46 and -44), but the wind freezes skin sooner. */
    @Test fun windCountsBesideTheWindChill() { assertEquals(-46f, feelsLike(-30f, 50f, 5f), 0.6f); assertEquals(-44f, feelsLike(-10f, 50f, 45f), 0.6f); assertEquals(30, frostbite(-30f, 5f)); assertEquals(10, frostbite(-10f, 45f)) }
    @Test fun everyZoneOfTheChart() { assertEquals(listOf(null, 30, 10, 5), listOf(10f, 5f, -10f, -25f).map { frostbite(it, 30f) }); assertEquals(listOf(null, 30, 10, 5), listOf(15f, 10f, 0f, -10f).map { frostbite(it, 60f) }); assertEquals(10, frostbite(-45f, 5f)) }
    @Test fun noWindNoAnswer() { assertNull(frostbite(-30f, 0f)); assertNull(frostbite(-30f, Float.NaN)); assertNull(frostbite(Float.NaN, 20f)); assertEquals(5, frostbite(-10f, 90f)) }
    /** The graph names the worst of what it shows, and says nothing in mild weather. */
    @Test fun theNoteIsTheWorst() { assertEquals("skin can freeze in 10 min", panel.note(day(20f to 30f, 20f to 30f, -10f to 30f, 5f to 30f))); assertNull(panel.note(day(40f to 30f, 41f to 20f))) }
}
