package app.barnwx

import androidx.compose.runtime.mutableStateMapOf
import kotlin.math.abs

/** What the user calls each numbered sensor ("temp1", "soil3") and the thermometer in the indoor air sensor; kept as settings, so they are in backups. */
object Names {
    const val AIR = "tair"
    private val given = mutableStateMapOf<String, String>()
    private val kinds = listOf("temp" to "Sensor", "soil" to "Soil", "leaf" to "Leaf", "leak" to "Leak", "relay" to "Relay")
    fun load(db: Sql) {
        val now = kinds.flatMap { (k, _) -> (1..10).map { "$k$it" } }.plus(AIR).mapNotNull { id -> Settings.get(db, "name_$id")?.let { id to it } }.toMap()
        given.keys.retainAll(now.keys); given.putAll(now)
    }
    fun set(db: Sql, id: String, name: String) {
        if (name.isBlank()) { given.remove(id); Settings.remove(db, "name_$id") } else { given[id] = name; Settings.set(db, "name_$id", name) }
    }
    fun given(id: String) = given[id] ?: ""
    fun plain(id: String) = if (id == AIR) "Air sensor" else id.trimEnd { it.isDigit() }.let { k -> "${kinds.first { it.first == k }.second} ${id.removePrefix(k)}" }
    /** [n] counts from 1. */
    fun of(kind: String, n: Int) = given["$kind$n"]?.ifBlank { null } ?: plain("$kind$n")
    val air get() = given[AIR]?.ifBlank { null } ?: plain(AIR)
    /** The sensors among [seen] that can be named. */
    fun ids(seen: Set<Field>): List<String> = buildList {
        for (n in 1..10) if (listOf(Field.T, Field.RHS).any { it[n - 1] in seen }) add("temp$n")
        for (n in 1..10) if (listOf(Field.SOILM, Field.SOILT, Field.SOILC).any { it.getOrNull(n - 1) in seen }) add("soil$n")
        for ((kind, list) in listOf("leaf" to Field.LEAF, "leak" to Field.LEAK, "relay" to Field.RELAY)) list.forEachIndexed { i, f -> if (f in seen) add("$kind${i + 1}") }
        if (Field.TAIR in seen || Field.RHAIR in seen) add(AIR)
    }
}

/** Which of the sensors that can be anywhere are inside the house: the numbered temperature ones ("temp1") and the CO2 meter. Outdoors unless the user says otherwise; kept as settings. */
object Places {
    const val METER = "co2x"; const val CARBON = "co2"
    private val all = (1..10).map { "temp$it" } + METER
    private val inside = mutableStateMapOf<String, Boolean>()
    private val owner = (1..10).flatMap { n -> listOf(Field.T, Field.RHS, Field.DEWS, Field.FEELSS).map { it[n - 1] to "temp$n" } }.toMap() + (Field.CO2X to METER)
    fun load(db: Sql) { val now = all.mapNotNull { id -> Settings.get(db, "place_$id")?.let { id to (it == "in") } }.toMap(); inside.keys.retainAll(now.keys); inside.putAll(now) }
    fun set(db: Sql, id: String, indoors: Boolean) { inside[id] = indoors; Settings.set(db, "place_$id", if (indoors) "in" else "out") }
    fun indoors(id: String) = inside[id] == true
    fun indoors(f: Field) = f in Field.INDOOR || owner[f]?.let { indoors(it) } == true
    /** The ones among [seen] the user can place. */
    fun ids(seen: Set<Field>) = all.filter { id -> owner.any { (f, o) -> o == id && f in seen } }
    /** Whether a front tile is about indoors. */
    fun tile(key: String) = key == "in" || key == "airin" || key == CARBON || key == Names.AIR || indoors(key) || Own.indoors(key)
}

/** Wind speed: the reading itself, or an average where a station sends only that. */
private val speeds = listOf(Field.WIND, Field.WIND2, Field.WIND10)

