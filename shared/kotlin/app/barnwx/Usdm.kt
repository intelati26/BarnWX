package app.barnwx

import java.io.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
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

    companion object {
        fun of(date: LocalDate, shapes: Shapes) = DroughtMap(date, shapes.map { c -> c.flatten().map { r -> Ring(FloatArray(r.p.size) { i -> val k = i and 1.inv(); val lon = r.p[k].toDouble(); val lat = r.p[k + 1].toDouble(); if (i == k) Albers.x(lat, lon) else Albers.y(lat, lon) }) } })

        val first: LocalDate = LocalDate.of(2000, 1, 4)
        /** The newest map there can be on [today]: maps are of a Tuesday and come out that Thursday. */
        fun newest(today: LocalDate): LocalDate = today.minusDays(2).with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.TUESDAY))
        fun near(d: LocalDate, today: LocalDate): LocalDate = d.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.TUESDAY)).coerceIn(first, newest(today))
    }
}

/** For D0 to D4 its polygons, each an outer ring and then its holes, in longitude and latitude by turns. */
typealias Shapes = List<List<List<Ring>>>

/**
 * The Drought Monitor's files, and the small form a week is kept in. That form is wxqt's (src/drought/DroughtVector.cpp, GPL-3.0, as this app), to the byte, so either program can read the other's:
 * "DV1", the date as yyyymmdd (4 bytes, lowest first), then for each class its number of polygons, for each its number of rings, for each its number of points and the points in steps of
 * [SNAP] degrees, the first whole and the rest as differences. Numbers are varints, signed ones zigzag. On disk it is packed as Qt's qCompress does: the length (4 bytes, highest first), then zlib.
 */
object Usdm {
    const val SNAP = 0.01
    /** wxqt also thins by 0.02 degree. Measured on five weeks of 2000 to 2026: without that a week takes 8 to 41 KB instead of 5 to 15, is nearer the shapefile, and leaves fewer holes between neighboring classes. */
    const val THIN = 0f
    private fun odd() = IOException("the Drought Monitor's map is not as expected")
    /** A map to keep: some class somewhere (there has been no week without), and every point where the United States and its islands are. */
    private fun sound(s: Shapes): Shapes { if (s.all { it.isEmpty() } || s.any { c -> c.any { p -> p.any { r -> r.p.indices.any { r.p[it] !in (if (it and 1 == 0) -180f..180f else -20f..75f) } } } }) throw odd(); return s }
    private fun entries(zip: InputStream, vararg ends: String): List<ByteArray> { val out = arrayOfNulls<ByteArray>(ends.size)
        ZipInputStream(zip).use { z -> while (out.any { it == null }) { val e = z.nextEntry ?: break; val k = ends.indexOfFirst { e.name.endsWith(it) }; if (k >= 0) out[k] = z.readBytes() } }
        return out.map { it ?: throw odd() } }

    /** The weekly KMZ: a placemark named by its class, 0 to 4, can come several times. */
    fun kmz(zip: InputStream): Shapes {
        val t = String(entries(zip, ".kml")[0], Charsets.UTF_8); val out = List(5) { ArrayList<List<Ring>>() }; var at = 0
        while (true) { val a = t.indexOf("<Placemark", at); if (a < 0) break; val b = t.indexOf("</Placemark>", a); if (b < 0) throw odd(); at = b
            val n = t.indexOf("<name>", a); if (n < 0 || n > b) continue; val level = t.substring(n + 6, t.indexOf("</name>", n)).trim().toIntOrNull(); if (level == null || level !in 0..4) continue
            var p = t.indexOf("<Polygon", a)
            while (p in 0 until b) { val q = t.indexOf("</Polygon>", p); if (q < 0) throw odd(); val rings = ArrayList<Ring>(); var c = t.indexOf("<coordinates>", p)
                while (c in 0 until q) { val e = t.indexOf("</coordinates>", c); if (e < 0) throw odd(); val r = points(t, c + 13, e)
                    if (r != null) { if (t.lastIndexOf("outerBoundaryIs", c) > t.lastIndexOf("innerBoundaryIs", c)) rings.add(0, r) else rings += r }; c = t.indexOf("<coordinates>", e) }
                if (rings.isNotEmpty()) out[level] += rings; p = t.indexOf("<Polygon", q) } }
        return sound(out)
    }
    /** "-65.4,18.0,0 -65.5,18.1,0": the height is not used. */
    private fun points(t: String, from: Int, to: Int): Ring? { val p = t.substring(from, to).split(' ', '\n', '\r', '\t').filter { it.isNotEmpty() }; if (p.size < 4) return null
        return Ring(FloatArray(2 * p.size) { i -> val s = p[i / 2]; val a = s.indexOf(','); if (a < 0) throw odd(); val b = s.indexOf(',', a + 1).let { if (it < 0) s.length else it }; (if (i and 1 == 0) s.substring(0, a) else s.substring(a + 1, b)).toFloatOrNull() ?: throw odd() }) }

