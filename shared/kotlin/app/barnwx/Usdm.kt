package app.barnwx

import java.io.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipInputStream
import kotlin.math.*

/** The usual equal-area projection of U.S. maps (Albers, 29.5 and 45.5 N, centered on 96 W): kilometers right of and below 37.5 N 96 W. */
object Albers {
    private fun rad(d: Double) = Math.toRadians(d)
    private val n = (sin(rad(29.5)) + sin(rad(45.5))) / 2; private val c = cos(rad(29.5)).pow(2) + 2 * n * sin(rad(29.5))
    private fun rho(lat: Double) = 6371 * sqrt(c - 2 * n * sin(rad(lat))) / n
    private val mid = rho(37.5)
    fun x(lat: Double, lon: Double) = (rho(lat) * sin(n * turn(lon))).toFloat()
    fun y(lat: Double, lon: Double) = (rho(lat) * cos(n * turn(lon)) - mid).toFloat()
    /** The way round that is shorter, so the far Aleutians stay with Alaska. */
    private fun turn(lon: Double) = rad((lon + 96 + 540).mod(360.0) - 180)
}

/** A line or the edge of an area: x and y by turns, in Albers kilometers. */
class Ring(val p: FloatArray) {
    val left: Float; val top: Float; val right: Float; val bottom: Float
    init { var a = p[0]; var b = p[1]; var c = a; var d = b; for (i in p.indices step 2) { a = min(a, p[i]); c = max(c, p[i]); b = min(b, p[i + 1]); d = max(d, p[i + 1]) }; left = a; top = b; right = c; bottom = d }
    /** Without the points that lie within [far] km of the line through the rest (Douglas and Peucker); null when nothing of an area is left. */
    fun thin(far: Float): Ring? {
        val n = p.size / 2; if (max(right - left, bottom - top) < far) return null; if (n < 5) return this
        val keep = BooleanArray(n); keep[0] = true; keep[n - 1] = true
        var out = 0; var most = -1f; for (i in 0 until n) { val d = hypot(p[2 * i] - p[0], p[2 * i + 1] - p[1]); if (d > most) { most = d; out = i } }; keep[out] = true
        val todo = ArrayDeque<IntArray>(); todo += intArrayOf(0, out); todo += intArrayOf(out, n - 1)
        while (todo.isNotEmpty()) { val (a, b) = todo.removeLast(); val ax = p[2 * a]; val ay = p[2 * a + 1]; val dx = p[2 * b] - ax; val dy = p[2 * b + 1] - ay; val len = max(dx * dx + dy * dy, 1e-9f); var worst = far * far; var at = -1
            for (i in a + 1 until b) { val x = p[2 * i] - ax; val y = p[2 * i + 1] - ay; val t = ((x * dx + y * dy) / len).coerceIn(0f, 1f); val e = (x - t * dx) * (x - t * dx) + (y - t * dy) * (y - t * dy); if (e > worst) { worst = e; at = i } }
            if (at >= 0) { keep[at] = true; todo += intArrayOf(a, at); todo += intArrayOf(at, b) } }
        val m = keep.count { it }; if (m < 4) return null
        val q = FloatArray(2 * m); var k = 0; for (i in 0 until n) if (keep[i]) { q[k++] = p[2 * i]; q[k++] = p[2 * i + 1] }
        return Ring(q)
    }
}

/** One week's map: the areas of D0 to D4, each class by itself. Holes are edges like any other: a point is inside when a line from it crosses an odd number of edges. */
class DroughtMap(val date: LocalDate, val areas: List<List<Ring>>) {
    /** 0 where there is no dryness, 1 for D0, 5 for D4. */
    fun level(x: Float, y: Float): Int = (5 downTo 1).firstOrNull { l -> var odd = false
        for (r in areas[l - 1]) if (x in r.left..r.right && y in r.top..r.bottom) { val p = r.p; var j = p.size - 2
            for (i in p.indices step 2) { if ((p[i + 1] > y) != (p[j + 1] > y) && x < (p[j] - p[i]) * (y - p[i + 1]) / (p[j + 1] - p[i + 1]) + p[i]) odd = !odd; j = i } }
        odd } ?: 0

