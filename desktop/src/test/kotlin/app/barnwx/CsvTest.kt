package app.barnwx

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.time.LocalDate
import kotlin.math.*
import kotlin.random.Random
import kotlin.test.*

/** The CSV files, from forty made-up days ending 9 March 2026, the day after the clocks went forward. */
class CsvTest {
    private companion object {
        val start = LocalDate.of(2026, 1, 29).atStartOfDay(zone).toEpochSecond(); val end = LocalDate.of(2026, 3, 10).atStartOfDay(zone).toEpochSecond()
        val db: Db by lazy { val dir = Files.createTempDirectory("barnwx").toFile(); val p = object : Place { override val db = File(dir, "c.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) }
            val sql = Store.open(p); val r = Random(4); sql.let { d -> var rain = 0L; var day = 0
                Store.add(d, (start until end step 300).map { t -> val at = java.time.Instant.ofEpochSecond(t).atZone(zone); if (at.dayOfYear != day) { day = at.dayOfYear; rain = 0 }; if (at.minute > 5 && r.nextInt(50) == 0) rain += r.nextLong(1, 9)
                    t to arrayOfNulls<Long>(Field.entries.size).also { v -> v[Field.TEMP.ordinal] = r.nextLong(-200, 900); if (r.nextInt(9) > 0) v[Field.RH.ordinal] = r.nextLong(20, 100); v[Field.PRES.ordinal] = r.nextLong(9900, 10300); v[Field.GUST.ordinal] = r.nextLong(300); v[Field.RDAY.ordinal] = rain; v[Field.RLAST.ordinal] = start
                        if (t < start + 86400) v[Field.CO2.ordinal] = 600 } }) }
            sql.close(); Db(p) }          // not Db.shared: that is one for all tests
        /** The file as a spreadsheet reads it: every line's cells. */
        fun cells(b: ByteArray): List<List<String>> { val s = b.decodeToString(); assertEquals('\uFEFF', s[0]); assertTrue(s.endsWith("\r\n")); val out = ArrayList<List<String>>(); var row = ArrayList<String>(); val c = StringBuilder(); var q = false; var i = 1
            while (i < s.length) { val x = s[i]; if (q) { if (x == '"') { if (s.getOrNull(i + 1) == '"') { c.append('"'); i++ } else q = false } else c.append(x) } else when (x) { '"' -> q = true; ',' -> { row += c.toString(); c.setLength(0) }; '\r' -> {}; '\n' -> { row += c.toString(); c.setLength(0); out += row; row = ArrayList() }; else -> c.append(x) }; i++ }
            return out }
        fun made(l: Csv.Lines, s: Times.Since = Times.Since.ALL): List<List<String>> { val o = ByteArrayOutputStream(); val n = Csv.write(db, l, s, o); val all = cells(o.toByteArray()); assertEquals(n, all.size - 1); assertEquals(n, Csv.check(ByteArrayInputStream(o.toByteArray()))); assertTrue(all.all { it.size == all[0].size }, "every line has every column"); return all }
        fun List<List<String>>.col(name: String) = this[0].indexOf(name).let { i -> assertTrue(i >= 0, "$name in ${this[0]}"); drop(1).map { it[i] } }
    }
    private fun unit(g: Units.Group, key: String, block: () -> Unit) { val had = g.now; g.set(db.sql, g.all.first { it.key == key }); try { block() } finally { g.set(db.sql, had) } }

    @Test fun everyReadingIsThereAsItIsStored() { val f = made(Csv.Lines.ALL); assertEquals(db.count().toInt(), f.size - 1); val t = f.col("Temperature (F)"); val h = f.col("Humidity (%)"); val r = f.col("Rain today (in)"); var i = 0
        db.sql.query("SELECT temp, rh, rday FROM obs ORDER BY t") { c -> while (c.next()) { assertEquals(c.getLong(0), (t[i].toBigDecimal() * 10.toBigDecimal()).toLong()); assertEquals(if (c.isNull(1)) "" else "${c.getLong(1)}", h[i]); assertEquals(c.getLong(2), (r[i].toBigDecimal() * 100.toBigDecimal()).toLong()); i++ } } }
    @Test fun timesAreLocalAndUtc() { val f = made(Csv.Lines.ALL); assertEquals("2026-01-29 00:00:00", f.col("Local time")[0]); assertEquals("2026-01-29 06:00:00", f.col("UTC time")[0]); assertEquals("2026-01-29 00:00:00", f.col("Last rain")[0])
        val i = f.col("UTC time").indexOf("2026-03-08 08:00:00"); assertEquals(listOf("2026-03-08 01:55:00", "2026-03-08 03:00:00"), f.col("Local time").subList(i - 1, i + 1)) }
    @Test fun aSensorThatWasSilentTheWholeTimeHasNoColumn() { assertTrue("Indoor CO2 (ppm)" in made(Csv.Lines.ALL)[0]); assertTrue(made(Csv.Lines.ALL, Times.Since.WEEK)[0].none { "CO" in it || "Dew" in it }) }
    @Test fun theTimeAskedForIsWholeDays() { val f = made(Csv.Lines.ALL, Times.Since.WEEK).col("Local time"); assertEquals("2026-03-03 00:00:00", f.first()); assertEquals("2026-03-09 23:55:00", f.last()); assertEquals((3..9).map { "2026-03-0$it" }, made(Csv.Lines.DAY, Times.Since.WEEK).col("Day")) }
    @Test fun eachDayIsAsTheAppHasIt() { val f = made(Csv.Lines.DAY); val d = db.days().asReversed(); assertEquals(d.map { "${it.date}" }, f.col("Day")); assertEquals(d.map { "${it.n}" }, f.col("Readings")); assertEquals("276", f.col("Readings")[38])
        assertEquals(d.map { num(it.tmin, 1) }, f.col("Temperature, low (F)")); assertEquals(d.map { num(it.tmax, 1) }, f.col("Temperature, high (F)")); assertEquals(d.map { num(it.rain, 2) }, f.col("Rain, total (in)")) }
    @Test fun aShortTimeGivesTheSameDays() { val all = made(Csv.Lines.DAY); val w = made(Csv.Lines.DAY, Times.Since.WEEK); for (n in w[0]) assertEquals(all.col(n).takeLast(7), w.col(n), n) }
    @Test fun monthsAreWholeAndAddUp() { val m = made(Csv.Lines.MONTH, Times.Since.MONTH); assertEquals(listOf("2026-02", "2026-03"), m.col("Month")); assertEquals(listOf("28", "9"), m.col("Days with readings")); val d = made(Csv.Lines.DAY)
        fun feb(n: String) = d.col(n).filterIndexed { i, _ -> d[i + 1][0].startsWith("2026-02") }.map { it.toDouble() }
        assertEquals(feb("Rain, total (in)").sum(), m.col("Rain, total (in)")[0].toDouble(), 0.001); assertEquals(feb("Temperature, low (F)").min(), m.col("Temperature, low (F)")[0].toDouble()); assertEquals(listOf("2026"), made(Csv.Lines.YEAR, Times.Since.WEEK).col("Year")) }
    @Test fun otherUnitsLeadBackToTheReading() { val f = made(Csv.Lines.ALL); val t = f.col("Temperature (F)"); val p = f.col("Pressure, sea level (hPa)")
        unit(Units.temp, "c") { made(Csv.Lines.ALL).col("Temperature (C)").forEachIndexed { i, x -> assertEquals(t[i], num((x.toDouble() * 1.8 + 32).toFloat(), 1)) }; assertTrue(made(Csv.Lines.DAY)[0].any { it == "Temperature, high (C)" }) }
        unit(Units.press, "inhg") { made(Csv.Lines.ALL).col("Pressure, sea level (inHg)").forEachIndexed { i, x -> assertEquals(p[i].toDouble(), round(x.toDouble() * 338.639) / 10, 1e-9) } }
        unit(Units.temp, "c") { assertEquals("0.00", Csv.value(320, Field.TEMP, Show.TEMP)); assertEquals("-40.00", Csv.value(-400, Field.TEMP, Show.TEMP)) }; unit(Units.rain, "mm") { assertEquals("2.540", Csv.value(10, Field.RDAY, Show.RAIN)) }
        assertEquals("-0.5", Csv.value(-5, Field.TEMP, Show.TEMP)); assertEquals("1013.2", Csv.value(10132, Field.PRES, Show.PRESS)) }
    /** Google Sheets took "(\u00B0F)" apart. Only names the user gave may hold such signs. */
    @Test fun theAppsOwnNamesArePlain() { for (u in listOf("f", "c")) unit(Units.temp, u) { Field.entries.forEach { f -> assertTrue("${Csv.head(f)}".all { it in ' '..'~' }, "${Csv.head(f)}") }; for (l in Csv.Lines.entries) made(l)[0].forEach { n -> assertTrue(n.all { it in ' '..'~' }, n) } }
        assertEquals("Wind direction (deg)", "${Csv.head(Field.DIR)}"); assertEquals("Outdoor PM2.5 (ug/m3)", "${Csv.head(Field.PM25)}"); assertEquals("Solar radiation (W/m2)", "${Csv.head(Field.SOLAR)}") }
    @Test fun everyFieldHasItsOwnName() { val h = Field.entries.map { Csv.head(it) }; assertEquals(h.size, h.map { it.toString() }.toSet().size); Field.entries.forEachIndexed { i, f -> assertNotEquals(f.ambient, h[i].name) } }
    @Test fun aNameWithACommaStaysOneCell() { assertEquals("\"Shed, \"\"old\"\"\"", Csv.cell("Shed, \"old\"")); assertEquals("Shed", Csv.cell("Shed")); val s = Csv.cell("a\nb"); assertFalse('\n' in s) }
}
