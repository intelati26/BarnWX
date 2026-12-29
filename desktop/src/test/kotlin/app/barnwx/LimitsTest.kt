package app.barnwx

import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.*

/** The lines across the graphs where somebody official says that something begins. The numbers are theirs, not the app's. */
class LimitsTest {
    private val all = panels(Field.entries.toSet()).associateBy { it.id }
    /** The lines on the graph [id] when its readings go from [lo] to [hi], as its legend names them. */
    private fun lines(id: String, lo: Float, hi: Float) = all.getValue(id).let { p -> p.reached(scaleFor(p, listOf(floatArrayOf(lo, hi)))).map { p.name(it) } }

    /** EPA's table of May 2024: moderate from 9.1, sensitive groups from 35.5, unhealthy from 55.5, very unhealthy from 125.5. */
    @Test fun smokeReachesEveryStep() { for (id in listOf("pm25", "pm25in")) assertEquals(listOf("Moderate over 9", "Sensitive over 35.4", "Unhealthy over 55.4", "Very bad over 125.4"), lines(id, 2f, 200f)) }
    @Test fun coarseDustHasItsOwnSteps() = assertEquals(listOf("Moderate over 54", "Sensitive over 154", "Unhealthy over 254", "Very bad over 354"), lines("pm10", 5f, 400f))
    @Test fun onlyTheStepsInReachAreDrawn() { assertEquals(listOf("Moderate over 9"), lines("pm25", 1f, 21f)); assertEquals(listOf("Moderate over 9", "Sensitive over 35.4"), lines("pm25", 1f, 40f)) }
    /** Clean air shows how far it is from the first step. */
    @Test fun cleanAirStillShowsTheFirst() = assertEquals(listOf("Moderate over 9"), lines("pm25", 0f, 3f))
    @Test fun theLinesDoNotStretchTheGraph() { val p = all.getValue("pm25"); assertTrue(scaleFor(p, listOf(floatArrayOf(1f, 21f))).hi < 30f) }

    @Test fun ultravioletHasFourSteps() = assertEquals(listOf("Moderate from 3", "High from 6", "Very high from 8", "Extreme from 11"), lines("uv", 0f, 12f))
    @Test fun freezingIsOnlyThereWhenItIsNear() { for (id in listOf("temp", "t1", "st1", "tin")) { assertEquals(listOf("Freezing at 32"), lines(id, 25f, 41f), id); assertEquals(emptyList(), lines(id, 55f, 80f), id) } }
    /** 50 knots are 58 mph. */
    @Test fun aSevereGust() { assertEquals(listOf("Severe from 58"), lines("wind", 0f, 63f)); assertEquals(emptyList(), lines("wind", 0f, 30f)) }
    @Test fun lightningWithinReach() = assertEquals(listOf("Can strike here within 10"), lines("near", 4f, 20f))
    /** Damp air matters indoors; outdoors 60% is an ordinary day. */
    @Test fun dampnessIsForIndoors() { assertEquals(listOf("Mold risk over 60"), lines("rhin", 40f, 50f)); assertEquals(emptyList(), lines("rh", 40f, 90f)); assertEquals(emptyList(), lines("rh1", 40f, 90f)) }

    /** The number is in the unit shown, like the scale beside it. */
    @Test fun inOtherUnits() { val db = Files.createTempDirectory("barnwx").toFile().let { dir -> Store.open(object : Place { override val db = File(dir, "u.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }) }
        fun use(g: Units.Group, key: String) = g.set(db, g.all.first { it.key == key })
        try { use(Units.temp, "c"); use(Units.wind, "kn"); use(Units.far, "km")
            val p = panels(Field.entries.toSet()).associateBy { it.id }; fun name(id: String) = p.getValue(id).let { it.name(it.limits.first()) }
            assertEquals("Freezing at 0", name("temp")); assertEquals("Severe from 50", name("wind")); assertEquals("Can strike here within 16", name("near")) }
        finally { use(Units.temp, "f"); use(Units.wind, "mph"); use(Units.far, "mi") } }
}