private fun s(label: String, slot: Int, f: Field, mark: Mark = Mark.LINE) = Series(label, slotColor(slot), mark, f) { it[f] }
private fun Readings.has(f: Field) = !last(f).isNaN()
/** Beside an air graph: the air quality [index], where there is one, and the [mean] of 24 hours, which is what most of its limits are for. */
private fun airNote(r: Readings, index: Field?, mean: Field, dec: Int = 1): String? = listOfNotNull(index?.takeIf { r.has(it) }?.let { "AQI ${r.last(it).toInt()}" }, mean.takeIf { r.has(it) }?.let { "24 h mean ${num(r.last(it), dec)}" }).joinToString().ifEmpty { null }
/** The mean of the 24 hours before each reading, as the station's maker sends it. The same gray on every air graph. */
private fun day(f: Field) = Series("24 h mean", { it.soft }, need = f, extra = true, noted = true) { it[f] }
private val leakWords = listOf("OK", "leak", "offline"); private val switchWords = listOf("off", "on")

/**
 * The charts for a station that has the sensors in [seen], in order. Each belongs to the front tiles named in its [Panel.tiles].
 * Colors go to a series for good, whichever others are there.
 */
fun panels(seen: Set<Field>, today: java.time.LocalDate? = null): List<Panel> {
    val out = ArrayList<Panel>()
    fun add(id: String, title: String, show: Show, unit: String, dec: Int, tiles: String, vararg series: Series, from: Float? = null, to: Float? = null, least: Float = 1f,
            direction: Boolean = false, hideWhenEmpty: Boolean = false, words: List<String>? = null, band: ((java.time.LocalDate) -> Pair<Float, Float>)? = null, limits: List<Limit> = emptyList(), note: (Readings) -> String? = { null }) {
        val q = series.filter { it.need in seen }
        if (q.isNotEmpty()) out += Panel(id, title, show, unit, dec, q, tiles.split(' '), from, to, least, direction, hideWhenEmpty, words, note, band, limits)
    }
    val warm = Show.TEMP; val F = warm.short
    val usual = Climate.normals; val newest = Area.last          // read here, so that the graph is drawn again when there are more hours
    add("temp", "Temperature", warm, F, 1, "temp", s("Temperature", 1, Field.TEMP), Series("Feels like", slotColor(2), need = Field.TEMP) { it.feels10 }, s("Dew point", 3, Field.DEW), *(if (Area.on && Area.hours.first.isNotEmpty()) arrayOf(Series("Area", slotColor(0), need = Field.TEMP, extra = true, loose = newest.let { Area.guessed }) { Area.line(it.t, on = true) }) else emptyArray()), least = 5f, limits = freezing, band = usual?.let { n -> { d -> n.low(d) to n.high(d) } }) { r ->
        if (usual == null || today == null) null else "gray: normal low to high" + if (r.to - r.from > 2 * 86400) "" else ", ${warm.n(usual.low(today))} to ${warm(usual.high(today))}" }
    add("feels", "Feels like", warm, F, 1, "temp", Series("Wind chill or heat index", slotColor(2), need = Field.TEMP) { it.feels10 }, least = 5f, limits = feelsLimits) { r -> r.frostbite?.let { "skin can freeze in $it min" } }
    val near = Neighbors.picks
    if (near.isNotEmpty()) add("neighbors", "Yours and nearby", warm, F, 1, "temp", Series("Yours", slotColor(1), need = Field.TEMP) { if (Neighbors.covers(it)) it[Field.TEMP] else FloatArray(it.size) { Float.NaN } },
        *near.mapIndexed { k, p -> Series(p.name, pickColor(k), need = Field.TEMP) { Neighbors.line(p.id, it.t) } }.toTypedArray(), least = 5f, hideWhenEmpty = true, limits = freezing)
    add("d24", "24-hour change", Show.GAP, F, 1, "temp", Series("Against a day earlier", slotColor(1), need = Field.TEMP) { it.change ?: FloatArray(it.size) { Float.NaN } }, least = 10f, hideWhenEmpty = true)
    add("wbgt", "Heat stress, WBGT", warm, F, 1, "wbgt", s("Station", 2, Field.WBGT), *(if (Heat.can(seen)) arrayOf(Series(Heat.LABEL, slotColor(1), need = Field.SOLAR) { it.heat }) else emptyArray()), least = 5f) { r -> (if (Field.WBGT in seen) r[Field.WBGT] else r.heat).filter { !it.isNaN() }.maxOrNull()?.let(::rest)?.let { "at its highest: rest $it min an hour" } }
    add("rh", "Humidity", Show.PLAIN, "%", 0, "rh", s("Outdoor", 1, Field.RH), from = 0f, to = 100f)
    Climate.dew?.let { n -> add("dewn", "Dew point", warm, F, 1, "rh", s("Dew point", 3, Field.DEW), least = 10f, band = { n.low(it) to n.high(it) }) { r -> if (r.to - r.from > 2 * 86400) "gray: usual for the date" else today?.let { "gray: usual ${warm.n(n.low(it))} to ${warm.n(n.high(it))}, normal ${warm(n.normal(it))}" } } }
    add("vap", "Vapor pressure", Show.PLAIN, "hPa", 1, "rh", Series("Outdoor", slotColor(3), need = Field.DEW) { it.vapor }, least = 4f)
    add("wind", "Wind", Show.WIND, Show.WIND.short, 1, "wind", s("Gust", 0, Field.GUST, Mark.BAR), s("Speed", 1, speeds.firstOrNull { it in seen } ?: Field.WIND), from = 0f, least = 10f, limits = gustLimits)
    val turn = if (Field.DIR10 in seen) s("10-minute mean", 1, Field.DIR10, Mark.DOT) else if (Field.DIR in seen) s("Direction", 1, Field.DIR, Mark.DOT) else s("2-minute mean", 1, Field.DIR2, Mark.DOT)
    add("dir", "Wind direction", Show.PLAIN, "", 0, "wind", turn, from = 0f, to = 360f, direction = true) { r -> r.last(Field.DIR).takeIf { !it.isNaN() }?.let { "last ${compass(it)} (${it.toInt()}\u00B0)" } }
    add("pres", "Pressure, sea level", Show.PRESS, Show.PRESS.short, 1, "pres", s("Relative", 1, Field.PRES), least = 4f) { r -> r.last(Field.PABS).takeIf { !it.isNaN() }?.let { "absolute ${Show.PRESS(it, 1)}" } }
    add("rain", "Rain", Show.RAIN, Show.RAIN.short, 2, "rain", s("Rate per hour", 0, Field.RRATE, Mark.BAR), Series("Total", slotColor(1), need = Field.RDAY) { it.rainTotal }, from = 0f, least = 0.2f) { r -> r.last(Field.REVENT).takeIf { !it.isNaN() }?.let { "event ${Show.RAIN(it, 2)}" } }
    add("solar", "Solar radiation", Show.PLAIN, "W/m\u00B2", 0, "sun", s("Solar", 1, Field.SOLAR), *(Sun.sky?.let { k -> arrayOf(Series("Clear sky", slotColor(0), need = Field.SOLAR) { k.line(it.t) }) } ?: emptyArray()), from = 0f, least = 100f) { r -> Sun.sky?.takeIf { r.raw == null }?.share(r, r.from, r.to)?.takeIf { !it.isNaN() }?.let { "${num(it, 0)}% of a clear sky" } }
    add("uv", "UV index", Show.PLAIN, "", 0, "sun", s("UV", 1, Field.UV), from = 0f, least = 4f, limits = uvLimits)
    add("strikes", "Lightning strikes", Show.PLAIN, "", 0, "lightning", Series("Per reading", slotColor(1), Mark.BAR, Field.LDAY) { it.strikes }, from = 0f, least = 5f) { r ->
        val n = r.strikes.fold(0f) { a, x -> if (x.isNaN()) a else a + x }; if (n == 0f) "none" else "${n.toInt()} in all" }
    add("near", "Strike distance", Show.FAR, Show.FAR.short, 1, "lightning", Series("Last strike", slotColor(1), Mark.DOT, Field.LDIST) { it.strikeDist }, from = 0f, to = 25f, hideWhenEmpty = true, limits = strikeLimits)
    for (n in 1..10) {
        val name = Names.of("temp", n); val i = n - 1
        add("t$n", "$name temperature", warm, F, 1, "temp$n", s("Temperature", 1, Field.T[i]), s("Feels like", 2, Field.FEELSS[i]), s("Dew point", 3, Field.DEWS[i]), least = 5f, limits = freezing)
        add("rh$n", "$name humidity", Show.PLAIN, "%", 0, "temp$n", s("Humidity", 1, Field.RHS[i]), from = 0f, to = 100f, limits = if (Places.indoors("temp$n")) dampLimits else emptyList())
    }
    add("tin", "Indoor temperature", warm, F, 1, "in", s("Temperature", 1, Field.TIN), s("Feels like", 2, Field.FEELSIN), s("Dew point", 3, Field.DEWIN), least = 5f, limits = freezing)
    add("rhin", "Indoor humidity", Show.PLAIN, "%", 0, "in", s("Humidity", 1, Field.RHIN), from = 0f, to = 100f, limits = dampLimits)
    add("pm25", "Fine particles, PM2.5", Show.PLAIN, "\u00B5g/m\u00B3", 1, "air", s("Outdoor", 1, Field.PM25), day(Field.PM25D), from = 0f, least = 10f, limits = dustLimits) { airNote(it, Field.AQI, Field.PM25D) }
    add("pm25in", "Indoor PM2.5", Show.PLAIN, "\u00B5g/m\u00B3", 1, "airin", s("Indoor", 2, Field.PM25IN), s("Indoor monitor", 3, Field.PM25I), day(if (Field.PM25IN in seen) Field.PM25IND else Field.PM25ID), from = 0f, least = 10f, limits = dustLimits) { airNote(it, Field.AQIN, Field.PM25IND) ?: airNote(it, Field.AQII, Field.PM25ID) }
    add("pm10", "Indoor PM10", Show.PLAIN, "\u00B5g/m\u00B3", 1, "airin", s("PM10", 1, Field.PM10IN), day(Field.PM10IND), from = 0f, least = 10f, limits = coarseLimits) { airNote(it, Field.AQI10, Field.PM10IND) }
    add("co2", "Indoor CO\u2082", Show.PLAIN, "ppm", 0, Places.CARBON, s("CO\u2082", 1, Field.CO2), day(Field.CO2IND), least = 200f, limits = carbonLimits) { airNote(it, null, Field.CO2IND, 0) }
    add("co2x", "CO\u2082 meter", Show.PLAIN, "ppm", 0, Places.METER, s("CO\u2082", 1, Field.CO2X), least = 200f, limits = if (Places.indoors(Places.METER)) carbonLimits else emptyList())
    add("tair", "${Names.air} temperature", warm, F, 1, Names.AIR, s("Temperature", 1, Field.TAIR), least = 5f, limits = freezing)
    add("rhair", "${Names.air} humidity", Show.PLAIN, "%", 0, Names.AIR, s("Humidity", 1, Field.RHAIR), from = 0f, to = 100f, limits = dampLimits)
    for (n in 1..10) {
        val name = Names.of("soil", n)
        add("sm$n", "$name moisture", Show.PLAIN, "%", 0, "soil$n", s("Moisture", 1, Field.SOILM[n - 1]), from = 0f, to = 100f)
        add("st$n", "$name temperature", warm, F, 1, "soil$n", s("Temperature", 1, Field.SOILT[n - 1]), least = 5f, limits = freezing)
        if (n <= 4) add("sc$n", "$name tension", Show.PLAIN, "cb", 1, "soil$n", s("Tension", 1, Field.SOILC[n - 1]), from = 0f, least = 10f)
    }
    Field.LEAF.forEachIndexed { i, f -> add("lw${i + 1}", "${Names.of("leaf", i + 1)} wetness", Show.PLAIN, "%", 0, "leaf${i + 1}", s("Wetness", 1, f), from = 0f, to = 100f) }
    add("et", "Evapotranspiration", Show.RAIN, Show.RAIN.short + "/day", 3, "plants", s("Short crop", 1, Field.ETOS), s("Tall crop", 2, Field.ETRS), from = 0f, least = 0.05f)
    add("gdd", "Growing degree days", Show.DAYS, "days", 1, "plants", s("Degree days", 1, Field.GDD), least = 5f)
    Field.LEAK.forEachIndexed { i, f -> add("leak${i + 1}", Names.of("leak", i + 1), Show.PLAIN, "", 0, "leak", s("Now", 1, f), words = leakWords) }
    Field.RELAY.forEachIndexed { i, f -> add("relay${i + 1}", Names.of("relay", i + 1), Show.PLAIN, "", 0, "relay", s("Now", 1, f), words = switchWords) }
    return out
}

