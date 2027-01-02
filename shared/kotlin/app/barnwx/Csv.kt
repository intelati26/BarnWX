package app.barnwx

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Readings for a spreadsheet or another program: plain CSV, with names and units in the first line and values in the units shown in the app. One way only: to move or keep the readings there is the backup (see [Store]),
 * which holds exactly what is stored.
 */
object Csv {
    /** One line for every reading ([per] is null), or for every day, week, month or year. */
    enum class Lines(val label: String, val per: Highs.Per?, val file: String) { ALL("Every reading", null, "readings"), DAY("Each day", Highs.Per.DAY, "days"), WEEK("Each week", Highs.Per.WEEK, "weeks"), MONTH("Each month", Highs.Per.MONTH, "months"), YEAR("Each year", Highs.Per.YEAR, "years") }
    /** What Excel and LibreOffice can open, with the line of names. */
    const val SHEET = 1_048_576
    fun name(l: Lines, today: LocalDate) = "barnwx-${l.file}-$today.csv"

    /** Units and the app's own names without signs such as the degree's: Google Sheets took them apart (January 2027) although the file says how it is written. Names the user gave stay as they are. */
    private fun plain(s: String) = if (s == "\u00B0") "deg" else s.replace("\u00B0", "").replace('\u00B5', 'u').replace('\u2082', '2').replace('\u00B2', '2').replace('\u00B3', '3')
    /** A column's name, what its value is shown as, and the unit when [show] has none. */
    class Head(val name: String, val show: Show, val unit: String) { override fun toString() = plain(if (show == Show.PLAIN) unit else show.short + unit).let { if (it.isEmpty()) name else "$name ($it)" } }

