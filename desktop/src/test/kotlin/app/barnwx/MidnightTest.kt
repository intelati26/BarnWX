package app.barnwx

import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import kotlin.test.*

/** Rain and strikes belong to the day and the hour they fell in, though the station tells of them afterwards. Every expected value follows from the readings made up for it. */
class MidnightTest {
    private fun place() = Files.createTempDirectory("barnwx").toFile().let { dir -> object : Place { override val db = File(dir, "m.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) } }
    private val night = LocalDate.of(2026, 5, 11).atStartOfDay(zone).toEpochSecond()          // the midnight between two days
    private fun row(rain: Double, strikes: Int = 0, near: Double = 5.0) = arrayOfNulls<Long>(Field.entries.size).also { it[Field.TEMP.ordinal] = 700; it[Field.RDAY.ordinal] = Math.round(rain * 100); it[Field.LDAY.ordinal] = strikes.toLong(); it[Field.LDIST.ordinal] = Math.round(near * Field.LDIST.scale) }
    /** The days before and after [night], a reading every [step] seconds but none in [silent]; [rain] is the station's counter, by the seconds from [night]. */
    private fun two(step: Long, silent: LongRange = LongRange.EMPTY, rain: (Long) -> Double): Db = Db(place()).also { d -> Store.add(d.sql, (-86400L until 86400L step step).filter { it !in silent }.map { s -> night + s to row(rain(s)) }) }
    private fun Db.rain() = days().sortedBy { it.day }.map { Math.round(it.rain * 100) }
    private fun Db.all() = readings(night - 86400, night + 86400, "both days")
    private fun Db.total() = Math.round(all().rainTotal.last { !it.isNaN() } * 100)

    /** 0.50 in by 11:55 PM and 0.05 more by midnight, when the station still shows the old day's count. */
    private val late = { s: Long -> if (s < -3600) 0.0 else if (s < 0) 0.5 else if (s == 0L) 0.55 else 0.0 }
    @Test fun rainUpToMidnightIsTheOldDays() { assertEquals(listOf(55, 0), two(300, rain = late).rain()); assertEquals(listOf(55, 0), two(1800, rain = late).rain()) }
    @Test fun aCounterAlreadyAtZeroAtMidnightIsRight() { assertEquals(listOf(55, 0), two(300) { s -> if (s < -3600) 0.0 else if (s < 0) 0.55 else 0.0 }.rain()) }
    /** The old day's 0.30 in is still shown at midnight, and by the next reading the new day has 0.40: more, so nothing falls back. */
    @Test fun aNewDaysCountAboveTheOldOnesIsAllNew() { val c = { s: Long -> if (s < -7200) 0.0 else if (s <= 0) 0.3 else 0.4 }
        for (d in listOf(two(3600, rain = c), two(1800, rain = c), two(300, 1L..7199L, c), two(300, 0L..7199L, c))) { assertEquals(listOf(30, 40), d.rain()); assertEquals(70, d.total()) } }
    /** The new day's first 0.02 in are in at 0:05; after an outage it is 0.10, which is 0.08 more and not 0.10. */
    @Test fun aCountThatIsTheNewDaysIsNotTakenTwice() { val d = two(300, 301L..7199L) { s -> if (s <= 0) 0.0 else if (s <= 300) 0.02 else 0.1 }; assertEquals(listOf(0, 10), d.rain()); assertEquals(10, d.total()) }
    @Test fun theOldDayIsRedoneWhenItsLastReadingComes() { val d = Db(place()); for (s in -86400L..600L step 300) Store.add(d.sql, listOf(night + s to row(late(s)))); assertEquals(listOf(55, 0), d.rain()) }
    @Test fun strikesUpToMidnightAreTheOldDays() { val d = Db(place()); Store.add(d.sql, (-86400L until 86400L step 300).map { s -> night + s to row(0.0, if (s < -3600) 0 else if (s < 0) 3 else if (s == 0L) 4 else 0, if (s == 0L) 2.0 else 5.0) })
        val q = d.days().sortedBy { it.day }; assertEquals(listOf(4f, 0f), q.map { it.strikes }); assertEquals(2f, q[0].near); assertTrue(q[1].near.isNaN()) }

    @Test fun theCalendarsLastHourHasTheRainUpToMidnight() { val r = two(300, rain = late).all(); val a = dayRain(r, night - 86400, night); val b = dayRain(r, night, night + 86400)
        assertEquals(0.5f, a[22], 1e-4f, "read at 11 PM, so it fell before"); assertEquals(0.05f, a[23], 1e-4f); assertEquals(0.55f, a.sum(), 1e-4f); assertEquals(0f, b.sum(), 1e-4f) }
    /** Strikes from 3 to 5 PM only are in two hours of a long graph, not three. */
    @Test fun strikesOfALongGraphAreInTheirHour() { val d = Db(place()); val at = { s: Long -> ((s - 54000) / 300).coerceIn(0, 24).toInt() }; Store.add(d.sql, (0L until 86400L step 300).map { s -> night + s to row(0.0, at(s)) })
        val h = d.hourly(night, night + 86400); assertEquals(24, h.size); assertEquals(mapOf(15 to 12f, 16 to 12f), h.strikes.withIndex().filter { it.value > 0 }.associate { it.index to it.value }) }

    /** Steady rain from 3 to 5 hours after the start: two bars of the same height. */
    @Test fun thePicturesRainIsInItsHours() { val from = 1_797_724_800L; val t = LongArray(145) { from + it * 300L }; val at = LongArray(13) { from + it * 3600L }; fun flat(n: Int, v: Float) = FloatArray(n) { v }
        val s = Check(from, t.last(), ZoneId.of("America/Chicago"), t, flat(145, 38f), flat(145, 3f), FloatArray(145) { if (it in 37..60) 0.05f else 0f }, flat(145, Float.NaN), null, at, flat(13, 40f), flat(13, Float.NaN), null, LongArray(0), FloatArray(0), null).svg()
        val bars = Regex("""<rect x="[\d.]+" y="[\d.]+" width="[\d.]+" height="([\d.]+)" fill="crimson"""").findAll(s).map { it.groupValues[1].toFloat() }.filter { it != 8f }.toList(); assertEquals(2, bars.size, "$bars"); assertEquals(bars[0], bars[1], 0.11f) }

    /** An airport's report on the stroke of midnight carries the old day's last hour. */
    @Test fun anAirportsMidnightReportIsTheOldDays() { val z = ZoneId.of("UTC"); val d = 1_785_542_400L; fun line(t: Long, r: String) = "XYZ,${java.time.LocalDateTime.ofEpochSecond(t, 0, java.time.ZoneOffset.UTC).toString().replace('T', ' ').take(16)},50.00,$r"
        val r = Airport.parse(listOf("station,valid,tmpf,p01i,dwpf,relh,drct,sknt,gust,mslp,alti".split(',').take(4).joinToString(",") + ",dwpf,relh,drct,sknt,gust,mslp,alti", line(d - 3600, "0.10") + ",,,,,,,", line(d, "0.30") + ",,,,,,,", line(d + 3600, "0.20") + ",,,,,,,"), true, z)
        assertEquals(listOf(10L, 40L, 20L), r.map { it.second[Field.RDAY.ordinal] }) }

    /** Where clocks are half an hour off, an hour is the clock's too: 3 to 5 PM is two hours. */
    @Test fun hoursAreTheClocksWhereTheyAreHalfAnHourOff() { val was = TimeZone.getDefault(); try { for (id in listOf("America/St_Johns", "Asia/Kolkata", "Asia/Kathmandu")) { TimeZone.setDefault(TimeZone.getTimeZone(id)); val d = Db(place()); val start = LocalDate.of(2026, 7, 1).atStartOfDay(zone).toEpochSecond()
        Store.add(d.sql, (0L until 20 * 86400L step 300).map { s -> val h = s % 86400 / 3600.0; start + s to row(if (h < 15) 0.0 else if (h < 17) (h - 15) * 0.6 else 1.2).also { it[Field.TEMP.ordinal] = 500 + 10 * h.toLong() } })
        val w = Hours.wet(d.sql, emptyList()); assertEquals(480, w.all, id); assertEquals(40, w.wet, id); assertEquals(200f, w.day.sum(), 0.01f); assertEquals(200f, w.day[15] + w.day[16], 0.01f)
        val g = Hourly.of(d.sql, Air.TEMP).grid(Hourly.How.AVG)[6]; for (h in 0 until 24) assertEquals(50f + h, g[h], 0.01f, "$id $h")
        val h = d.hourly(start, start + 86400); assertEquals(24, h.size, id); assertEquals(List(24) { 50f + it }, h[Field.TEMP].toList(), id) } } finally { TimeZone.setDefault(was) } }
}
