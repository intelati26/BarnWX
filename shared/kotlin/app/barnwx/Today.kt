package app.barnwx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.*
import java.net.HttpURLConnection
import java.net.URI
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import kotlin.math.*

/** Rain rate in inches an hour around a point, row by row from the north-west corner; negative where no radar sees. [lat] and [lon] step 0.01 degree. */
class RainSquare(val t: Long, val rows: Int, val cols: Int, val rate: FloatArray, private val milesX: Float) {
    operator fun get(r: Int, c: Int) = rate[r * cols + c]
    val here get() = this[rows / 2, cols / 2]
    val wide get() = cols * milesX; val tall get() = rows * MILES_Y
    fun x(c: Int) = (c - cols / 2) * milesX
    fun y(r: Int) = (rows / 2 - r) * MILES_Y
    /** Miles and direction to the closest rain worth calling rain, null when the square has none. */
    val nearest: Pair<Float, Float>? by lazy {
        var best = Float.MAX_VALUE; var way = 0f
        for (r in 0 until rows) for (c in 0 until cols) if (this[r, c] >= WET) { val d = hypot(x(c), y(r)); if (d < best && d <= 60f) { best = d; way = (Math.toDegrees(atan2(x(c), y(r)).toDouble()).toFloat() + 360) % 360 } }
        if (best == Float.MAX_VALUE) null else best to way
    }
    companion object { const val WET = 0.01f; const val MILES_Y = 0.691f }
}

/**
 * The one page that looks past the station: radar rain around it, and the National Weather Service's HeatRisk for today, with Alerts and Forecast beside them.
 * Radar and HeatRisk come as files for the whole country and the part around the station is cut out here, so for those its position is sent nowhere. It is asked from Ambient once per run and kept in memory only.
 */
object Today {
    private const val ON = "today_on"
    private const val HALF = 60.0                    // miles from the station to the edge of the square
    var on by mutableStateOf(false)
        private set
    var rain by mutableStateOf<RainSquare?>(null)
        private set
    var heat by mutableStateOf<Int?>(null)
        internal set
    var said by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    private var spot: Pair<Double, Double>? = null
    private var asked = 0L; private var heatAsked = 0L; private var heatDay: LocalDate? = null

    var open by mutableStateOf(false)
        private set
    fun load(db: Sql) { on = Settings.get(db, ON) == "yes"; open = Settings.get(db, "today_open") == "yes"; Alerts.load(db); Forecast.load(db) }
    /** The station is another: nothing found for the old place holds. */
    fun moved() { spot = null; asked = 0; heatAsked = 0; heatDay = null; heat = null; rain = null; said = "" }
    /** For the widget's background update, where nothing has been loaded. */
    fun wanted(db: Sql) = Settings.get(db, ON) == "yes"
    fun open(db: Sql, yes: Boolean) { Settings.set(db, "today_open", if (yes) "yes" else "no"); open = yes }
    fun turn(db: Sql, yes: Boolean) { if (yes) { Settings.set(db, ON, "yes"); open(db, true) } else Settings.remove(db, ON); on = yes }