    fun head(f: Field): Head {
        fun warm(n: String) = Head(n, Show.TEMP, "")
        fun damp(n: String) = Head(n, Show.PLAIN, "%")
        fun wind(n: String) = Head(n, Show.WIND, "")
        fun rain(n: String) = Head(n, Show.RAIN, "")
        fun air(n: String) = Head(n, Show.PRESS, "")
        fun dust(n: String) = Head(n, Show.PLAIN, "\u00B5g/m\u00B3")
        fun turn(n: String) = Head(n, Show.PLAIN, "\u00B0")
        fun gas(n: String) = Head(n, Show.PLAIN, "ppm")
        fun bare(n: String, unit: String = "") = Head(n, Show.PLAIN, unit)
        fun good(n: String) = bare("Battery, $n", "1 = good")
        fun dry(n: String) = bare("Battery, $n", "0 = good")
        fun each(l: List<Field>, kind: String, h: (String) -> Head): Head? = l.indexOf(f).let { if (it < 0) null else h(Names.of(kind, it + 1)) }
        return when (f) {
            Field.TEMP -> warm("Temperature"); Field.DEW -> warm("Dew point"); Field.FEELS -> warm("Feels like"); Field.RH -> damp("Humidity"); Field.WBGT -> warm("Heat stress, WBGT")
            Field.WIND -> wind("Wind speed"); Field.GUST -> wind("Wind gust"); Field.GMAX -> wind("Highest gust today"); Field.WIND2 -> wind("Wind speed, 2-minute mean"); Field.WIND10 -> wind("Wind speed, 10-minute mean")
            Field.DIR -> turn("Wind direction"); Field.DIR2 -> turn("Wind direction, 2-minute mean"); Field.DIR10 -> turn("Wind direction, 10-minute mean"); Field.GDIR -> turn("Direction of the gust")
            Field.PRES -> air("Pressure, sea level"); Field.PABS -> air("Pressure, absolute")
            Field.RRATE -> Head("Rain rate", Show.RAIN, "/h"); Field.RDAY -> rain("Rain today"); Field.REVENT -> rain("Rain, this event"); Field.R24 -> rain("Rain, 24 hours"); Field.RWEEK -> rain("Rain, this week"); Field.RMONTH -> rain("Rain, this month")
            Field.RYEAR -> rain("Rain, this year"); Field.RTOTAL -> rain("Rain, since the station was reset"); Field.RLAST -> bare("Last rain")
            Field.SOLAR -> bare("Solar radiation", "W/m\u00B2"); Field.UV -> bare("UV index")
            Field.LHOUR -> bare("Lightning strikes, last hour"); Field.LDAY -> bare("Lightning strikes today"); Field.LDIST -> Head("Distance of the last strike", Show.FAR, ""); Field.LTIME -> bare("Last strike")
            Field.TIN -> warm("Indoor temperature"); Field.RHIN -> damp("Indoor humidity"); Field.DEWIN -> warm("Indoor dew point"); Field.FEELSIN -> warm("Indoor feels like")
            Field.PM25 -> dust("Outdoor PM2.5"); Field.PM25D -> dust("Outdoor PM2.5, 24 hours"); Field.AQI -> bare("Outdoor AQI"); Field.AQID -> bare("Outdoor AQI, 24 hours")
            Field.PM25IN -> dust("Indoor PM2.5"); Field.PM25IND -> dust("Indoor PM2.5, 24 hours"); Field.PM10IN -> dust("Indoor PM10"); Field.PM10IND -> dust("Indoor PM10, 24 hours")
            Field.AQIN -> bare("Indoor AQI"); Field.AQIND -> bare("Indoor AQI, 24 hours"); Field.AQI10 -> bare("Indoor PM10 AQI"); Field.AQI10D -> bare("Indoor PM10 AQI, 24 hours")
            Field.PM25I -> dust("Indoor monitor PM2.5"); Field.PM25ID -> dust("Indoor monitor PM2.5, 24 hours"); Field.AQII -> bare("Indoor monitor AQI"); Field.AQIID -> bare("Indoor monitor AQI, 24 hours")
            Field.CO2 -> gas("Indoor CO2"); Field.CO2IND -> gas("Indoor CO2, 24 hours"); Field.CO2X -> gas("CO2 meter"); Field.TAIR -> warm("${Names.air} temperature"); Field.RHAIR -> damp("${Names.air} humidity")
            Field.GDD -> Head("Growing degree days", Show.DAYS, ""); Field.ETOS -> Head("Evapotranspiration, short crop", Show.RAIN, "/day"); Field.ETRS -> Head("Evapotranspiration, tall crop", Show.RAIN, "/day")
            Field.BOUT -> good("outdoor"); Field.BIN -> good("indoor"); Field.B25 -> good("PM2.5"); Field.B25IN -> good("indoor PM2.5"); Field.BCO2 -> good("CO2"); Field.BCELL -> good("cellular gateway"); Field.BLIGHT -> dry("lightning")
            else -> each(Field.T, "temp") { warm("$it temperature") } ?: each(Field.RHS, "temp") { damp("$it humidity") } ?: each(Field.DEWS, "temp") { warm("$it dew point") } ?: each(Field.FEELSS, "temp") { warm("$it feels like") } ?: each(Field.B, "temp", ::good)
                ?: each(Field.SOILT, "soil") { warm("$it temperature") } ?: each(Field.SOILM, "soil") { damp("$it moisture") } ?: each(Field.SOILC, "soil") { bare("$it tension", "cb") } ?: each(Field.BSOIL, "soil", ::good)
                ?: each(Field.LEAF, "leaf") { damp("$it wetness") } ?: each(Field.LEAK, "leak") { bare(it, "1 = leak, 2 = offline") } ?: each(Field.BLEAK, "leak", ::dry) ?: each(Field.RELAY, "relay") { bare(it, "1 = on") } ?: bare(f.ambient) }
    }

