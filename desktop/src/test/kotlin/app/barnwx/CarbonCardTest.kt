package app.barnwx

import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.*

/** Carbon dioxide has a card of its own, so the indoor air card can say its particles. */
class CarbonCardTest {
    private fun place() = Files.createTempDirectory("barnwx").toFile().let { dir -> object : Place { override val db = File(dir, "m.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) } }
    private fun readings(v: Map<Field, Float>) = Readings(0, 600, longArrayOf(0, 300), Array(Field.entries.size) { f -> FloatArray(2) { v[Field.entries[f]] ?: Float.NaN } })
    private fun cards(vararg v: Pair<Field, Float>) = tiles(readings(v.toMap()), v.toMap().keys).associateBy { it.key }
    private fun word(key: String, f: Field, v: Float) = condition(key, readings(mapOf(f to v)), 400)?.word
    @Test fun besideTheAir() {
        val c = cards(Field.PM25IN to 6.2f, Field.AQIN to 34f, Field.CO2 to 839f, Field.CO2IND to 745f); assertEquals(setOf("airin", "co2"), c.keys)
        assertEquals("839", c.getValue("co2").value); assertEquals("mean 745", c.getValue("co2").note); assertEquals("AQI 34", c.getValue("airin").value); assertEquals("PM2.5 6.2", c.getValue("airin").note); assertTrue(Places.tile("co2"))
    }
    @Test fun withoutTheMeanItNamesTheUnit() = assertEquals("ppm", cards(Field.CO2 to 839f).getValue("co2").note)
    @Test fun aMeterHasItsOwn() { val c = cards(Field.PM25 to 9f, Field.CO2X to 600f); assertEquals(setOf("air", "co2x"), c.keys); assertEquals("600", c.getValue("co2x").value) }
    @Test fun theirGraphsOpenFromThem() { val all = panels(setOf(Field.CO2, Field.CO2X, Field.PM25IN)); for (k in listOf("co2", "co2x")) assertEquals(listOf(k), all.filter { k in it.tiles }.map { it.id }) }
    @Test fun aStuffyRoomIsSaid() { assertNull(word("co2", Field.CO2, 1000f)); assertEquals("Caution", word("co2", Field.CO2, 1001f)); assertEquals("High", word("co2", Field.CO2, 2001f)); assertEquals("Very high", word("co2", Field.CO2, 5001f)) }
    @Test fun theMeterIsJudgedOnlyIndoors() { val db = Db(place()).sql; try { Places.set(db, Places.METER, false); assertNull(word("co2x", Field.CO2X, 1300f)); Places.set(db, Places.METER, true); assertEquals("Caution", word("co2x", Field.CO2X, 1300f)) } finally { Places.set(db, Places.METER, false) } }
}