    /** Runs while the card can be seen: every 10 minutes, and sooner when Refresh brought a new reading. */
    @Composable
    fun Keep(db: Sql) {
        val owner = LocalLifecycleOwner.current
        LaunchedEffect(db, Live.latest?.first, owner) { owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = System.currentTimeMillis() / 1000
                if (now - asked >= 120) { asked = now; busy = true; try { update(db, now) } finally { busy = false } }
                delay(600_000)
            }
        } }
    }

    /** Asks again at the next chance, whenever that was last done. */
    fun again() { asked = 0 }

    private suspend fun update(db: Sql, now: Long) {
        var wrong = ""
        // the parts do not depend on each other: one that fails leaves the others alone
        suspend fun part(name: String, block: suspend () -> Unit) {
            try { block() } catch (e: IOException) { if (wrong.isEmpty()) wrong = "$name not updated: ${e.why}" } catch (e: RuntimeException) { if (e is kotlinx.coroutines.CancellationException) throw e; if (wrong.isEmpty()) wrong = "$name not updated: the answer could not be read" }
        }
        val at = spot ?: try { Live.position(db) } catch (e: IOException) { said = "Not updated: ${e.why}"; return }
        if (at == null) { said = "Ambient gave no position for the station"; return }
        spot = at; val (lat, lon) = at
        part("Alerts") { withContext(Dispatchers.IO) { Alerts.update(db, lat, lon, ::fetch) } }
        part("Forecast") { Forecast.update(db, now, { at }, ::fetch) }
        part("HeatRisk") {
            val today = Daily.dayOf(now, zone)
            if (heatDay != today || now - heatAsked > 6 * 3600) {
                if (heatDay != today) heat = null
                val got = withContext(Dispatchers.IO) {
                    val root = "https://www.wpc.ncep.noaa.gov/heatrisk/data"
                    val days = fetch("$root/FileTimes.json").use { Json.parseToJsonElement(it.reader().readText()).jsonObject["valid_heatrisk"]!!.jsonObject }
                    val k = days.entries.firstOrNull { runCatching { LocalDate.parse(it.value.jsonPrimitive.content, DateTimeFormatter.ofPattern("M/d/yyyy")) }.getOrNull() == today }?.key?.toIntOrNull()
                    k?.let { n -> fetch("$root/HeatRisk_$n.tif").use { heat(it.readBytes(), lat, lon) } }
                }
                heat = got; heatDay = today; heatAsked = now
            }
        }
        part("Radar") {
            val file = withContext(Dispatchers.IO) { newest(now) } ?: throw IOException("no file in the last half hour")
            if (file != have) { rain = withContext(Dispatchers.IO) { fetch("$BUCKET/$file").use { rain(it, lat, lon) } }; have = file }
            if (rain == null) wrong = "The radar mosaic does not reach here"
        }
        said = wrong
    }

    // NOAA's open data on Amazon: the same files as its own server at the same time, and built for many readers
    private const val BUCKET = "https://noaa-mrms-pds.s3.amazonaws.com"
    private var have: String? = null
    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd/'MRMS_PrecipRate_00.00_'yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)

    /** The name of the latest rain rate file, one every 2 minutes. Names sort by time, so the list starts half an hour back and also runs past midnight. */
    fun newest(now: Long): String? = fetch("$BUCKET/?list-type=2&prefix=CONUS/PrecipRate_00.00/&start-after=CONUS/PrecipRate_00.00/${stamp.format(java.time.Instant.ofEpochSecond(now - 1800))}").use { b ->
        Regex("<Key>([^<]+\\.grib2\\.gz)</Key>").findAll(b.reader().readText()).lastOrNull()?.groupValues?.get(1)
    }

    fun fetch(url: String): InputStream {
        try {
            val c = URI(url).toURL().openConnection() as HttpURLConnection
            c.connectTimeout = 15_000; c.readTimeout = 30_000; c.setRequestProperty("User-Agent", "weather-app")
            if (c.responseCode != 200) { c.disconnect(); throw IOException("the weather service answered with error ${c.responseCode}") }
            return BufferedInputStream(c.inputStream, 1 shl 16)
        } catch (e: java.net.UnknownHostException) { throw IOException("no connection") } catch (e: java.net.SocketTimeoutException) { throw IOException("the weather service took too long") }
    }

    private const val MOST = 100f                    // inches, in an hour or a day: more than has ever fallen
    private fun broken() = IOException("the file arrived damaged")

    /** Cuts the square out of an MRMS file (GRIB2 holding a gray PNG, of 16 bits, or 8 when no rain in the country is heavy) as it streams in: a row at a time, stopping after the last one needed. */
    fun rain(gz: InputStream, lat: Double, lon: Double): RainSquare? {
        val s = DataInputStream(BufferedInputStream(GZIPInputStream(gz, 1 shl 16), 1 shl 16))
        val head = ByteArray(16); s.readFully(head); if (String(head, 0, 4, Charsets.US_ASCII) != "GRIB") throw IOException("this is not a radar file")
        var t = 0L; var nx = 0; var ny = 0; var top = 0.0; var west = 0.0; var ref = 0f; var bin = 0; var dec = 0; var bits = 0
        while (true) {
            val n = s.readInt(); val id = s.readUnsignedByte()
            if (id == 7) break
            if (n !in 5..100_000) throw broken()
            val b = ByteArray(n - 5); s.readFully(b); val d = DataInputStream(ByteArrayInputStream(b))
            fun skip(k: Int) { d.skipBytes(k) }
            fun signed(v: Int, bits: Int) = if (v ushr (bits - 1) == 1) -(v and ((1 shl (bits - 1)) - 1)) else v
            when (id) {
                1 -> { skip(7); t = LocalDateTime.of(d.readUnsignedShort(), d.readUnsignedByte(), d.readUnsignedByte(), d.readUnsignedByte(), d.readUnsignedByte(), d.readUnsignedByte()).toEpochSecond(ZoneOffset.UTC) }
                3 -> { skip(25); nx = d.readInt(); ny = d.readInt(); skip(8); top = d.readInt() / 1e6; west = d.readInt() / 1e6 - 360; skip(9); val dx = d.readInt(); val dy = d.readInt()
                    if (dx != 10000 || dy != 10000 || d.readUnsignedByte() != 0) throw IOException("the radar file has a new layout") }
                5 -> { skip(4); if (d.readUnsignedShort() != 41) throw IOException("the radar file has a new layout"); ref = d.readFloat(); bin = signed(d.readUnsignedShort(), 16); dec = signed(d.readUnsignedShort(), 16); bits = d.readUnsignedByte(); if (bits !in intArrayOf(1, 2, 4, 8, 16)) throw IOException("the radar file has a new layout") }
            }
        }
        if (nx !in 1..20_000 || ny !in 1..20_000 || bits == 0) throw broken()
        val row = ((top - lat) / 0.01).roundToInt(); val col = ((lon - west) / 0.01).roundToInt()
        val mx = 0.6917f * cos(Math.toRadians(lat)).toFloat(); val hy = (HALF / RainSquare.MILES_Y).roundToInt(); val hx = (HALF / mx).roundToInt()
        if (row !in 0 until ny || col !in 0 until nx) return null
        val rows = 2 * hy + 1; val cols = 2 * hx + 1; val out = FloatArray(rows * cols) { -1f }
        val scale = 2.0.pow(bin) / 10.0.pow(dec); val base = ref / 10.0.pow(dec)
        s.skipBytes(8)                                                     // the PNG signature; its header is checked, the rest is one compressed stream over several pieces
        if (s.readInt() != 13) throw broken(); s.readInt(); val h = ByteArray(13); s.readFully(h); s.readInt()
        java.nio.ByteBuffer.wrap(h).let { if (it.getInt(0) != nx || it.getInt(4) != ny) throw broken() }
        if (h[8].toInt() != bits || h[9].toInt() != 0 || h[12].toInt() != 0) throw IOException("the radar file has a new layout")
        val data = Pieces(s); val z = DataInputStream(InflaterInputStream(data, java.util.zip.Inflater(), 1 shl 15)); val w = (nx * bits + 7) / 8; val px = maxOf(1, bits / 8)          // bytes in a row, and between a value and the one before it
        var cur = ByteArray(w); var up = ByteArray(w)
        for (y in 0..min(ny - 1, row + hy)) {
            val f = z.readUnsignedByte(); z.readFully(cur)
            when (f) {
                0 -> {}
                1 -> for (i in px until w) cur[i] = (cur[i] + cur[i - px]).toByte()
                2 -> for (i in 0 until w) cur[i] = (cur[i] + up[i]).toByte()
                3 -> for (i in 0 until w) cur[i] = (cur[i] + (((if (i >= px) cur[i - px].toInt() and 255 else 0) + (up[i].toInt() and 255)) shr 1)).toByte()
                4 -> for (i in 0 until w) { val a = if (i >= px) cur[i - px].toInt() and 255 else 0; val b = up[i].toInt() and 255; val c = if (i >= px) up[i - px].toInt() and 255 else 0
                    val p = a + b - c; val pa = abs(p - a); val pb = abs(p - b); val pc = abs(p - c); cur[i] = (cur[i] + if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c).toByte() }
                else -> throw broken()
            }
            val r = y - (row - hy)
            if (r >= 0) for (c in 0 until cols) { val x = col - hx + c; if (x in 0 until nx) { val v = if (bits == 16) ((cur[2 * x].toInt() and 255) shl 8) or (cur[2 * x + 1].toInt() and 255) else { val at = x * bits; ((cur[at / 8].toInt() and 255) shr (8 - bits - at % 8)) and ((1 shl bits) - 1) }; out[r * cols + c] = ((base + v * scale) / 25.4).toFloat() } }
            val k = up; up = cur; cur = k
        }
        data.finish()
        if (out.any { it > MOST }) throw broken()
        return RainSquare(t, rows, cols, out, mx)
    }

    /** The data pieces (IDAT) of a PNG as one stream. Each ends with a checksum, so a damaged one is not taken for rain. */
    private class Pieces(private val s: DataInputStream) : InputStream() {
        private var left = 0; private var end = false; private val sum = java.util.zip.CRC32(); private var open = false
        private fun close1() { if (open && s.readInt() != sum.value.toInt()) throw broken(); open = false }
        private fun more(): Boolean {
            while (left == 0 && !end) { close1(); left = s.readInt(); val kind = s.readInt(); if (left < 0) throw broken(); if (kind == 0x49454E44) { end = true; left = 0 } else if (kind == 0x49444154) { sum.reset(); for (k in 3 downTo 0) sum.update(kind shr (8 * k)); open = true } else { val n = left + 4; if (s.skipBytes(n) != n) throw java.io.EOFException(); left = 0 } }
            return !end
        }
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 1) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, off: Int, len: Int): Int { if (len == 0) return 0; if (!more()) return -1; val n = s.read(b, off, min(len, left)); if (n < 0) throw java.io.EOFException(); sum.update(b, off, n); left -= n; return n }
        /** To the end of the piece being read, for its checksum. */
        fun finish() { val b = ByteArray(4096); while (left > 0) read(b, 0, b.size); close1() }
    }

    /** The HeatRisk level, 0 to 4, at a point of the national map (a tiled GeoTIFF in latitude and longitude); null outside it. Only the tile that holds the point is unpacked. */
    fun heat(b: ByteArray, lat: Double, lon: Double): Int? {
        val d = java.nio.ByteBuffer.wrap(b).order(if (b[0] == 'I'.code.toByte()) java.nio.ByteOrder.LITTLE_ENDIAN else java.nio.ByteOrder.BIG_ENDIAN)
        val at = d.getInt(4); val tags = HashMap<Int, Pair<Int, Int>>(); val where = HashMap<Int, Int>()
        for (k in 0 until d.getShort(at).toInt()) { val e = at + 2 + 12 * k; val id = d.getShort(e).toInt() and 65535; tags[id] = (d.getShort(e + 2).toInt()) to d.getInt(e + 4); where[id] = e + 8 }
        fun whole(id: Int, i: Int = 0): Int { val (type, n) = tags[id] ?: throw IOException("the HeatRisk map has a new layout"); val size = if (type == 3) 2 else 4; val p = (if (n * size <= 4) where[id]!! else d.getInt(where[id]!!)) + i * size; return if (type == 3) d.getShort(p).toInt() and 65535 else d.getInt(p) }
        fun real(id: Int, i: Int) = d.getDouble(d.getInt((where[id] ?: throw IOException("the HeatRisk map has a new layout"))) + 8 * i)
        if (whole(259) != 5 || whole(258) != 8 || (317 in tags && whole(317) != 1) || abs(real(33922, 3)) > 180) throw IOException("the HeatRisk map has a new layout")
        val x = floor((lon - real(33922, 3)) / real(33550, 0)).toInt(); val y = floor((real(33922, 4) - lat) / real(33550, 1)).toInt()
        val wide = whole(256); if (x !in 0 until wide || y !in 0 until whole(257)) return null
        val tw = whole(322); val th = whole(323); if (tw !in 1..4096 || th !in 1..4096) throw broken(); val k = y / th * ((wide + tw - 1) / tw) + x / tw
        val tile = lzw(b, whole(324, k), whole(325, k), tw * th)
        if (tile.any { it.toInt() !in 0..5 }) throw broken()
        return (tile[y % th * tw + x % tw].toInt() and 255).takeIf { it in 0..4 }
    }

    private fun lzw(b: ByteArray, from: Int, n: Int, size: Int): ByteArray {
        val out = ByteArray(size); var o = 0; val start = IntArray(4097); val len = IntArray(4097); var next = 258; var bits = 9; var hold = 0; var have = 0; var prevAt = -1; var prevLen = 0; var p = from
        while (o < size && p < from + n || have >= bits) {
            while (have < bits && p < from + n) { hold = (hold shl 8) or (b[p++].toInt() and 255); have += 8 }
            if (have < bits) break
            val code = (hold ushr (have - bits)) and ((1 shl bits) - 1); have -= bits; hold = hold and ((1 shl have) - 1)
            if (code == 257) break
            if (code == 256) { next = 258; bits = 9; prevAt = -1; continue }
            val at = o
            if (code < 256) { if (o < size) out[o++] = code.toByte() }
            else if (code < next) for (i in 0 until len[code]) { if (o < size) out[o++] = out[start[code] + i] }
            else for (i in 0..prevLen) if (o < size) out[o++] = out[if (i < prevLen) prevAt + i else prevAt]
            if (prevAt >= 0 && next < 4096) { start[next] = prevAt; len[next] = prevLen + 1; next++ }          // the entry before it plus the first byte of this one, which follows it in [out]
            if (code > next) throw broken()
            prevAt = at; prevLen = o - at; bits = if (next >= 2047) 12 else if (next >= 1023) 11 else if (next >= 511) 10 else 9
        }
        return out
    }
}

