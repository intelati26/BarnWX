package app.barnwx

import kotlin.test.*

/** The indoor air graphs say as much as the outdoor one: the same lines, the air quality index and the mean of 24 hours. */
class IndoorAirTest {
    private val all = panels(Field.entries.toSet()).associateBy { it.id }
    private fun note(id: String, vararg v: Pair<Field, Float>) = all.getValue(id).let { p -> val m = v.toMap(); p.note(Readings(0, 600, longArrayOf(0, 300), Array(Field.entries.size) { f -> FloatArray(2) { m[Field.entries[f]] ?: Float.NaN } })) }

    @Test fun theSameLinesAsOutdoors() = assertEquals(all.getValue("pm25").let { p -> p.limits.map { p.name(it) } }, all.getValue("pm25in").let { p -> p.limits.map { p.name(it) } })
    @Test fun theSameNoteAsOutdoors() { val said = "AQI 42, 24 h mean 8.5"; assertEquals(said, note("pm25", Field.AQI to 42f, Field.PM25D to 8.5f)); assertEquals(said, note("pm25in", Field.AQIN to 42f, Field.PM25IND to 8.5f)) }
    /** The separate indoor monitor speaks where there is no combined sensor. */
    @Test fun theMonitorAlone() = assertEquals("AQI 30, 24 h mean 7.1", note("pm25in", Field.AQII to 30f, Field.PM25ID to 7.1f))
    @Test fun coarseDust() = assertEquals("AQI 12, 24 h mean 13.4", note("pm10", Field.AQI10 to 12f, Field.PM10IND to 13.4f))
    /** Carbon dioxide has no index; its limit of 1000 ppm is for this mean. */
    @Test fun carbonDioxide() = assertEquals("24 h mean 1040", note("co2", Field.CO2IND to 1040f)?.replace(",", ""))
    @Test fun onlyWhatThereIs() { assertEquals("AQI 42", note("pm25in", Field.AQIN to 42f)); for (id in listOf("pm25", "pm25in", "pm10", "co2")) assertNull(note(id)) }
}
