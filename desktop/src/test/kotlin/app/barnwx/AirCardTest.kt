package app.barnwx

import kotlin.test.*

/** The front page's air card: the index is the station's own, so the reading it stands for is beside it. */
class AirCardTest {
    private fun card(vararg v: Pair<Field, Float>) = tiles(Readings(0, 600, longArrayOf(0, 300), Array(Field.entries.size) { f -> FloatArray(2) { v.firstOrNull { it.first.ordinal == f }?.second ?: Float.NaN } }), setOf(Field.PM25, Field.AQI) + v.map { it.first }).single { it.key == "air" }
    @Test fun theReadingIsBesideTheIndex() { val c = card(Field.PM25 to 13.4f, Field.AQI to 57f); assertEquals("AQI 57", c.value); assertEquals("PM2.5 13.4", c.note) }
    @Test fun withoutTheIndexTheReadingIsSaidOnce() { val c = card(Field.PM25 to 13.4f); assertEquals("13", c.value); assertEquals("PM2.5", c.note) }
    @Test fun withoutReadingsNothingIsClaimed() { val c = card(); assertEquals("-", c.value); assertEquals("PM2.5", c.note) }
}