/** A small front card; tapping it opens the panels that carry its [key]. */
class Tile(val key: String, val name: String, val value: String, val note: String, val data: FloatArray, val least: Float,
           /** What the small graph shows, with its unit, and how its values are written. */
           val graph: String, /** One bar a day instead of a line through the readings. */ val bars: Boolean = false, val say: (Float) -> String = { num(it, 0) })

fun tiles(r: Readings, seen: Set<Field>): List<Tile> = buildList {
    fun any(vararg f: Field) = f.any { it in seen }
    val speed = speeds.firstOrNull { it in seen }; val from = listOf(Field.DIR, Field.DIR10, Field.DIR2).firstOrNull { it in seen }
    val toward = from?.let { compass(r.last(it)) }; val gusts = any(Field.GUST) && (speed == null || !r[Field.GUST].isEmpty() && !r[Field.GUST].last().isNaN())          // airports name a gust only when there is one
    val gust = if (gusts) "gust ${Show.WIND.n(r.last(Field.GUST))}" else null
    if (speed != null || gust != null) add(Tile("wind", "Wind", if (speed != null) Show.WIND(r.last(speed)) else gust + Show.WIND.unit, listOfNotNull(toward, gust.takeIf { speed != null }).joinToString(), r[if (gust != null) Field.GUST else speed!!], 10f, (if (gust != null) "Gust, " else "Speed, ") + Show.WIND.short) { Show.WIND.n(it) })
    else if (from != null) add(Tile("wind", "Wind", toward!!, "direction only", FloatArray(r.size) { Float.NaN }, 1f, ""))
    if (any(Field.RH)) add(Tile("rh", "Humidity", "${num(r.last(Field.RH), 0)}%", "outdoor", r[Field.RH], 20f, "Humidity, %"))
    val own = any(Field.WBGT)          // an estimate only gets a card in warm weather: in winter it says nothing
    if (own || Heat.can(seen) && r.heat.any { it >= 65f }) add(Tile("wbgt", "Heat stress", Show.TEMP(r.stress), rest(r.stress)?.let { "rest $it min an hour" } ?: if (own) "wet bulb globe" else "estimated", if (own) r[Field.WBGT] else r.heat, 5f, (if (own) "WBGT, " else "Estimated WBGT, ") + Show.TEMP.short) { Show.TEMP.n(it) })
    if (any(Field.PRES)) {
        val pres = r[Field.PRES]; val j = nearest(r.t, r.to - 1 - 10800)
        add(Tile("pres", "Pressure", Show.PRESS.n(r.last(Field.PRES)), if (j < 0 || pres[j].isNaN()) "" else (r.last(Field.PRES) - pres[j]).let { "${if (it >= 0) "\u2191" else "\u2193"} ${Show.PRESS.n(abs(it), 1)} in 3 h" }, pres, 4f, "Sea level, ${Show.PRESS.short}") { Show.PRESS.n(it) })
    }
    if (any(Field.RDAY)) add(Tile("rain", "Rain", Show.RAIN(r.rainTotal.lastOrNull { !it.isNaN() } ?: Float.NaN, 2), "in 24 h", r.rainTotal, 0.2f, "Total, ${Show.RAIN.short}") { Show.RAIN.n(it, 2) })
    if (any(Field.SOLAR)) add(Tile("sun", "Sun", num(r.last(Field.SOLAR), 0), "W/m\u00B2" + if (any(Field.UV)) ", UV ${num(r.last(Field.UV), 0)}" else "", r[Field.SOLAR], 100f, "Solar, W/m\u00B2"))
    else if (any(Field.UV)) add(Tile("sun", "Sun", "UV ${num(r.last(Field.UV), 0)}", "index", r[Field.UV], 4f, "UV index"))
    if (any(Field.LDAY)) add(Tile("lightning", "Lightning", if (r.has(Field.LDAY)) r.strikes.fold(0f) { a, x -> if (x.isNaN()) a else a + x }.toInt().toString() else "-",
        if (!r.has(Field.LDAY)) "no readings" else r.strikeDist.lastOrNull { !it.isNaN() }?.let { "last ${Show.FAR(it)}" } ?: "none in 24 h", r.strikes, 5f, "Strikes, 5 min"))
    fun room(key: String, name: String, t: Field, rh: Field) {
        if (any(t)) add(Tile(key, name, Show.TEMP(r.last(t)), if (any(rh)) "${num(r.last(rh), 0)}% humidity" else "temperature", r[t], 5f, "Temperature, ${Show.TEMP.short}") { Show.TEMP.n(it) })
        else if (any(rh)) add(Tile(key, name, "${num(r.last(rh), 0)}%", "humidity", r[rh], 20f, "Humidity, %"))
    }
    room("in", "Indoor", Field.TIN, Field.RHIN)
    for (n in 1..10) room("temp$n", Names.of("temp", n), Field.T[n - 1], Field.RHS[n - 1])
    // particles, outdoors and indoors each on its own
    fun air(key: String, name: String, pms: List<Pair<Field, Field>>) {
        val pm = pms.firstOrNull { it.first in seen }
        if (pm != null) { val (dust, index) = pm; val q = r.last(index)
            add(Tile(key, name, if (!q.isNaN()) "AQI ${q.toInt()}" else if (r.has(dust)) num(r.last(dust), 0) else "-", if (!q.isNaN() && r.has(dust)) "PM2.5 ${num(r.last(dust), 1)}" else "PM2.5", r[dust], 10f, "PM2.5, \u00B5g/m\u00B3")) }
        else if (key == "airin" && any(Field.PM10IN)) add(Tile(key, name, num(r.last(Field.PM10IN), 0), "PM10", r[Field.PM10IN], 10f, "PM10, \u00B5g/m\u00B3"))
    }
    /** Carbon dioxide, with the [mean] of 24 hours where it is sent: the limit of 1000 ppm is for that. Said short, to fit a small card; its graph is of the same 24 hours. */
    fun carbon(key: String, name: String, f: Field, mean: Field? = null) { if (any(f)) add(Tile(key, name, num(r.last(f), 0), mean?.takeIf { r.has(it) }?.let { "mean ${num(r.last(it), 0)}" } ?: "ppm", r[f], 200f, "CO\u2082, ppm")) }
    air("air", "Air", listOf(Field.PM25 to Field.AQI))
    air("airin", "Indoor air", listOf(Field.PM25IN to Field.AQIN, Field.PM25I to Field.AQII))
    carbon(Places.CARBON, "CO\u2082", Field.CO2, Field.CO2IND); carbon(Places.METER, "CO\u2082 meter", Field.CO2X)
    room(Names.AIR, Names.air, Field.TAIR, Field.RHAIR)          // it can hang in another room than the indoor one
    for (n in 1..10) {
        val m = Field.SOILM[n - 1]; val t = Field.SOILT[n - 1]; val c = Field.SOILC.getOrNull(n - 1); val name = Names.of("soil", n)
        val more = if (any(t)) "soil ${Show.TEMP(r.last(t))}" else "soil moisture"
        if (any(m)) add(Tile("soil$n", name, "${num(r.last(m), 0)}%", more, r[m], 10f, "Moisture, %"))
        else if (c != null && any(c)) add(Tile("soil$n", name, "${num(r.last(c), 0)} cb", if (any(t)) more else "soil tension", r[c], 10f, "Tension, cb"))
        else if (any(t)) add(Tile("soil$n", name, Show.TEMP(r.last(t)), "soil temperature", r[t], 5f, "Temperature, ${Show.TEMP.short}") { Show.TEMP.n(it) })
    }
    Field.LEAF.forEachIndexed { i, f -> if (any(f)) add(Tile("leaf${i + 1}", Names.of("leaf", i + 1), "${num(r.last(f), 0)}%", "leaf wetness", r[f], 10f, "Wetness, %")) }
    val et = if (any(Field.ETOS)) Field.ETOS else Field.ETRS
    if (any(et)) add(Tile("plants", "Plants", Show.RAIN.n(r.last(et), 2), "${Show.RAIN.short}/day evaporated", r[et], 0.05f, "Water, ${Show.RAIN.short}/day") { Show.RAIN.n(it, 2) })
    else if (any(Field.GDD)) add(Tile("plants", "Plants", Show.DAYS.n(r.last(Field.GDD)), "degree days", r[Field.GDD], 5f, "Degree days") { Show.DAYS.n(it) })
    val leaks = Field.LEAK.filter { it in seen }
    if (leaks.isNotEmpty()) {
        val wet = leaks(r, seen); val worst = wet.firstOrNull() ?: leaks[0]; val lost = leaks.count { r.last(it) == 2f }
        add(Tile("leak", "Leaks", if (wet.isNotEmpty()) "Leak" else if (leaks.any { r.last(it) == 0f }) "None" else "-",
            if (wet.isNotEmpty()) wet.joinToString { leakName(it) } else if (lost > 0) "$lost offline" else "${leaks.size} watched", FloatArray(r.size) { i -> r[worst][i].let { if (it.isNaN()) it else if (it == 1f) 1f else 0f } }, 1f, leakName(worst)) { if (it >= 1f) "leak" else "dry" })
    }
    val relays = Field.RELAY.filter { it in seen }
    if (relays.isNotEmpty()) { val on = relays.filter { r.last(it) >= 1f }
        add(Tile("relay", "Relays", "${on.size} on", on.joinToString { Names.of("relay", Field.RELAY.indexOf(it) + 1) }.ifEmpty { "of ${relays.size}" }, r[on.firstOrNull() ?: relays[0]], 1f, Names.of("relay", Field.RELAY.indexOf(on.firstOrNull() ?: relays[0]) + 1)) { if (it >= 1f) "on" else "off" }) }
}

