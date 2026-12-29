package app.barnwx

import kotlin.test.*

/** What the notification with the current weather says. */
class NowNoteTest {
    private val t = 1_798_000_200L
    private fun of(vararg v: Pair<Field, Float>) = v.toMap().let { m -> Readings(t - 600, t + 1, longArrayOf(t - 300, t), Array(Field.entries.size) { f -> FloatArray(2) { m[Field.entries[f]] ?: Float.NaN } }) }

    @Test fun aWindyColdDay() { val w = NowNote.words(of(Field.TEMP to 20f, Field.RH to 60f, Field.WIND to 15f, Field.GUST to 24f), 0.12f, t + 60)!!; assertEquals("20.0\u00B0, feels like 6\u00B0", w.title); assertEquals("Humidity 60% \u00B7 wind 15 mph, gust 24 mph \u00B7 rain 0.12 in", w.text); assertEquals("20\u00B0", w.short) }
    @Test fun aCalmMildDaySaysLess() { val w = NowNote.words(of(Field.TEMP to 60f, Field.RH to 50f, Field.WIND to 0f, Field.GUST to 0f), 0f, t)!!; assertFalse("rain" in w.text); assertFalse("gust" in w.text) }
    /** An old reading must not pass for the current weather, least of all in the status bar. */
    @Test fun anOldReadingIsCalledOld() { val w = NowNote.words(of(Field.TEMP to 60f), 0f, t + 2701)!!; assertTrue(w.title.startsWith("No reading since"), w.title); assertEquals("It was 60.0\u00B0 then", w.text); assertEquals("?", w.short); assertEquals("60\u00B0", NowNote.words(of(Field.TEMP to 60f), 0f, t + 2700)!!.short) }
    @Test fun aStationWithoutAThermometer() { val w = NowNote.words(of(Field.WIND to 5f), Float.NaN, t)!!; assertEquals("Wind 5 mph", w.text); assertEquals("-", w.short) }
    @Test fun noReading() = assertNull(NowNote.words(Readings(0, 1, LongArray(0), Array(Field.entries.size) { FloatArray(0) }), 0f, t))
}
