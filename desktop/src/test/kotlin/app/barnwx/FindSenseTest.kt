package app.barnwx

import kotlin.test.*

/** The searchable list of readings, for alerts and for cards. */
class FindSenseTest {
    private val all = Sense.all(Field.entries.toSet()); private fun names(typed: String) = findSense(all, typed).map { it.name }
    @Test fun nothingTypedIsAll() { assertEquals(all, findSense(all, "")); assertEquals(all, findSense(all, "  ")) }
    @Test fun anyOrderAndCase() { assertEquals(names("24 indoor"), names("INDOOR 24")); assertTrue("Indoor PM2.5, 24 hours" in names("24 indoor")); assertTrue(names("24 indoor").all { "24" in it && "ndoor" in it }) }
    @Test fun carbonDioxideIsFoundByItsPlainName() = assertTrue("Indoor CO\u2082" in names("co2"))
    @Test fun anUnknownNameFindsNothing() = assertTrue(names("xyz").isEmpty())
    /** The mean drawn on an air graph is a reading of its own and leaves the other's name alone. */
    @Test fun theMeansKeepTheNamesApart() {
        val by = all.associate { it.key to it.name }; assertEquals("Fine particles, PM2.5", by["pm25"]); assertEquals("Indoor CO\u2082", by["co2"]); assertEquals("Indoor CO\u2082, 24 hours", by["co2ind"]); assertEquals("Outdoor PM2.5, 24 hours", by["pm25d"])
        assertEquals(all.size, all.map { it.name }.toSet().size)
    }
}
