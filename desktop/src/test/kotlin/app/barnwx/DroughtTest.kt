package app.barnwx

import java.io.*
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class DroughtTest {
    private val day = LocalDate.of(2026, 12, 22)
    private fun kmz(kml: String) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { it.putNextEntry(ZipEntry("doc.kml")); it.write(kml.toByteArray()) } }.toByteArray()
    private fun ring(a: Int, b: Int) = "<coordinates>-$b,$a,0 -$a,$a,0 -$a,$b,0 -$b,$b,0 -$b,$a,0</coordinates>"
    private val map = "<kml><Document><Placemark><name>0</name><Polygon><outerBoundaryIs><LinearRing>${ring(30, 50)}</LinearRing></outerBoundaryIs><innerBoundaryIs><LinearRing>${ring(35, 45)}</LinearRing></innerBoundaryIs></Polygon></Placemark>" +
        "<Placemark><name>2</name><Polygon><outerBoundaryIs><LinearRing>${ring(35, 45)}</LinearRing></outerBoundaryIs></Polygon></Placemark></Document></kml>"

    @Test fun aMapIsReadAndKept() { val shapes = Usdm.kmz(ByteArrayInputStream(kmz(map))); assertEquals(listOf(1, 0, 1, 0, 0), shapes.map { it.size }); assertEquals(2, shapes[0][0].size)
        val b = Usdm.encode(day, shapes); val (d, back) = Usdm.decode(Usdm.unpack(Usdm.pack(b))); assertEquals(day, d); assertContentEquals(b, Usdm.encode(d, back)); assertEquals(shapes.map { c -> c.map { p -> p.map { it.p.toList() } } }, back.map { c -> c.map { p -> p.map { it.p.toList() } } }) }
    @Test fun aBrokenMapIsAnErrorTheAppHandles() { val whole = Usdm.encode(day, Usdm.kmz(ByteArrayInputStream(kmz(map))))
        for (n in 0 until whole.size) try { Usdm.decode(whole.copyOf(n)) } catch (e: IOException) { }
        assertFailsWith<IOException> { Usdm.unpack(Usdm.pack(whole).copyOf(12)) }; assertFailsWith<IOException> { Usdm.kmz(ByteArrayInputStream("not a zip".toByteArray())) }; assertFailsWith<IOException> { Usdm.kmz(ByteArrayInputStream(kmz(map.replace("-50,30,0", "x")))) } }

    @Test fun aDamagedFileIsNeverDrawn() { val b = Usdm.encode(day, Usdm.kmz(ByteArrayInputStream(kmz(map)))); val f = Usdm.pack(b)
        for (i in f.indices) for (bit in 0..7) { val x = f.copyOf(); x[i] = (x[i].toInt() xor (1 shl bit)).toByte(); try { assertContentEquals(b, Usdm.unpack(x)) } catch (e: IOException) { } }
        for (bad in listOf(map.replace("-50,30,0", "-50,300,0"), map.replace("-50,30,0", "NaN,30,0"), "<kml><Document></Document></kml>", map.dropLast(120))) assertFailsWith<IOException> { Usdm.kmz(ByteArrayInputStream(kmz(bad))) } }

    private val head = "MapDate,FIPS,County,State,None,D0,D1,D2,D3,D4,ValidStart,ValidEnd,StatisticFormatID"
    private fun week(d: String, d0: Int) = "$d,00000,Some County,XX,${100 - d0}.00,$d0.00,0.00,0.00,0.00,0.00,x,x,1"
    @Test fun newerWeeksReplaceAndAdd() { val all = Drought.merge(listOf(head, week("20261208", 0), week("20261201", 80)), listOf(head, week("20261215", 90), week("20261208", 70)))!!
        assertEquals(listOf("20261215", "20261208", "20261201"), all.drop(1).map { it.take(8) }); assertEquals(listOf(1, 1, 1), Drought.parse(all).second.map { it.level }) }
    @Test fun anotherLayoutIsNotMixedIn() { assertNull(Drought.merge(listOf("Old,layout"), listOf(head, week("20261215", 0)))); assertFailsWith<IOException> { Drought.parse(emptyList()) }; assertFailsWith<IOException> { Drought.parse(listOf("<html>")) } }
    @Test fun countyNumbers() { assertEquals("20183", Drought.fips("KSC183")); assertNull(Drought.fips("KSZ183")) }
    /** Kansas ends at 40 N, a line 400 miles long. */
    @Test fun aLongStraightBorderFollowsItsLatitude() { val o = Outlines.read(org.tukaani.xz.XZInputStream(Climate::class.java.getResourceAsStream("/outlines.xz")!!)); val x = Albers.x(40.0, -100.0); val y = Albers.y(40.0, -100.0)
        val off = o.states.flatMap { r -> (2 until r.p.size step 2).mapNotNull { i -> val a = r.p[i - 2]; val b = r.p[i]; if (minOf(a, b) <= x && maxOf(a, b) > x) r.p[i - 1] + (r.p[i + 1] - r.p[i - 1]) * (x - a) / (b - a) - y else null } }.minOf { kotlin.math.abs(it) }
        assertTrue(off < 0.5f, "$off km") }
}
