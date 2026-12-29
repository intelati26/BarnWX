package app.barnwx

import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.*

/** The lines across the graphs of carbon dioxide: 1000 ppm (Health Canada, German Environment Agency), 2000 (the latter) and 5000 (US workplaces). */
class CarbonTest {
    private val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "u.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
    private fun lines(id: String, lo: Float, hi: Float) = panels(Field.entries.toSet()).first { it.id == id }.let { p -> p.reached(scaleFor(p, listOf(floatArrayOf(lo, hi)))).map { p.name(it) } }

    @Test fun aStuffyRoom() { assertEquals(listOf("Caution over 1000"), lines("co2", 500f, 1300f)); assertEquals(listOf("Caution over 1000", "Unacceptable over 2000", "Workplace limit 5000"), lines("co2", 500f, 5600f)) }
    @Test fun aFreshRoomHasNoLine() = assertEquals(emptyList(), lines("co2", 420f, 800f))
    /** The meter counts as outdoors until the user says otherwise; the advice is for rooms. */
    @Test fun theMeterHasThemOnlyIndoors() { try { Places.set(db, Places.METER, false); assertEquals(emptyList(), lines("co2x", 500f, 1300f)); Places.set(db, Places.METER, true); assertEquals(listOf("Caution over 1000"), lines("co2x", 500f, 1300f)) } finally { Places.set(db, Places.METER, false) } }
}