    /** The class at the middle of each square of [cell] km, [cols] by [rows] of them from [left] and [top], a row after the other. */
    fun grid(left: Float, top: Float, cols: Int, rows: Int, cell: Float): ByteArray {
        val out = ByteArray(cols * rows)
        areas.forEachIndexed { l, rings ->
            val cross = arrayOfNulls<ArrayList<Float>>(rows)
            for (r in rings) { val p = r.p; var j = p.size - 2
                for (i in p.indices step 2) { val a = min(p[i + 1], p[j + 1]); val b = max(p[i + 1], p[j + 1])
                    if (a != b) for (k in max(0, ceil((a - top) / cell - 0.5f).toInt()) until rows) { val y = top + (k + 0.5f) * cell; if (y >= b) break; if (y < a) continue
                        (cross[k] ?: ArrayList<Float>().also { cross[k] = it }) += p[i] + (p[j] - p[i]) * (y - p[i + 1]) / (p[j + 1] - p[i + 1]) }
                    j = i } }
            cross.forEachIndexed { k, xs -> if (xs != null) { xs.sort(); for (i in 0 until xs.size - 1 step 2) for (x in max(0, ceil((xs[i] - left) / cell - 0.5f).toInt()) until min(cols, ceil((xs[i + 1] - left) / cell - 0.5f).toInt())) out[k * cols + x] = (l + 1).toByte() } }
        }
        return out
    }

    fun write(o: OutputStream) = DataOutputStream(BufferedOutputStream(GZIPOutputStream(o))).use { d -> areas.forEach { a -> d.writeInt(a.size); a.forEach { r -> d.writeInt(r.p.size); r.p.forEach(d::writeFloat) } } }
    companion object {
        const val FINE = 0.6f          // km; the Monitor itself is drawn far more broadly
        fun read(date: LocalDate, i: InputStream) = DataInputStream(BufferedInputStream(GZIPInputStream(i))).use { d -> DroughtMap(date, List(5) { List(d.readInt()) { Ring(FloatArray(d.readInt()) { d.readFloat() }) } }) }

        /** From the Monitor's zipped shapefile (longitude and latitude, WGS 84). A class can come in several records; the .dbf says which is which. */
        fun shapes(date: LocalDate, zip: InputStream): DroughtMap {
            var shp: ByteArray? = null; var dbf: ByteArray? = null
            ZipInputStream(zip).use { z -> while (shp == null || dbf == null) { val e = z.nextEntry ?: break; if (e.name.endsWith(".shp")) shp = z.readBytes() else if (e.name.endsWith(".dbf")) dbf = z.readBytes() } }
            val s = java.nio.ByteBuffer.wrap(shp ?: throw odd()); val levels = classes(dbf ?: throw odd()); val out = List(5) { ArrayList<Ring>() }
            try { var at = 100; var k = 0
                while (at + 12 <= s.capacity()) {
                    val size = s.order(java.nio.ByteOrder.BIG_ENDIAN).getInt(at + 4) * 2; s.order(java.nio.ByteOrder.LITTLE_ENDIAN); val type = s.getInt(at + 8); val level = levels[k++]
                    if (type == 5 && level in 0..4) { val parts = s.getInt(at + 44); val n = s.getInt(at + 48); val points = at + 52 + 4 * parts
                        for (j in 0 until parts) { val a = s.getInt(at + 52 + 4 * j); val b = if (j + 1 < parts) s.getInt(at + 56 + 4 * j) else n; if (b - a < 4) continue
                            val p = FloatArray(2 * (b - a)); for (i in a until b) { val lon = s.getDouble(points + 16 * i); val lat = s.getDouble(points + 16 * i + 8); p[2 * (i - a)] = Albers.x(lat, lon); p[2 * (i - a) + 1] = Albers.y(lat, lon) }
                            Ring(p).thin(FINE)?.let { out[level] += it } } }
                    else if (type != 0 && type != 5) throw odd()
                    at += 8 + size
                }
            } catch (e: IndexOutOfBoundsException) { throw odd() }
            return DroughtMap(date, out)
        }
        /** The class, field DM, of each record of a dBase table. */
        private fun classes(b: ByteArray): List<Int> { fun short(i: Int) = (b[i].toInt() and 255) or ((b[i + 1].toInt() and 255) shl 8)
            val n = short(4); val head = short(8); val row = short(10); var i = 32; var at = 1
            while (b[i].toInt() != 13) { val name = String(b, i, 11, Charsets.US_ASCII).substringBefore('\u0000'); val w = b[i + 16].toInt() and 255; if (name == "DM") return List(n) { k -> String(b, head + k * row + at, w, Charsets.US_ASCII).trim().toDoubleOrNull()?.toInt() ?: -1 }; at += w; i += 32 }
            throw odd() }
        private fun odd() = IOException("the Drought Monitor's map is not as expected")

        val first: LocalDate = LocalDate.of(2000, 1, 4)
        /** The newest map there can be on [today]: maps are of a Tuesday and come out that Thursday. */
        fun newest(today: LocalDate): LocalDate = today.minusDays(2).with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.TUESDAY))
        fun near(d: LocalDate, today: LocalDate): LocalDate = d.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.TUESDAY)).coerceIn(first, newest(today))
    }
}