/** Leak detectors that report water now. */
fun leaks(r: Readings, seen: Set<Field>): List<Field> = Field.LEAK.filter { it in seen && r.last(it) == 1f }
fun leakName(f: Field) = Names.of("leak", Field.LEAK.indexOf(f) + 1)

/** Every battery the station reports: its name and whether it is low. Ambient sends 1 for a good battery, except from lightning and leak detectors, which send 0. */
fun batteries(r: Readings, seen: Set<Field>): List<Pair<String, Boolean?>> = buildList {
    fun put(name: String, f: Field, goodIsZero: Boolean = false) { if (f in seen) add(name to r.last(f).let { if (it.isNaN()) null else (it >= 1f) == goodIsZero }) }
    put("outdoor", Field.BOUT); put("indoor", Field.BIN)
    Field.B.forEachIndexed { i, f -> put(Names.of("temp", i + 1), f) }
    put("PM2.5", Field.B25); put("indoor PM2.5", Field.B25IN); put("CO\u2082", Field.BCO2); put("lightning", Field.BLIGHT, true)
    Field.BSOIL.forEachIndexed { i, f -> put(Names.of("soil", i + 1), f) }
    Field.BLEAK.forEachIndexed { i, f -> put(Names.of("leak", i + 1), f, true) }
    put("cellular gateway", Field.BCELL)
}

