package app.barnwx

import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.*

/** The thermometer in the indoor air sensor has a card of its own: it can hang in another room than the indoor one. */
class AirRoomTest {
    private fun place() = Files.createTempDirectory("barnwx").toFile().let { dir -> object : Place { override val db = File(dir, "m.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) } }
    private val all = mapOf(Field.PM25IN to 6f, Field.AQIN to 25f, Field.CO2 to 700f, Field.TAIR to 69.4f, Field.RHAIR to 41f, Field.TIN to 72f, Field.RHIN to 38f)
    private fun readings(v: Map<Field, Float>) = Readings(0, 600, longArrayOf(0, 300), Array(Field.entries.size) { f -> FloatArray(2) { v[Field.entries[f]] ?: Float.NaN } })
    private fun cards(v: Map<Field, Float>) = tiles(readings(v), v.keys)
    @Test fun itStandsBesideTheRoomAndTheAir() {
        val c = cards(all).associateBy { it.key }; assertEquals(setOf("in", "airin", "co2", "tair"), c.keys)
        assertEquals("Air sensor", c.getValue("tair").name); assertEquals(Show.TEMP(69.4f), c.getValue("tair").value); assertEquals("41% humidity", c.getValue("tair").note); assertTrue(Places.tile("tair"))
    }
    @Test fun withoutItThereIsNoCard() = assertTrue(cards(all - Field.TAIR - Field.RHAIR).none { it.key == "tair" })
    @Test fun aloneItIsOneCard() = assertEquals(listOf("tair"), cards(mapOf(Field.TAIR to 69.4f, Field.RHAIR to 41f)).map { it.key })
    @Test fun itsGraphsOpenFromIt() = assertEquals(setOf("tair", "rhair"), panels(all.keys).filter { "tair" in it.tiles }.map { it.id }.toSet())
    @Test fun aColdRoomIsSaid() = assertEquals("Cold", condition("tair", readings(mapOf(Field.TAIR to 38f)), 400)?.word)
    @Test fun itCanBeNamed() {
        val db = Db(place()).sql
        try {
            assertTrue("tair" in Names.ids(all.keys)); assertFalse("tair" in Names.ids(setOf(Field.TIN)))
            Names.set(db, "tair", "Thermostat"); Names.load(db)
            assertEquals("Thermostat", cards(all).single { it.key == "tair" }.name); assertEquals("Thermostat temperature", panels(all.keys).single { it.id == "tair" }.title)
        } finally { Names.set(db, "tair", "") }
        assertEquals("Air sensor", Names.air)
    }
}
