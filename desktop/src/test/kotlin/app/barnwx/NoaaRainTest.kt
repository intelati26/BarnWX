package app.barnwx

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random
import kotlin.test.*

/** NOAA's rain maps: a small made-up one in their packing, dry but for eight squares in a row. */
class NoaaRainTest {
    private val hour = ZonedDateTime.parse("2026-07-29T18:00:00Z"); private val row = 900; private val col = 1000; private val before = (Noaa.NY - 1 - row) * Noaa.NX + col
    private val changes = listOf(5, 7, 0, 3, -4, -6, -5, 0)          // sixteenths of a mm from one square to the next

    private fun section(n: Int, of: DataOutputStream.() -> Unit) = ByteArrayOutputStream().also { DataOutputStream(it).of() }.toByteArray().let { b -> ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(b.size + 5); writeByte(n); write(b) } }.toByteArray() }
    private fun file(): ByteArray {
        val all = Noaa.NX * Noaa.NY; val bits = StringBuilder(); fun put(v: Int, n: Int) { bits.append(v.toString(2).padStart(n, '0')) }
        fun even() { while (bits.length % 8 != 0) bits.append('0') }
        put(0, 16); put(0x8006, 16)                             // the first value, and the least change: -6
        listOf(6, 0, 6).forEach { put(it, 10) }; even(); listOf(0, 4, 0).forEach { put(it, 4) }; even(); listOf(before, 8, 0).forEach { put(it, 24) }; even(); changes.forEach { put(it + 6, 4) }; even()
        val data = bits.chunked(8).map { it.toInt(2).toByte() }.toByteArray()
        val s1 = section(1) { write(ByteArray(16)) }
        val s3 = section(3) { val b = ByteArray(76); b[8] = 30; fun int(at: Int, v: Int) { for (k in 0..3) b[at - 5 + k] = (v shr (24 - 8 * k)).toByte() }; int(30, Noaa.NX); int(34, Noaa.NY); b[59] = 64; write(b) }
        val s4 = section(4) { val b = ByteArray(53); b[3] = 8; b[4] = 1; b[5] = 8; b[29] = (hour.year shr 8).toByte(); b[30] = hour.year.toByte(); b[31] = 7; b[32] = 29; b[33] = 18; b[43] = 1; b[47] = 6; write(b) }
        val s5 = section(5) { writeInt(all); writeShort(3); writeFloat(0f); writeShort(0x8004); writeShort(0); writeByte(10); writeByte(0); writeByte(1); writeByte(0); writeInt(0); writeInt(0)
            writeInt(3); writeByte(0); writeByte(4); writeInt(0); writeByte(1); writeInt(all - before - 8); writeByte(24); writeByte(1); writeByte(2) }
        val body = s1 + s3 + s4 + s5 + section(6) { writeByte(255) } + section(7) { write(data) }
        return ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(0x47524942); writeInt(2); writeLong(16L + body.size + 304); write(body); write(ByteArray(300)); writeInt(0x37373737) } }.toByteArray() }
    private fun read(b: ByteArray, c: Int) = Noaa.rain(b, hour, row, c) { from, n -> b.copyOfRange(from.toInt(), minOf(b.size, from.toInt() + n)) }

    @Test fun eachSquareHasItsOwnRain() { val b = file(); assertEquals(0f, read(b, 0)); assertEquals(0f, read(b, col - 1)); var x = 0
        changes.forEachIndexed { k, d -> x += d; assertEquals(x / 16f / 25.4f, read(b, col + k)!!, 1e-6f, "square $k") }; assertEquals(0f, read(b, col + 8)); assertEquals(0f, read(b, Noaa.NX - 1)) }

    @Test fun damageIsAnErrorNotRain() { val b = file(); val r = Random(3); assertFailsWith<IOException> { Noaa.rain(b, hour.plusHours(6), row, col) { _, _ -> ByteArray(0) } }
        repeat(60) { val x = b.copyOf(); x[r.nextInt(16, 300)] = r.nextInt().toByte(); try { read(x, col) } catch (e: IOException) { } catch (e: IndexOutOfBoundsException) { } } }

    @Test fun aDayIsTheFourNearestQuarters() { val c = ZoneId.of("America/Chicago")
        fun first(d: String, z: ZoneId) = java.time.Instant.ofEpochSecond(Drought.quarters(LocalDate.parse(d), z).first()).toString()
        assertEquals("2026-01-15T12:00:00Z", first("2026-01-15", c)); assertEquals("2026-07-29T12:00:00Z", first("2026-07-29", c)); assertEquals("2026-07-29T12:00:00Z", first("2026-07-29", ZoneId.of("America/New_York"))); assertEquals("2026-01-15T12:00:00Z", first("2026-01-15", ZoneId.of("America/Los_Angeles"))) }
}
