package app.barnwx

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.*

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

    /** The bytes that hold [count] numbers of a map from its number [first] on, and the bit where they begin. */
    private fun part(url: String, m: Map, first: Long, count: Int): Pair<ByteArray, Int> {
        val start = first * m.bits; val shift = (start % 8).toInt(); val n = ((shift + count.toLong() * m.bits + 7) / 8).toInt()
        val b = bytes(url, m.data + start / 8, n); if (b == null || b.size != n) throw odd()
        return b to shift
    }

    /** The value in one square, tenths F. */
    private fun value(url: String, found: Pair<Map, Pair<Double, Double>>, row: Int, col: Int): Int {
        val (m, scale) = found; val west = col / WIDE * WIDE; val wide = minOf(WIDE, NX - west)
        val (b, shift) = part(url, m, (NY - 1L - row) * NX + west, wide)
        val x = Bits(b, shift + (col - west).toLong() * m.bits).next(m.bits)
        val c = (m.ref + x * scale.first) * scale.second - 273.15
        if (c !in -90.0..70.0) throw odd()
        return ((c * 9 / 5 + 32) * 10).roundToInt()
    }

    /** The file of the hour [t], where its temperature map begins, and that map; null if NOAA has no such file. [kind]: urma or rtma. */
    private fun temperature(host: String, kind: String, t: Long): Triple<String, Long, Pair<Map, Pair<Double, Double>>>? {
        val z = Instant.ofEpochSecond(t).atZone(ZoneOffset.UTC)
        val url = "${host.format(kind)}/${kind}2p5.${path.format(z)}/${kind}2p5.t${"%02d".format(java.util.Locale.ROOT, z.hour)}z.2dvaranl_ndfd.grb2_wexp"
        fun at(p: Long) = bytes(url, p, 200)
        var spot = spots[kind]
        if (spot != null) map(at(spot) ?: return null, spot, z)?.takeIf { it.first.what == TEMP }?.let { return Triple(url, spot!!, it) }
        val index = bytes("$url.idx", 0, 20_000)
        if (index != null) spot = index.decodeToString().lines().firstOrNull { ":TMP:2 m above ground:" in it }?.split(':')?.get(1)?.toLongOrNull() ?: throw odd()
        else if (t >= INDEXED) return null
        else {                                                 // no index: go from map to map
            var p = 0L; spot = null
            for (i in 1..10) { val m = map(at(p) ?: return null, p, z)?.first ?: break; if (m.what == TEMP) { spot = p; break }; p += m.length }
        }
        if (spot == null) throw odd()
        val temp = map(at(spot) ?: return null, spot, z)?.takeIf { it.first.what == TEMP } ?: throw odd()
        spots[kind] = spot
        return Triple(url, spot, temp)
    }

    /** Temperature and dew point at [t], a full hour, in one square; null if NOAA has no file for it. */
    fun hour(host: String, kind: String, t: Long, row: Int, col: Int): Pair<Int, Int>? {
        val (url, spot, temp) = temperature(host, kind, t) ?: return null
        val next = spot + temp.first.length                     // the dew point is always the map after it
        val dew = map(bytes(url, next, 200) ?: throw odd(), next, Instant.ofEpochSecond(t).atZone(ZoneOffset.UTC))?.takeIf { it.first.what == DEW } ?: throw odd()
        return value(url, temp, row, col) to value(url, dew, row, col)
    }

    /** How much the temperatures of a square and the eight around it differ: their standard deviation, F. Reads three whole rows, about 12 KB. Null without a file, or at the map's edge. */
    fun spread(host: String, kind: String, t: Long, row: Int, col: Int): Float? {
        if (row !in 1..NY - 2 || col !in 1..NX - 2) return null
        val (url, _, found) = temperature(host, kind, t) ?: return null; val (m, scale) = found
        val (b, shift) = part(url, m, (NY - 2L - row) * NX, 3 * NX)          // from the row south of it
        val nine = (0..2).flatMap { r -> (-1..1).map { c -> val r0 = Bits(b, shift + (r.toLong() * NX + col + c) * m.bits); (m.ref + r0.next(m.bits) * scale.first) * scale.second } }
        if (nine.any { it !in 183.0..343.0 }) throw odd()
        val mean = nine.average(); return (sqrt(nine.sumOf { (it - mean) * (it - mean) } / 9) * 9 / 5).toFloat()
    }

    // ---- maps packed in groups, with each number told as the change from the one before: rain and HRRR. They have to be read from the start (the south) up to the wanted row

    /** Reads whole numbers of any width, high bits first. */
    private class Bits(val b: ByteArray, var at: Long) {
        fun next(n: Int): Int { var x = 0; var left = n
            while (left > 0) { val free = 8 - (at and 7).toInt(); val take = minOf(free, left); x = (x shl take) or (((b[(at shr 3).toInt()].toInt() and 255) shr (free - take)) and ((1 shl take) - 1)); at += take; left -= take }
            return x }
        fun even() { at = (at + 7) and 7L.inv() }
    }
    private const val HEAD = 200_000                           // holds the header and the three lists of groups
    private const val ROWS = 100                               // read on to a multiple of this, so that the length does not tell the row

    /** Inches of rain, from a file of about 0.6 MB, in the six hours that end at [t] (0, 6, 12 or 18 UTC) in one square; null when NOAA has no file or no value there. */
    fun rain(host: String, t: Long, row: Int, col: Int): Float? {
        val z = Instant.ofEpochSecond(t).atZone(ZoneOffset.UTC); val name = path.format(z)
        val url = "${host.format("urma")}/urma2p5.$name/urma2p5.$name${"%02d".format(java.util.Locale.ROOT, z.hour)}.pcp_06h.wexp.grb2"
        val b = bytes(url, 0, HEAD) ?: return null
        try { return rain(b, z, row, col) { from, n -> bytes(url, from, n) ?: throw odd() } } catch (e: IndexOutOfBoundsException) { throw odd() }
    }

    /** [b] is the start of the file and [more] gives any later part of it. */
    internal fun rain(b: ByteArray, hour: ZonedDateTime, row: Int, col: Int, more: (Long, Int) -> ByteArray): Float? {
        val mm = unpack(b, NX, NY, NY - 1 - row, col, more) { s, p -> s != 4 || b.u(p + 8) == 8 && b.u(p + 9) == 1 && b.u(p + 10) == 8 && b.u(p + 48) == 1 && b.int(p + 49) == 6 &&
            (b.u(p + 34) shl 8) + b.u(p + 35) == hour.year && b.u(p + 36) == hour.monthValue && b.u(p + 37) == hour.dayOfMonth && b.u(p + 38) == hour.hour } ?: return null
        if (mm !in -0.01..1000.0) throw odd()
        return (mm / 25.4).toFloat().coerceAtLeast(0f)
    }

    // HRRR's own map: 3 km squares, Lambert conformal, 38.5 N, 97.5 W
    private const val HX = 1799
    private const val HY = 1059

    /** The square of HRRR, row from the south and column, that holds the middle of a URMA square; null outside it. */
    fun hrrr(row: Int, col: Int): Pair<Int, Int>? {
        val r = 6371200.0; val p = Math.toRadians(25.0); val n = sin(p); val f = cos(p) * tan(PI / 4 + p / 2).pow(n) / n; val base = r * f / tan(PI / 4 + p / 2).pow(n)
        val x = X0 + col * (X1 - X0) / (NX - 1); val y = base - (Y1 - row * (Y1 - Y0) / (NY - 1))
        val lat = Math.toDegrees(2 * atan((r * f / hypot(x, y)).pow(1 / n)) - PI / 2); val lon = -95 + Math.toDegrees(atan2(x, y)) / n
        val q = Math.toRadians(38.5); val m = sin(q); val g = cos(q) * tan(PI / 4 + q / 2).pow(m) / m
        fun at(a: Double, o: Double): Pair<Double, Double> { val rho = 6371229.0 * g / tan(PI / 4 + Math.toRadians(a) / 2).pow(m); val th = m * Math.toRadians(o + 97.5); return rho * sin(th) to -rho * cos(th) }
        val a = at(21.138123, -122.719528); val b = at(lat, lon); val c = ((b.first - a.first) / 3000).roundToInt(); val u = ((b.second - a.second) / 3000).roundToInt()
        return if (u in 0 until HY && c in 0 until HX) u to c else null
    }

    /** What the HRRR run of [run] forecast for [lead] hours later, F, 2 m above the ground in a square of [hrrr]; null if there is no such file yet. About half a MB in the middle of the country. */
    fun ahead(host: String, run: Long, lead: Int, up: Int, col: Int): Float? {
        val z = Instant.ofEpochSecond(run).atZone(ZoneOffset.UTC); val two = { v: Int -> "%02d".format(java.util.Locale.ROOT, v) }
        val url = "${host.format("hrrr-bdp")}/hrrr.${path.format(z)}/conus/hrrr.t${two(z.hour)}z.wrfsfcf${two(lead)}.grib2"
        val at = (bytes("$url.idx", 0, 40_000) ?: return null).decodeToString().lines().firstOrNull { ":TMP:2 m above ground:" in it }?.split(':')?.get(1)?.toLongOrNull() ?: throw odd()
        val b = bytes(url, at, 300_000) ?: return null
        return try { ahead(b, z, lead, up, col) { from, n -> bytes(url, at + from, n) ?: throw odd() } } catch (e: IndexOutOfBoundsException) { throw odd() }
    }
    internal fun ahead(b: ByteArray, run: ZonedDateTime, lead: Int, up: Int, col: Int, more: (Long, Int) -> ByteArray): Float {
        val k = unpack(b, HX, HY, up, col, more) { s, p -> when (s) {
            1 -> (b.u(p + 12) shl 8) + b.u(p + 13) == run.year && b.u(p + 14) == run.monthValue && b.u(p + 15) == run.dayOfMonth && b.u(p + 16) == run.hour
            4 -> b.u(p + 8) == 0 && b.u(p + 9) == 0 && b.u(p + 10) == 0 && b.u(p + 17) == 1 && b.int(p + 18) == lead && b.u(p + 22) == 103 && b.int(p + 24) == 2
            else -> true } } ?: throw odd()
        if (k !in 183.0..343.0) throw odd()
        return ((k - 273.15) * 9 / 5 + 32).toFloat()
    }

    /** The number in row [up] from the south and [col] of a map of [nx] by [ny] that [b] begins with; null where the map has none. [fits] says if a section is the one meant. */
    private fun unpack(b: ByteArray, nx: Int, ny: Int, up: Int, col: Int, more: (Long, Int) -> ByteArray, fits: (Int, Int) -> Boolean): Double? {
        if (b.size < 300 || b.int(0) != 0x47524942) throw odd()
        var p = 16; var d = -1
        while (true) { val n = b.int(p); val s = b.u(p + 4); if (s == 7) break; if (n < 5 || n > 1000 || !fits(s, p)) throw odd()
            when (s) {
                3 -> if (b.u(p + 13) != 30 || b.int(p + 30) != nx || b.int(p + 34) != ny || b.u(p + 64) != 64) throw odd()
                5 -> { if (b.u(p + 9) != 0 || b.u(p + 10) != 3 || b.int(p + 5) != nx * ny) throw odd(); d = p }
                6 -> if (b.u(p + 5) != 255) throw odd()
            }
            p += n }
        if (d < 0) throw odd()
        val ref = Float.fromBits(b.int(d + 11)).toDouble(); val two = 2.0.pow(b.signed(d + 15)); val ten = 10.0.pow(-b.signed(d + 17)); val bits = b.u(d + 19); val holes = b.u(d + 22)
        val groups = b.int(d + 31); val wide0 = b.u(d + 35); val wideBits = b.u(d + 36); val long0 = b.int(d + 37); val step = b.u(d + 41); val lastLong = b.int(d + 42); val longBits = b.u(d + 46); val order = b.u(d + 47); val octets = b.u(d + 48)
        if (bits !in 0..24 || holes > 1 || groups !in 1..nx * ny || wideBits > 24 || longBits > 24 || order !in 1..2 || octets !in 1..4) throw odd()
        val start = p + 5; val lists = start + (order + 1) * octets + (groups.toLong() * bits + 7) / 8 + (groups.toLong() * wideBits + 7) / 8 + (groups.toLong() * longBits + 7) / 8
        val end = p.toLong() + b.int(p)
        val head = if (lists <= b.size) b else b + more(b.size.toLong(), (lists - b.size).toInt())
        val r = Bits(head, start * 8L); val sign = 1 shl (octets * 8 - 1)
        val firsts = IntArray(order) { r.next(octets * 8) }; val least = r.next(octets * 8).let { if (octets < 4 && it and sign != 0) -(it and (sign - 1)) else if (octets == 4 && it < 0) -(it and Int.MAX_VALUE) else it }
        val refs = IntArray(groups) { r.next(bits) }; r.even(); val wides = IntArray(groups) { wide0 + r.next(wideBits) }; r.even(); val longs = IntArray(groups) { long0 + step * r.next(longBits) }; r.even(); longs[groups - 1] = lastLong
        if (wides.any { it !in 0..24 } || longs.any { it < 0 }) throw odd()
        // as far as the groups up to the end of a round number of rows reach
        val want = up * nx + col; val stop = minOf(ny, (up / ROWS + 1) * ROWS) * nx; var n = 0L; var g = 0; var size = 0L
        while (g < groups && n < stop) { n += longs[g]; size += longs[g].toLong() * wides[g]; g++ }
        if (n <= want) throw odd()
        val to = lists + (size + 7) / 8; if (to > end) throw odd()
        val all = if (to <= head.size) head else head + more(head.size.toLong(), (to - head.size).toInt()); if (all.size < to) throw odd()
        val v = Bits(all, lists * 8); var i = 0; var known = 0; var a = 0; var c = 0
        for (k in 0 until g) { val w = wides[k]; val none = if (holes == 0) -1 else if (w == 0) (1 shl bits) - 1 else (1 shl w) - 1
            for (j in 0 until longs[k]) {
                val x = if (w == 0) refs[k] else v.next(w); val gone = holes == 1 && x == none
                if (!gone) { val y = if (w == 0) x else x + refs[k]          // the first ones are told whole
                    val now = if (known < order) firsts[known] else if (order == 1) y + least + a else y + least + 2 * a - c
                    c = a; a = now; known++ }
                if (i == want) { return if (gone) null else (ref + a * two) * ten }
                i++ } }
        throw odd()
    }
}