    /** Quoted where it holds a comma, a quote or a line's end. */
    fun cell(s: String) = if (s.any { it in ",\"\r\n" }) "\"${s.replace("\"", "\"\"").replace(Regex("[\r\n]+"), " ")}\"" else s
    private fun line(cells: List<String>) = cells.joinToString(",", postfix = "\r\n")
    /** The names, told apart where the user gave two sensors the same one. */
    private fun names(l: List<Pair<String, String>>): List<String> { val twice = l.groupingBy { it.first }.eachCount().filter { it.value > 1 }.keys; return l.map { (n, id) -> cell(if (n in twice) "$n, $id" else n) } }
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private fun at(t: Long, z: ZoneId) = Instant.ofEpochSecond(t).atZone(z).format(stamp)

    /** A stored whole number in the unit shown. In the unit it is stored in it is written exactly, otherwise with enough decimals to get back to it. */
    fun value(v: Long, f: Field, show: Show): String { val d = f.scale.toLong().toString().length - 1; val x = BigDecimal.valueOf(v, d)
        return if (show.kept) x.toPlainString() else BigDecimal(show.exact(x.toDouble())).setScale(d + if (show == Show.PRESS) 2 else 1, java.math.RoundingMode.HALF_UP).let { if (it.signum() == 0) it.abs() else it }.toPlainString() }

    /** The first day of [since], counted back from the last reading's; null for all time. */
    fun first(last: Long, since: Times.Since): LocalDate? = since.days?.let { Daily.dayOf(last, zone).minusDays(it - 1) }

    /** Writes the lines to [out], which is left open; returns how many there are without the names. */
    fun write(db: Db, lines: Lines, since: Times.Since, out: OutputStream): Int {
        val w = out.bufferedWriter(); val last = db.lastTime() ?: throw java.io.IOException("there are no readings yet")
        val day = first(last, since)?.let { if (lines.per == null) it else lines.per.start(it) }; val from = day?.atStartOfDay(zone)?.toEpochSecond() ?: Long.MIN_VALUE
        w.write("\uFEFF")          // so that Excel reads the names the user gave as they were typed
        // only the sensors that reported in that time
        val have = Store.columns(db.sql).let { h -> Field.entries.filter { it.col in h } }
        val fields = db.sql.query("SELECT ${have.joinToString(",") { "MAX(${it.col})" }} FROM obs WHERE t >= ?", from) { c -> c.next(); have.filterIndexed { i, _ -> !c.isNull(i) } }
        val n = if (lines.per == null) readings(db.sql, fields, from, w) else summary(db, fields.toSet(), lines.per, day, from, w)
        w.flush(); return n
    }

    private val gases = setOf(Field.CO2, Field.CO2IND, Field.CO2X)
    private const val PART = 5000
    private fun readings(db: Sql, fields: List<Field>, from: Long, w: java.io.Writer): Int {
        val heads = fields.map(::head); w.write(line(listOf("Local time", "UTC time") + names(heads.mapIndexed { i, h -> h.toString() to fields[i].ambient })))
        // a part at a time, as in a backup: nothing else can use the database while a query is open
        var n = 0; var next = from; val times = setOf(Field.RLAST, Field.LTIME); val b = StringBuilder()
        do { val had = n; db.query("SELECT t${fields.joinToString("") { ",${it.col}" }} FROM obs WHERE t >= ? ORDER BY t LIMIT $PART", next) { c -> while (c.next()) { val t = c.getLong(0); next = t + 1; n++
            b.setLength(0); b.append(at(t, zone)).append(',').append(at(t, ZoneOffset.UTC))
            fields.forEachIndexed { i, f -> b.append(','); if (!c.isNull(i + 1)) c.getLong(i + 1).let { v -> b.append(if (f in times) (if (v > 0) at(v, zone) else "") else value(v, f, heads[i].show)) } }
            w.write(b.append("\r\n").toString()) } } } while (n - had == PART)
        return n
    }

    /** What Days, Highs shows, for every sensor side by side. */
    private fun summary(db: Db, seen: Set<Field>, per: Highs.Per, day: LocalDate?, from: Long, w: java.io.Writer): Int {
        val days = db.days().filter { day == null || it.date >= day }; val count = days.groupBy { per.start(it.date) }.mapValues { (_, l) -> if (per == Highs.Per.DAY) l.sumOf { it.n } else l.size }.toSortedMap()
        val names = ArrayList<Pair<String, String>>(); val cols = ArrayList<Map<LocalDate, String>>()
        for (s in Highs.senses(seen)) {
            val all = Highs.by(Highs.days(db.sql, s, days, from), per); if (all.isEmpty()) continue
            fun add(what: String, more: Int = 0, v: (Highs.High) -> Float) { names += "${Highs.name(s).let { if (s.field in gases) plain(it) else it }}, $what${plain(s.tag).let { if (it.isEmpty()) "" else " ($it)" }}" to s.key; cols += all.associate { x -> x.from to v(x).let { if (it.isNaN()) "" else num(s.show.to(it), s.show.dec(s.dec) + more) } } }
            when (Highs.shape(s)) { Highs.Shape.SUM -> add("total") { it.sum }; Highs.Shape.NEAR -> add("nearest") { it.lo }; Highs.Shape.TOP -> add("high") { it.hi }; Highs.Shape.RANGE -> { add("low") { it.lo }; add("high") { it.hi } } }
            if (Highs.averaged(s)) add("mean", 1) { it.mean } }
        w.write(line(listOf(if (per == Highs.Per.WEEK) "Week from" else per.label, if (per == Highs.Per.DAY) "Readings" else "Days with readings") + names(names)))
        count.forEach { (d, n) -> w.write(line(listOf(when (per) { Highs.Per.MONTH -> "$d".take(7); Highs.Per.YEAR -> "${d.year}"; else -> "$d" }, "$n") + cols.map { it[d] ?: "" })) }
        return count.size
    }

    /** Reads a file just written to its end; returns its lines without the names. */
    fun check(input: InputStream): Int { var n = -1; val b = ByteArray(1 shl 16); while (true) { val k = input.read(b); if (k < 0) break; for (i in 0 until k) if (b[i] == '\n'.code.toByte()) n++ }; if (n < 0) throw java.io.EOFException(); return n }
}