/** What an alert can be about besides the graphs: the field, its name, and what it is shown as, or else its unit. */
internal val unseen: List<Unseen> by lazy { listOf(Unseen(Field.LDAY, "Lightning strikes today", null, ""), Unseen(Field.LDIST, "Lightning, distance", Show.FAR, "")) + labels.filter { (f, _, _) -> f !in Field.TURNS && f != Field.FEELS && f != Field.RLAST && f != Field.LTIME && f != Field.RTOTAL && f != Field.RYEAR }
    .map { (f, n, u) -> val show = when (u) { " mph" -> Show.WIND; " in" -> Show.RAIN; " hPa" -> Show.PRESS; else -> null }; Unseen(f, if (f == Field.LHOUR) "Lightning strikes, last hour" else n, show, u) } }
internal data class Unseen(val f: Field, val name: String, val show: Show?, val unit: String)

/** How the values without a graph are listed: name and the unit they are stored in. */
private val labels: List<Triple<Field, String, String>> = listOf(
    Triple(Field.FEELS, "Feels like, as Ambient works it out", "\u00B0"), Triple(Field.GMAX, "Highest gust today", " mph"), Triple(Field.WIND2, "Wind, 2-minute mean", " mph"), Triple(Field.WIND10, "Wind, 10-minute mean", " mph"),
    Triple(Field.DIR, "Wind direction", "\u00B0"), Triple(Field.DIR2, "Wind direction, 2-minute mean", "\u00B0"), Triple(Field.GDIR, "Direction of the gust", "\u00B0"), Triple(Field.PABS, "Absolute pressure", " hPa"),
    Triple(Field.REVENT, "Rain, this event", " in"), Triple(Field.R24, "Rain, 24 hours", " in"), Triple(Field.RWEEK, "Rain, this week", " in"), Triple(Field.RMONTH, "Rain, this month", " in"),
    Triple(Field.RYEAR, "Rain, this year", " in"), Triple(Field.RTOTAL, "Rain, since the station was reset", " in"), Triple(Field.RLAST, "Last rain", ""),
    Triple(Field.LHOUR, "Strikes, last hour", ""), Triple(Field.LTIME, "Last strike", ""),
    Triple(Field.PM25D, "Outdoor PM2.5, 24 hours", " \u00B5g/m\u00B3"), Triple(Field.AQI, "Outdoor AQI", ""), Triple(Field.AQID, "Outdoor AQI, 24 hours", ""),
    Triple(Field.PM25IND, "Indoor PM2.5, 24 hours", " \u00B5g/m\u00B3"), Triple(Field.PM10IND, "Indoor PM10, 24 hours", " \u00B5g/m\u00B3"), Triple(Field.CO2IND, "Indoor CO\u2082, 24 hours", " ppm"),
    Triple(Field.AQIN, "Indoor AQI", ""), Triple(Field.AQIND, "Indoor AQI, 24 hours", ""), Triple(Field.AQI10, "Indoor PM10 AQI", ""), Triple(Field.AQI10D, "Indoor PM10 AQI, 24 hours", ""),
    Triple(Field.PM25ID, "Indoor monitor PM2.5, 24 hours", " \u00B5g/m\u00B3"), Triple(Field.AQII, "Indoor monitor AQI", ""), Triple(Field.AQIID, "Indoor monitor AQI, 24 hours", ""))