    /** The weekly zipped shapefile, three times as large, for the few weeks without a KMZ. A class can come in several records; the .dbf says which is which. Outer rings go clockwise, holes the other way. */
    fun shapefile(zip: InputStream): Shapes {
        val (shp, dbf) = entries(zip, ".shp", ".dbf"); val s = java.nio.ByteBuffer.wrap(shp); val out = List(5) { ArrayList<List<Ring>>() }
        try { val levels = classes(dbf); var at = 100; var k = 0
            while (at + 12 <= s.capacity()) {
                val size = s.order(java.nio.ByteOrder.BIG_ENDIAN).getInt(at + 4) * 2; s.order(java.nio.ByteOrder.LITTLE_ENDIAN); val type = s.getInt(at + 8); val level = levels[k++]
                if (type != 0 && type != 5) throw odd()
                if (type == 5 && level in 0..4) { val parts = s.getInt(at + 44); val n = s.getInt(at + 48); val points = at + 52 + 4 * parts
                    for (j in 0 until parts) { val a = s.getInt(at + 52 + 4 * j); val b = if (j + 1 < parts) s.getInt(at + 56 + 4 * j) else n; if (b - a < 4) continue
                        var turn = 0.0; for (i in a until b - 1) turn += (s.getDouble(points + 16 * i + 16) - s.getDouble(points + 16 * i)) * (s.getDouble(points + 16 * i + 24) + s.getDouble(points + 16 * i + 8))
                        val r = Ring(FloatArray(2 * (b - a)) { s.getDouble(points + 16 * a + 8 * it).toFloat() })
                        if (turn < 0 && out[level].isNotEmpty()) out[level][out[level].size - 1] = out[level].last() + r else out[level] += listOf(r) } }
                if (size < 4) throw odd(); at += 8 + size
            }
        } catch (e: IndexOutOfBoundsException) { throw odd() }
        return sound(out)
    }
    /** The class, field DM, of each record of a dBase table. */
    private fun classes(b: ByteArray): List<Int> { fun short(i: Int) = (b[i].toInt() and 255) or ((b[i + 1].toInt() and 255) shl 8)
        val n = short(4); val head = short(8); val row = short(10); var i = 32; var at = 1
        while (b[i].toInt() != 13) { val name = String(b, i, 11, Charsets.US_ASCII).substringBefore('\u0000'); val w = b[i + 16].toInt() and 255; if (name == "DM") return List(n) { k -> String(b, head + k * row + at, w, Charsets.US_ASCII).trim().toDoubleOrNull()?.toInt() ?: -1 }; at += w; i += 32 }
        throw odd() }

