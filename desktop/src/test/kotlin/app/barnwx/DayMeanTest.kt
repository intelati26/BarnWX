package app.barnwx

import kotlin.test.*

/** The rolling mean of 24 hours on the air graphs: what EPA's steps are for, so it is drawn against them. */
class DayMeanTest {
    private fun line(seen: Set<Field>, id: String) = panels(seen).single { it.id == id }.series.singleOrNull { it.label == "24 h mean" }
    @Test fun eachAirGraphHasItsOwn() { for ((id, f) in listOf("pm25" to Field.PM25D, "pm25in" to Field.PM25IND, "pm10" to Field.PM10IND, "co2" to Field.CO2IND)) assertEquals(f, line(Field.entries.toSet(), id)?.need, id) }
    @Test fun theMonitorAloneHasItsOwn() = assertEquals(Field.PM25ID, line(setOf(Field.PM25I, Field.PM25ID), "pm25in")?.need)
    @Test fun notWhereItIsNotSent() = assertNull(line(setOf(Field.PM25, Field.AQI), "pm25"))
    @Test fun itIsTheValueThatWasSent() {
        val r = Readings(0, 600, longArrayOf(0, 300), Array(Field.entries.size) { f -> if (f == Field.PM25D.ordinal) floatArrayOf(12.5f, 13.1f) else floatArrayOf(20f, 27f) })
        assertContentEquals(floatArrayOf(12.5f, 13.1f), line(Field.entries.toSet(), "pm25")!!.get(r))
    }
}
