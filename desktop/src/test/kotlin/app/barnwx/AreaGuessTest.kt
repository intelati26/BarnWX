package app.barnwx

import java.io.File
import java.sql.DriverManager
import kotlin.io.path.createTempDirectory
import kotlin.test.*

/** The area's line up to now: the last hour from reports, then as much change as the model expects. */
class AreaGuessTest {
    private val h = 1_790_000_000L / 3600 * 3600

    @Test fun theGuessFollowsOnFromTheLastHour() { val dir = createTempDirectory("area").toFile(); try {
        val place = object : Place { override val db = File(dir, "a.db"); override val scratch = File(dir, "a.seed"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:${f.path}")) }
        val d = Store.open(place); d.put("urma", "IGNORE", "t" to h - 3600, "temp" to 500, "dew" to 400); d.put("urma", "IGNORE", "t" to h, "temp" to 520, "dew" to 410); Settings.set(d, "urma_on", "yes"); Area.load(d)
        val at = longArrayOf(h - 1800, h, h + 1800, h + 3600, h + 5400, h + 7200, h + 7300)
        Area.carry(52f, listOf(h, h + 3600, h + 7200), listOf(60f, 63f, 61f))          // the model is 8 too warm: only its change counts
        assertEquals(h, Area.guessed); assertContentEquals(floatArrayOf(51f, 52f, 53.5f, 55f, 54f, 53f, Float.NaN), Area.line(at, on = true))
        assertTrue(Area.line(at).drop(2).all { it.isNaN() }); assertTrue(Area.line(at, dew = true, on = true).drop(2).all { it.isNaN() })
        panels(setOf(Field.TEMP)).first { it.id == "temp" }.series.last().let { assertEquals("Area", it.label); assertEquals(h, it.loose); assertTrue(it.extra) }
        d.put("urma", "IGNORE", "t" to h + 3600, "temp" to 540, "dew" to 410); Area.load(d)          // a newer hour came: the old guess is no longer used
        assertNull(Area.guessed); assertTrue(Area.line(at, on = true).drop(4).all { it.isNaN() }); assertEquals(54f, Area.line(at, on = true)[3])
        Area.turn(d, false); assertNull(Area.guess) } finally { dir.deleteRecursively() } }

    @Test fun squaresOfTheTwoMapsMatch() {
        for ((urma, hrrr) in listOf((834 to 1163) to (578 to 868), (1081 to 659) to (378 to 449), (598 to 1345) to (772 to 1011), (1427 to 1871) to (109 to 1487))) assertEquals(hrrr, Noaa.hrrr(urma.first, urma.second))
        assertNull(Noaa.hrrr(0, 0)) }
}
