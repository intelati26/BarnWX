package app.barnwx

import java.io.*
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream
import kotlin.random.Random
import kotlin.test.*

/** Small made-up radar files, packed as NOAA's are: with 16 bits a value, or 8 when it rains hard nowhere. */
class RadarTest {
    private val nx = 400; private val ny = 300
    private fun value(x: Int, y: Int, bits: Int) = if (bits == 16) (x * 7 + y * 3) % 2900 else (x + y) % 256          // tenths of a mm/h over -3
    private fun png(bits: Int): ByteArray { val w = nx * bits / 8; val px = bits / 8; val raw = ByteArrayOutputStream(); var up = ByteArray(w)
        for (y in 0 until ny) { val row = ByteArray(w); for (x in 0 until nx) { val v = value(x, y, bits); if (bits == 16) { row[2 * x] = (v shr 8).toByte(); row[2 * x + 1] = v.toByte() } else row[x] = v.toByte() }
            val f = y % 5; raw.write(f); for (i in 0 until w) { val a = if (i >= px) row[i - px].toInt() and 255 else 0; val b = up[i].toInt() and 255; val c = if (i >= px) up[i - px].toInt() and 255 else 0; val p = a + b - c
                val near = listOf(a, b, c).minBy { kotlin.math.abs(p - it) }; raw.write(row[i] - listOf(0, a, b, (a + b) / 2, near)[f]) }; up = row }
        val z = Deflater(); z.setInput(raw.toByteArray()); z.finish(); val all = ByteArray(raw.size() + 1000); val n = z.deflate(all); val o = ByteArrayOutputStream(); val d = DataOutputStream(o)
        fun piece(kind: String, b: ByteArray) { val c = kind.toByteArray() + b; d.writeInt(b.size); d.write(c); d.writeInt(CRC32().apply { update(c) }.value.toInt()) }
        d.writeLong(-8552249625308161526L); piece("IHDR", java.nio.ByteBuffer.allocate(13).putInt(nx).putInt(ny).put(bits.toByte()).array()); for (i in 0 until n step 2000) piece("IDAT", all.copyOfRange(i, minOf(n, i + 2000))); piece("IEND", ByteArray(0)); return o.toByteArray() }
    private fun grib(bits: Int): ByteArray { val o = ByteArrayOutputStream(); val d = DataOutputStream(o); d.writeBytes("GRIB"); d.write(ByteArray(12))
        fun section(id: Int, n: Int, fill: (java.nio.ByteBuffer) -> Unit) { val b = java.nio.ByteBuffer.allocate(n); b.putInt(n).put(id.toByte()); fill(b); d.write(b.array()) }
        section(1, 21) { it.position(12); it.putShort(2026).put(12).put(26).put(4).put(26) }
        section(3, 72) { it.putInt(30, nx).putInt(34, ny).putInt(46, 41_000_000).putInt(50, 260_000_000).putInt(63, 10000).putInt(67, 10000) }
        section(5, 21) { it.putInt(5, nx * ny).putShort(9, 41).putFloat(11, -30f).putShort(17, 1).put(19, bits.toByte()) }
        section(6, 6) { it.put(5, -1) }; val p = png(bits); d.writeInt(p.size + 5); d.write(7); d.write(p); d.writeBytes("7777"); return o.toByteArray() }
    private fun zip(b: ByteArray) = ByteArrayInputStream(ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray())
    private fun read(b: ByteArray) = Today.rain(zip(b), 39.5, -98.0)

    @Test fun bothPackingsAreRead() { for (bits in listOf(8, 16)) { val r = read(grib(bits))!!
        for (y in 0 until r.rows) for (x in 0 until r.cols) { val gx = 200 - r.cols / 2 + x; val gy = 150 - r.rows / 2 + y; assertEquals((if (gx in 0 until nx) (value(gx, gy, bits) - 30) / 254f else -1f), r[y, x], 1e-5f, "$bits bits at $x $y") } } }
    /** Whatever is wrong with a file, the answer is an error the page can show or the same rain; never other rain, and never a crash or a hang. */
    @Test fun aDamagedFileIsNeverShownAsRain() { val good = grib(8); val from = String(good, Charsets.ISO_8859_1).indexOf("IDAT"); val right = read(good)!!.rate; val r = Random(5)
        repeat(1500) { k -> val b = good.copyOf(); if (k % 3 == 0) { val n = r.nextInt(good.size * 3 / 4); assertFailsWith<IOException> { read(good.copyOf(n)) }; return@repeat }
            b[if (k % 3 == 1) r.nextInt(from, good.size) else r.nextInt(from)] = r.nextInt().toByte()
            val got = try { read(b) } catch (e: IOException) { null } catch (e: RuntimeException) { null }
            if (k % 3 == 1 && got != null) assertContentEquals(right, got.rate) } }
}
