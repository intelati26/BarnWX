package app.barnwx

import kotlin.test.*

/** When what it feels like has a graph of its own. The heat index of 88 degrees at 50% is 91 and of 86 is 88, by the National Weather Service's table. */
class FeelsGraphTest {
    private fun day(vararg v: Pair<Float, Float>) = Readings(0, v.size * 300L, LongArray(v.size) { it * 300L }, Array(Field.entries.size) { f -> FloatArray(v.size) { when (Field.entries[f]) { Field.TEMP -> v[it].first; Field.WIND -> v[it].second; Field.RH -> 50f; else -> Float.NaN } } })
    private val all = panels(setOf(Field.TEMP, Field.RH, Field.WIND))
    private fun shown(r: Readings) = telling(all, r).any { it.id == "feels" }

    @Test fun notOnOrdinaryDays() { assertFalse(shown(day(55f to 4f, 70f to 2f))); assertFalse(shown(day(20f to 15f))); assertFalse(shown(day(86f to 5f))) }
    @Test fun inTheHeat() = assertTrue(shown(day(70f to 2f, 88f to 5f, 75f to 3f)))
    @Test fun inTheCold() { assertTrue(shown(day(5f to 15f, -2f to 15f))); assertTrue(shown(day(-20f to 0f))) }
    @Test fun missingReadingsAreNeither() = assertFalse(shown(day(Float.NaN to 5f, 60f to Float.NaN)))
    @Test fun onlyThatGraphIsLeftOut() { assertEquals(all.map { it.id } - "feels", telling(all, day(60f to 3f)).map { it.id }); assertTrue(all.any { p -> p.id == "temp" && p.series.any { it.label == "Feels like" } }) }
    @Test fun thePickerStillOffersIt() = assertTrue(offered(all, setOf(Field.TEMP)).any { it.id == "feels" })
}