    fun encode(date: LocalDate, shapes: Shapes, thin: Float = THIN): ByteArray {
        val out = ByteArrayOutputStream(); out.write("DV1".toByteArray()); val d = date.year * 10000 + date.monthValue * 100 + date.dayOfMonth; for (i in 0..3) out.write(d shr (8 * i))
        fun put(v: Int, o: ByteArrayOutputStream) { var x = v; while (x ushr 7 != 0) { o.write((x and 127) or 128); x = x ushr 7 }; o.write(x) }
        for (c in shapes) { val body = ByteArrayOutputStream(); var polygons = 0
            for (p in c) { val shape = ByteArrayOutputStream(); var rings = 0
                for ((k, r) in p.withIndex()) { val q = snapped(if (thin > 0) r.thin(thin) else r); if (q == null) { if (k == 0) break else continue }
                    put(q.size / 2, shape); var x = 0; var y = 0; for (i in q.indices step 2) { val a = q[i] - x; val b = q[i + 1] - y; put((a shl 1) xor (a shr 31), shape); put((b shl 1) xor (b shr 31), shape); x = q[i]; y = q[i + 1] }; rings++ }
                if (rings > 0) { put(rings, body); shape.writeTo(body); polygons++ } }
            put(polygons, out); body.writeTo(out) }
        return out.toByteArray()
    }
    private fun snapped(r: Ring?): IntArray? { if (r == null) return null; val q = IntArray(r.p.size); var n = 0
        for (i in r.p.indices step 2) { val x = Math.round(r.p[i] / SNAP).toInt(); val y = Math.round(r.p[i + 1] / SNAP).toInt(); if (n == 0 || q[n - 2] != x || q[n - 1] != y) { q[n++] = x; q[n++] = y } }
        return if (n < 8) null else q.copyOf(n) }
    fun decode(b: ByteArray): Pair<LocalDate, Shapes> {
        try { if (String(b, 0, 3, Charsets.US_ASCII) != "DV1") throw odd(); var d = 0; for (i in 0..3) d = d or ((b[3 + i].toInt() and 255) shl (8 * i)); var at = 7
            fun get(): Int { var v = 0; var s = 0; while (true) { val x = b[at++].toInt(); v = v or ((x and 127) shl s); if (x and 128 == 0) return v; s += 7; if (s > 28) throw odd() } }
            fun count() = get().also { if (it < 0 || it > b.size) throw odd() }
            fun signed(): Int { val v = get(); return (v ushr 1) xor -(v and 1) }
            val shapes = List(5) { List(count()) { List(count()) { val n = count(); if (n == 0) throw odd(); val p = FloatArray(2 * n); var x = 0; var y = 0; for (i in 0 until n) { x += signed(); y += signed(); p[2 * i] = (x * SNAP).toFloat(); p[2 * i + 1] = (y * SNAP).toFloat() }; Ring(p) } } }
            if (at != b.size) throw odd()
            return LocalDate.of(d / 10000, d / 100 % 100, d % 100) to sound(shapes)
        } catch (e: IndexOutOfBoundsException) { throw odd() } catch (e: java.time.DateTimeException) { throw odd() }
    }
    fun pack(b: ByteArray): ByteArray { val o = ByteArrayOutputStream(); DataOutputStream(o).writeInt(b.size); java.util.zip.DeflaterOutputStream(o, java.util.zip.Deflater(9)).use { it.write(b) }; return o.toByteArray() }
    fun unpack(b: ByteArray): ByteArray { if (b.size < 5) throw odd(); val out = java.util.zip.InflaterInputStream(ByteArrayInputStream(b, 4, b.size - 4)).use { it.readBytes() }
        if (java.nio.ByteBuffer.wrap(b).getInt(0) != out.size) throw odd(); return out }
}

/** State and county lines, made by tools/outlines.py. */
class Outlines(val states: List<Ring>, val counties: List<Ring>) {
    companion object {
        fun read(raw: InputStream): Outlines = DataInputStream(BufferedInputStream(raw)).use { d ->
            fun some() = List(d.readInt()) { val n = d.readUnsignedShort(); var lat = d.readInt(); var lon = d.readInt(); val p = ArrayList<Float>(2 * n)
                fun put(a: Double, b: Double) { p += Albers.x(a / 1000, b / 1000); p += Albers.y(a / 1000, b / 1000) }
                put(lat.toDouble(), lon.toDouble())
                // a border along a line of latitude is one long piece, and curved on this map: drawn straight it can be miles off
                for (i in 1 until n) { val a = d.readShort(); val b = d.readShort(); val m = abs(b.toInt()) / 500 + 1; for (k in 1..m) put(lat + a.toDouble() * k / m, lon + b.toDouble() * k / m); lat += a; lon += b }
                Ring(p.toFloatArray()) }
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
