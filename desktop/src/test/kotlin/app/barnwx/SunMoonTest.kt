package app.barnwx

import java.time.*
import kotlin.math.abs
import kotlin.test.*

/** Against the times of the US Naval Observatory (aa.usno.navy.mil). */
class SunMoonTest {
    private fun sky(y: Int, m: Int, d: Int, lat: Double, lon: Double, off: Int) = SunMoon(LocalDate.of(y, m, d), lat, lon, ZoneOffset.ofHours(off)) to ZoneOffset.ofHours(off)
    private fun near(want: String?, t: Long?, z: ZoneOffset, most: Int) { if (want == null) return assertNull(t); val got = Instant.ofEpochSecond(t!!).atZone(z).toLocalTime(); val off = abs(got.toSecondOfDay() - LocalTime.parse(want).toSecondOfDay()) / 60.0; assertTrue(off <= most, "$want is $got") }
    private fun day(s: Pair<SunMoon, ZoneOffset>, rise: String?, set: String?, up: String?, down: String?) { val (k, z) = s; near(rise, k.sunrise, z, 2); near(set, k.sunset, z, 2); near(up, k.moonrise, z, 5); near(down, k.moonset, z, 5) }

    @Test fun summer() = day(sky(2026, 6, 21, 39.10, -94.58, -6), "04:53", "19:48", "12:15", null)
    @Test fun winter() = day(sky(2026, 12, 28, 39.10, -94.58, -6), "07:37", "17:03", "22:51", "10:55")
    @Test fun spring() = day(sky(2026, 3, 10, 47.61, -122.33, -8), "06:32", "18:08", "01:39", "09:18")
    @Test fun midnightSun() { val s = sky(2026, 6, 21, 71.29, -156.79, -9); assertNull(s.first.sunrise); assertNull(s.first.sunset); assertTrue(s.first.up); assertEquals(86400, s.first.light); near("14:00", s.first.moonrise, s.second, 12) }
    @Test fun polarNight() { val s = sky(2026, 12, 21, 71.29, -156.79, -9).first; assertNull(s.sunrise); assertFalse(s.up); assertEquals(0, s.light) }

    private fun at(s: String) = Instant.parse(s).epochSecond
    @Test fun phases() { val t = at("2026-12-28T00:00:00Z")
        for ((deg, want) in listOf(270.0 to "2026-12-30T18:59:00Z", 0.0 to "2027-01-07T20:24:00Z", 90.0 to "2027-01-15T20:34:00Z", 180.0 to "2027-01-22T12:17:00Z")) assertTrue(abs(Moon.next(t, deg) - at(want)) < 3600, want) }
    @Test fun names() { fun name(d: Int) = at("2026-12-%02dT06:00:00Z".format(d)).let { Moon.name(it, it + 86400) }
        assertEquals("Waning gibbous", name(28)); assertEquals("Last quarter", name(30)); assertEquals("Waning crescent", name(31)); assertEquals(0.72, Moon.lit(at("2026-12-28T18:00:00Z")), 0.03) }
    /** The Naval Observatory's dates for January 2027, and a month with two full moons (31 May 2026, by the same formulas as the rest). */
    @Test fun aMonthsMoons() { assertEquals(listOf(7 to "New moon", 15 to "First quarter", 22 to "Full moon", 29 to "Last quarter"), phases(YearMonth.of(2027, 1), ZoneOffset.UTC).map { it.first.dayOfMonth to it.second })
        assertEquals(2, phases(YearMonth.of(2026, 5), ZoneOffset.UTC).count { it.second == "Full moon" }) }
    @Test fun nightsFillWhatTheDayLeaves() { for (lat in listOf(39.1, 71.29, -33.9)) for (m in 1..12) { val s = SunMoon(LocalDate.of(2026, m, 10), lat, -100.0, ZoneOffset.ofHours(-7)); assertEquals(86400L, s.light + s.nights.sumOf { it.second - it.first }) } }
    @Test fun theNextIsAlwaysLater() { var t = at("2026-01-01T00:00:00Z"); repeat(60) { val n = Moon.next(t, 180.0); assertTrue(n > t && n - t < 30.5 * 86400); t = if (it % 2 == 0) n else n + 1 } }
}