private val batteryFields = setOf(Field.BOUT, Field.BIN, Field.B25, Field.B25IN, Field.BCO2, Field.BLIGHT, Field.BCELL) + Field.B + Field.BSOIL + Field.BLEAK

/** Every value the station sends that has no graph and is not a battery, so that nothing stored stays out of sight. */
fun others(r: Readings, seen: Set<Field>, indoor: Boolean): List<Pair<String, String>> {
    val drawn = panels(seen).flatMap { p -> p.series.map { it.need } }.toSet() + batteryFields
    val named = labels.associateBy { it.first }
    return Field.entries.filter { it in seen && it !in drawn && Places.indoors(it) == indoor }.sortedBy { f -> labels.indexOfFirst { it.first == f }.let { if (it < 0) labels.size else it } }.map { f ->
        val v = r.last(f); val (_, name, unit) = named[f] ?: Triple(f, f.ambient, "")
        name to when {
            v.isNaN() -> "-"
            f == Field.RLAST || f == Field.LTIME -> r.lastWhole(f).let { "${Daily.dayOf(it, zone).format(dayName)}, ${clockTime(it)}" }
            f == Field.DIR || f == Field.DIR2 || f == Field.GDIR -> "${compass(v)} (${v.toInt()}\u00B0)"
            else -> { val dec = if (f.scale == 1f) 0 else if (f.scale == 100f) 2 else 1; val show = when (unit) { "\u00B0" -> Show.TEMP; " mph" -> Show.WIND; " in" -> Show.RAIN; " hPa" -> Show.PRESS; else -> null }; show?.invoke(v, dec) ?: (num(v, dec) + unit) }
        }
    }
}