private val steps = listOf(0.01f to Color(0xFF9CCBF5), 0.1f to Color(0xFF4A9BE8), 0.25f to Color(0xFF1F5FB8), 0.5f to Color(0xFFF2B134), 1f to Color(0xFFE8641B), 2f to Color(0xFFB3261E))
private val heatColors = listOf(Color(0xFFE8F9E7), Color(0xFFF4F257), Color(0xFFF69632), Color(0xFFE22F33), Color(0xFF7A0E7F))          // as in the map file
private val heatWords = listOf("little to none", "minor", "moderate", "major", "extreme")

@Composable
fun TodayCard(db: Sql, here: Readings) {
    val c = look()
    if (!Today.on) {
        Card(Modifier.clickable { Today.turn(db, true) }) {
            Text("Show today's forecast, alerts, radar and HeatRisk", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text("High, low and chance of rain, snow and lightning, cold and heat alerts, rain within ${Show.FAR.words(60f)} and HeatRisk. Downloads about 1.5 MB every 10 minutes while this page is open. The forecast and alerts need your forecast square and weather zone, found once at weather.gov from your location rounded to about ${Show.FAR.words(7f)}; nothing else gets it. The home screen widget shows the forecast too.", color = c.soft, fontSize = 12.sp)
        }
        return
    }
    Today.Keep(db)
    val r = Today.rain; val near = r?.nearest; val risk = Today.heat
    // closed, the card is two lines in the day's color; open, it adds the radar and the scale
    val now by produceState(System.currentTimeMillis() / 1000) { while (true) { delay(60_000); value = System.currentTimeMillis() / 1000 } }
    val bolt = remember(here, now) { here.bolt(now) }
    val alerts = Alerts.today(now); val top = alerts.firstOrNull()
    val tint = if (top != null && top.rank >= (risk ?: 0)) top.color else if (risk != null && risk > 0) heatColors[risk] else null
    Card(Modifier.clickable { Today.open(db, !Today.open) }, tint?.copy(alpha = if (isDark()) 0.38f else 0.28f) ?: Color.Transparent) {
        alerts.forEach { AlertLine(it, here, now) }
        if (alerts.isNotEmpty()) Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val two = Forecast.next(now)
                if (two.isNotEmpty()) { val start = Daily.dayOf(now, zone).atStartOfDay(zone).toEpochSecond(); val v = here[Field.TEMP]; val seen = here.t.indices.filter { here.t[it] >= start && !v[it].isNaN() }.maxOfOrNull { v[it] } ?: Float.NaN
                    Text(Forecast.temps(two, now, seen), color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium); Text(Forecast.chance(two, now) ?: "", color = c.ink, fontSize = 14.sp)
                    Forecast.lightning(two, now)?.let { Text(it, color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium) } }
                if (risk != null) Text("HeatRisk today: ${heatWords[risk]}, $risk of 4", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(if (r == null) (if (Today.busy) "Fetching the radar" else "Radar") else if (r.here < 0) "No radar sees this spot" else if (r.here >= RainSquare.WET) "Rain or snow here, ${Show.RAIN(r.here, 2)}/h" else if (near == null) "No rain or snow within ${Show.FAR.words(60f)}" else "Nearest rain or snow ${Show.FAR(near.first)} ${compass(near.second)}",
                    color = c.ink, fontSize = 14.sp)
                bolt?.let { Text("Lightning ${Show.FAR(it.near)} away at ${clockTime(it.t)}" + if (it.count > 1) ", ${it.count} strikes in the last hour" else "", color = c.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
            }
            Text(if (Today.open) "Less" else "More", color = c.soft, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 8.dp))
        }
        if (Today.said.isNotEmpty()) Text(Today.said, color = c.s2, fontSize = 12.sp)
        if (Today.open) {
            if (risk != null) HeatRisk(risk)
            if (r != null) {
                Text("Radar estimate at ${clockTime(r.t)}, your station in the middle", color = c.soft, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                Radar(r, bolt?.near, Modifier.align(Alignment.CenterHorizontally).padding(vertical = 6.dp).widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1f))
                if (bolt != null && bolt.near <= 60f) Text("Dashed ring: how far the nearest lightning was. Your detector gives no direction.", color = c.soft, fontSize = 11.sp)
                Row(verticalAlignment = Alignment.CenterVertically) { steps.forEach { (v, col) -> Canvas(Modifier.size(9.dp)) { drawRect(col) }; Text(" ${if (Units.metric) num(Show.RAIN.to(v), if (v < 0.1f) 1 else 0) else if (v < 0.1f) "0.01" else num(v, if (v == 0.25f) 2 else if (v < 1f) 1 else 0)}  ", color = c.soft, fontSize = 10.sp, maxLines = 1) }; Text("${Show.RAIN.short}/h", color = c.soft, fontSize = 10.sp) }
            }
            Alerts.zone?.let { Text("Alerts are for the National Weather Service zone ${it.name}. Change it in Settings.", color = c.soft, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp)) }
            Text("Turn off the forecast, alerts, radar and HeatRisk", color = c.soft, fontSize = 13.sp, modifier = Modifier.clickable { Today.turn(db, false) }.padding(vertical = 8.dp))
        }
    }
}