/** Settings: what goes into the CSV file, and where it goes. */
@Composable
fun CsvChoice(db: Db) {
    val c = look(); val scope = rememberCoroutineScope(); var busy by remember { mutableStateOf(false) }; var said by remember { mutableStateOf("") }
    var lines by rememberSaveable { mutableStateOf(Csv.Lines.ALL) }; var since by rememberSaveable { mutableStateOf(Times.Since.MONTH) }
    fun work(done: String, block: () -> Int) { busy = true; said = "Writing the file"
        scope.launch { said = withContext(Dispatchers.IO) { runCatching { block().let { n -> "$done $n ${if (n == 1) "line" else "lines"}" + if (n >= Csv.SHEET) ". That is more than a spreadsheet can open, ${Csv.SHEET}: choose a shorter time" else "" } }.getOrElse { "Failed: ${it.why}" } }; busy = false } }
    val files = rememberFiles(csv = true, onOpen = {}, onSave = { to -> val l = lines; val s = since; work("Saved") { try {
        val n = to.write().use { Csv.write(db, l, s, it) }; val back = try { to.read() } catch (e: Exception) { null }
        if (back != null && back.use { Csv.check(it) } != n) throw java.io.IOException("the file was written but does not read back whole. Save it again, or somewhere else")
        to.keep(); n } catch (e: Throwable) { to.drop(); throw e } } })
    Text("For a spreadsheet or another program, in the units chosen here. It cannot be imported again: that is what a backup is for.", color = c.soft, fontSize = 13.sp)
    Scroller { Csv.Lines.entries.forEach { Choice(it.label, it == lines) { lines = it; said = "" } } }
    Scroller { Times.Since.entries.forEach { Choice(it.label, it == since) { since = it; said = "" } } }
    Text(if (lines == Csv.Lines.ALL) "All sensors side by side, with local and UTC time." else "The low, high and mean of every sensor, and the total of rain and lightning strikes.", color = c.soft, fontSize = 12.sp)
    val name = { Csv.name(lines, LocalDate.now(zone)) }
    files.share?.let { share -> Button({ val l = lines; val s = since; work("Ready to share:") { share(name()) { Csv.write(db, l, s, it) } } }, enabled = !busy) { Text("Share CSV") } }
    Button({ files.save(name()) }, enabled = !busy) { Text("Save CSV to a file") }
    if (said.isNotEmpty()) Text(said, color = c.ink, fontSize = 14.sp)
}