/** State and county lines, made by tools/outlines.py. */
class Outlines(val states: List<Ring>, val counties: List<Ring>) {
    companion object {
        fun read(raw: InputStream): Outlines = DataInputStream(BufferedInputStream(raw)).use { d ->
            fun some() = List(d.readInt()) { val n = d.readUnsignedShort(); var lat = d.readInt(); var lon = d.readInt(); val p = FloatArray(2 * n)
                for (i in 0 until n) { if (i > 0) { lat += d.readShort(); lon += d.readShort() }; p[2 * i] = Albers.x(lat / 1000.0, lon / 1000.0); p[2 * i + 1] = Albers.y(lat / 1000.0, lon / 1000.0) }; Ring(p) }
            val a = some(); Outlines(a, some()) }
    }
}

/** The week's written discussion: parts with a name each, and who wrote it. */
class Talk(val parts: List<Pair<String, List<String>>>, val by: String) {
    companion object {
        /** Null when it is not of the week of [date]: for a week without one the newest is sent instead. It is dated by the day it came out. */
        fun parse(xml: String, date: LocalDate): Talk? {
            fun inside(tag: String, s: String = xml) = Regex("<$tag(?: [^>]*)?>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL).findAll(s).map { it.groupValues[1] }
            val out = inside("date").firstOrNull()?.trim()?.let { runCatching { LocalDate.parse(it, DateTimeFormatter.BASIC_ISO_DATE) }.getOrNull() } ?: return null
            if (out.toEpochDay() - date.toEpochDay() !in 0..6) return null
            fun paragraphs(s: String) = inside("p", s).map(::plain).filter { it.isNotEmpty() }.toList()
            val regions = Regex("<region name=\"([^\"]*)\">(.*?)</region>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { plain(it.groupValues[1]) to paragraphs(it.groupValues[2]) }.toList()
            val parts = (listOf("Summary" to paragraphs(inside("intro").firstOrNull().orEmpty())) + regions + ("Looking ahead" to paragraphs(inside("forecast").firstOrNull().orEmpty()))).filter { it.second.isNotEmpty() }
            return if (parts.isEmpty()) null else Talk(parts, inside("author").map { a -> listOfNotNull(inside("name", a).firstOrNull(), inside("affiliation", a).firstOrNull()).map(::plain).filter { it.isNotEmpty() }.joinToString(", ") }.filter { it.isNotEmpty() }.joinToString("; "))
        }
        private fun plain(s: String) = s.replace(Regex("<[A-Za-z/][^>]*>"), " ").replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: "" }
            .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&").replace(Regex("\\s+"), " ").trim()

        private val regions = mapOf("High Plains" to "CO KS NE ND SD WY", "Midwest" to "IL IN IA KY MI MN MO OH WI", "South" to "AR LA MS OK TN TX", "Southeast" to "AL FL GA NC SC VA", "Northeast" to "CT DE DC ME MD MA NH NJ NY PA RI VT WV", "West" to "AZ CA ID MT NV NM OR UT WA")
        /** The Monitor's region that a state, "KS", is in. */
        fun region(state: String): String? = regions.entries.firstOrNull { state in it.value.split(' ') }?.key
    }
}