/** The nearest strike the station's own detector reported in the last hour, and how many it counted. */
class Bolt(val near: Float, val t: Long, val count: Int)
fun Readings.bolt(now: Long): Bolt? {
    val q = (0 until size).filter { t[it] > now - 3600 && t[it] <= now + 300 && strikes[it] > 0f }
    val i = q.filter { !strikeDist[it].isNaN() }.minByOrNull { strikeDist[it] } ?: return null
    return Bolt(strikeDist[i], t[i], q.sumOf { strikes[it].toInt() })
}

/** The five levels in the National Weather Service's own colors, today's one raised and numbered. */
@Composable
fun HeatRisk(level: Int) {
    val c = look()
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            heatColors.forEachIndexed { k, col -> Box(Modifier.weight(1f).height(if (k == level) 20.dp else 8.dp).align(Alignment.Bottom).background(col, RoundedCornerShape(3.dp)).border(0.5.dp, c.mute, RoundedCornerShape(3.dp)), contentAlignment = Alignment.Center) {
                if (k == level) Text("$k", color = if (k >= 3) Color.White else Color.Black, fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold) } }
        }
        Text("National Weather Service forecast for the whole day", color = c.soft, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
private fun Radar(r: RainSquare, bolt: Float?, modifier: Modifier) {
    val c = look(); val measurer = rememberTextMeasurer(); val style = TextStyle(fontSize = 10.sp, color = c.soft)
    Canvas(modifier) {
        val px = size.width / 120f; val m = Offset(size.width / 2, size.height / 2); val cw = r.wide / r.cols * px; val ch = r.tall / r.rows * px
        clipRect {
            drawRect(c.page)
            for (y in 0 until r.rows) { var x = 0
                while (x < r.cols) {
                    val v = r[y, x]; val col = if (v < 0) c.grid else steps.lastOrNull { v >= it.first }?.second; var e = x + 1
                    while (e < r.cols && (if (r[y, e] < 0) c.grid else steps.lastOrNull { r[y, e] >= it.first }?.second) == col) e++
                    if (col != null) drawRect(col, Offset(m.x + (r.x(x)) * px - cw / 2, m.y - r.y(y) * px - ch / 2), Size(cw * (e - x) + 0.5f, ch + 0.5f))
                    x = e
                } }
            for (s in if (Units.km) listOf(30, 60, 90) else listOf(20, 40, 60)) { val d = Show.FAR.back(s.toFloat()); drawCircle(c.soft.copy(alpha = 0.5f), d * px, m, style = Stroke(1.dp.toPx())); val t = measurer.measure("$s${Show.FAR.unit}", style); drawText(t, topLeft = Offset(m.x + 3.dp.toPx(), m.y - d * px + 1.dp.toPx())) }
            if (bolt != null) drawCircle(c.ink, maxOf(bolt, 1f) * px, m, style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))))
            drawCircle(c.card, 5.dp.toPx(), m); drawCircle(c.ink, 3.5.dp.toPx(), m)
        }
    }
}
