package app.barnwx

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * NOAA's own URMA and RTMA files on Amazon: one an hour of about 85 MB, holding maps of 2345 by 1597 squares that are packed but not compressed, so any
 * part of one can be read alone. For each map the header is read, then the part of one row of squares that holds the wanted one: always the same [WIDE]
 * squares, 400 miles, so which of them is wanted is not told. An hour is about 5 KB in all, for slow phone connections; the whole row would be 11.
 */
object Noaa {
    const val HOST = "https://noaa-%s-pds.s3.amazonaws.com"
    const val NX = 2345
    const val NY = 1597
    // the middles of the outermost squares, m, on the map Area.cell() works in
    const val X0 = -3271147.2882942613
    const val X1 = 2681916.543705739
    const val Y0 = -263797.50271268317
    const val Y1 = 3789568.4852873166
    private const val WIDE = 256
    private const val TEMP = 0
    private const val DEW = 6
    private const val INDEXED = 1_735_689_600L                 // from 2025 every file has its index; many before that do not
    private val path = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC)
    private val spots = java.util.concurrent.ConcurrentHashMap<String, Long>()          // where the temperature began last time: nearly always the same place

    private fun odd() = IOException("NOAA's file is not as expected")

    /** [from] and the [n] - 1 bytes after it, fewer at the end of the file; null if there is no such file. */
    private fun bytes(url: String, from: Long, n: Int): ByteArray? = try {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000; c.setRequestProperty("User-Agent", "weather-app"); c.setRequestProperty("Range", "bytes=$from-${from + n - 1}")
        when (val code = c.responseCode) {
            206 -> c.inputStream.use { it.readBytes() }          // read to its end, so that the connection is used again
            404, 416 -> { c.errorStream?.use { it.readBytes() }; if (code == 416) ByteArray(0) else null }
            else -> { c.disconnect(); throw IOException("NOAA's files answered with $code") }          // 200 would be the whole file
        }
    } catch (e: IOException) { throw if (e.message?.startsWith("NOAA") == true) e else IOException("no connection to NOAA's files") }

    /** One map in a file: what it shows, its [length], where its numbers start and how they are packed. */
    private class Map(val what: Int, val length: Long, val data: Long, val ref: Double, val bits: Int)

    private fun ByteArray.u(i: Int) = this[i].toInt() and 255
    private fun ByteArray.int(i: Int) = (u(i) shl 24) or (u(i + 1) shl 16) or (u(i + 2) shl 8) or u(i + 3)
    private fun ByteArray.signed(i: Int) = (((u(i) and 127) shl 8) or u(i + 1)).let { if (u(i) and 128 != 0) -it else it }

    /** Reads the header at [at]; null if no map of [hour] begins there. The file itself must exist. */
    private fun map(b: ByteArray, at: Long, hour: ZonedDateTime): Pair<Map, Pair<Double, Double>>? {
        if (b.size < 200 || b.int(0) != 0x47524942) return null          // "GRIB"
        val length = (b.int(8).toLong() shl 32) or (b.int(12).toLong() and 0xffffffffL)
        var p = 16; var what = -1; var ref = 0.0; var two = 1.0; var ten = 1.0; var bits = 0
        while (p + 5 <= b.size) {
            val n = b.int(p); val s = b.u(p + 4)
            if (s == 7) {
                if (bits !in 1..24 || n.toLong() != 5 + (NX.toLong() * NY * bits + 7) / 8) throw odd()
                return Map(what, length, at + p + 5, ref, bits) to (two to ten)
            }
            if (n < 5 || p + n > b.size) throw odd()
            when (s) {
                1 -> if ((b.u(p + 12) shl 8) + b.u(p + 13) != hour.year || b.u(p + 14) != hour.monthValue || b.u(p + 15) != hour.dayOfMonth || b.u(p + 16) != hour.hour) return null
                3 -> if (b.u(p + 13) != 30 || b.int(p + 30) != NX || b.int(p + 34) != NY || b.u(p + 64) != 64) throw odd()          // rows from the south, each from the west
                4 -> what = if (b.u(p + 9) == 0 && b.u(p + 22) == 103 && b.int(p + 24) == 2) b.u(p + 10) else -1          // temperatures 2 m above the ground
                5 -> { if (b.u(p + 9) != 0 || b.u(p + 10) != 0) throw odd()
                    ref = Float.fromBits(b.int(p + 11)).toDouble(); two = 2.0.pow(b.signed(p + 15)); ten = 10.0.pow(-b.signed(p + 17)); bits = b.u(p + 19) }
                6 -> if (b.u(p + 5) != 255) throw odd()
            }
            p += n
        }
        throw odd()
    }

    /** The value in one square, tenths F. */
    private fun value(url: String, found: Pair<Map, Pair<Double, Double>>, row: Int, col: Int): Int {
        val (m, scale) = found; val west = col / WIDE * WIDE; val wide = minOf(WIDE, NX - west)
        val start = ((NY - 1L - row) * NX + west) * m.bits; val shift = (start % 8).toInt(); val n = (shift + wide * m.bits + 7) / 8
        val b = bytes(url, m.data + start / 8, n); if (b == null || b.size != n) throw odd()
        var x = 0L; for (i in shift + (col - west) * m.bits until shift + (col - west + 1) * m.bits) x = (x shl 1) or ((b.u(i / 8) shr (7 - i % 8)) and 1).toLong()
        val c = (m.ref + x * scale.first) * scale.second - 273.15
        if (c !in -90.0..70.0) throw odd()
        return ((c * 9 / 5 + 32) * 10).roundToInt()
    }

    /** Temperature and dew point at [t], a full hour, in one square; null if NOAA has no file for it. [kind]: urma or rtma. */
    fun hour(host: String, kind: String, t: Long, row: Int, col: Int): Pair<Int, Int>? {
        val z = Instant.ofEpochSecond(t).atZone(ZoneOffset.UTC)
        val url = "${host.format(kind)}/${kind}2p5.${path.format(z)}/${kind}2p5.t${"%02d".format(java.util.Locale.ROOT, z.hour)}z.2dvaranl_ndfd.grb2_wexp"
        fun at(p: Long) = bytes(url, p, 200)
        var spot = spots[kind]; var temp: Pair<Map, Pair<Double, Double>>? = null
        if (spot != null) temp = map(at(spot) ?: return null, spot, z)?.takeIf { it.first.what == TEMP }
        if (temp == null) {
            val index = bytes("$url.idx", 0, 20_000)
            if (index != null) spot = index.decodeToString().lines().firstOrNull { ":TMP:2 m above ground:" in it }?.split(':')?.get(1)?.toLongOrNull() ?: throw odd()
            else if (t >= INDEXED) return null
            else {                                             // no index: go from map to map
                var p = 0L; spot = null
                for (i in 1..10) { val m = map(at(p) ?: return null, p, z)?.first ?: break; if (m.what == TEMP) { spot = p; break }; p += m.length }
            }
            if (spot == null) throw odd()
            temp = map(at(spot) ?: return null, spot, z)?.takeIf { it.first.what == TEMP } ?: throw odd()
            spots[kind] = spot
        }
        val next = spot!! + temp.first.length                   // the dew point is always the map after it
        val dew = map(at(next) ?: throw odd(), next, z)?.takeIf { it.first.what == DEW } ?: throw odd()
        return value(url, temp, row, col) to value(url, dew, row, col)
    }
}
