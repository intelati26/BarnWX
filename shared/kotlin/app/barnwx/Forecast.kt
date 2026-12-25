package app.barnwx

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.IOException
import java.io.InputStream
import java.time.OffsetDateTime

/** Half a day of the National Weather Service forecast: a day with its high or a night with its low, and the chances of rain or snow and of lightning in it. */
class Part(val from: Long, val to: Long, val day: Boolean, val temp: Float, val chance: Int, val sky: String, val thunder: Int = 0) {
    /** What would fall, by the forecast's own words. */
    val kind: String get() {
        val s = sky.lowercase(); fun has(vararg w: String) = w.any { it in s }
        val snow = has("snow", "flurries", "blizzard"); val rain = has("rain", "drizzle") || (has("showers") && !snow)
        return when {
            has("freezing rain", "freezing drizzle") -> "Freezing rain"; has("wintry mix") -> "Wintry mix"; has("sleet", "ice pellets") -> "Sleet"
            snow && rain -> "Rain or snow"; snow -> "Snow"; has("thunder", "t-storm") -> if (thunder > FEW) "Rain" else "Storms"          // the lightning is then told on its own
            rain -> "Rain"
            else -> "Precip"
        }
    }
    /** The same as a symbol; null for ice, which is rare and dangerous enough to be spelled out. */
    val symbol: String? get() = when (kind) { "Rain", "Precip" -> DROP; "Snow" -> FLAKE; "Rain or snow" -> DROP + FLAKE; "Storms" -> "\u26C8\uFE0F"; else -> null }
    companion object {
        /** Lightning is shown above the first, in percent, and called a thunderstorm from the second: two of the steps (10, 40, 70) in the Storm Prediction Center's thunderstorm outlooks. */
        const val FEW = 10; const val STORM = 40
        const val DROP = "\uD83D\uDCA7"; const val FLAKE = "\u2744\uFE0F"
    }
}

/**
 * The high, the low and the chance of rain or snow for the next 24 hours, for the Today card and the widget. It comes with Today and is off until that is on.
 * weather.gov is asked once which forecast square a position rounded to 0.1 degree is in, then only about that square, at most once an hour.
 * Both settings end in _key, so they stay out of backups.
 */
object Forecast {
    private const val GRID = "forecast_grid_key"
    private const val KEPT = "forecast_key"
    private const val ROOT = "https://api.weather.gov"
    private val one = Mutex()
    private var parts by mutableStateOf<List<Part>>(emptyList())
    private var at = 0L

    fun load(db: Sql) { val k = Settings.get(db, KEPT)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
        at = k?.get("at")?.jsonPrimitive?.longOrNull ?: 0; parts = k?.let { runCatching { stored(it) }.getOrNull() } ?: emptyList() }
    private fun stored(k: JsonObject) = k["parts"]!!.jsonArray.map { it.jsonArray }.map { p -> Part(p[0].jsonPrimitive.long, p[1].jsonPrimitive.long, p[2].jsonPrimitive.boolean, p[3].jsonPrimitive.float, p[4].jsonPrimitive.int, p[5].jsonPrimitive.content, p.getOrNull(6)?.jsonPrimitive?.int ?: 0) }

    /** The present half day and the next; none once the forecast is half a day old. */
    fun next(now: Long): List<Part> = if (now - at > 12 * 3600) emptyList() else parts.filter { it.to > now }.take(2)

    suspend fun update(db: Sql, now: Long, position: suspend () -> Pair<Double, Double>?, fetch: (String) -> InputStream) = one.withLock {
        load(db); if (now - at in 0 until 3600) return@withLock
        val spot = if (Settings.get(db, GRID) == null) position() ?: return@withLock else null
        withContext(Dispatchers.IO) {
            fun ask(path: String) = fetch(ROOT + path).use { Json.parseToJsonElement(it.reader().readText()).jsonObject["properties"]!!.jsonObject }
            val grid = Settings.get(db, GRID) ?: ask("/points/${Alerts.round(spot!!.first, spot.second)}")["forecast"]!!.jsonPrimitive.content.removePrefix(ROOT).also {
                if (!Regex("/gridpoints/[A-Z]{3}/\\d+,\\d+/forecast").matches(it)) throw IOException("the weather service gave no forecast square")
                Settings.set(db, GRID, it)
            }
            val plain = try { parse(ask(grid)) } catch (e: IOException) { if ("error 404" in "${e.message}") Settings.remove(db, GRID); throw e }          // the squares were renumbered: found again next time
            // the chance of lightning is only in the square's full data; without it the rest is still good
            val got = try { thunder(plain, ask(grid.removeSuffix("/forecast"))) } catch (e: IOException) { plain } catch (e: RuntimeException) { plain }
            Settings.set(db, KEPT, buildJsonObject { put("at", now); putJsonArray("parts") { got.take(6).forEach { p -> addJsonArray { add(p.from); add(p.to); add(p.day); add(p.temp); add(p.chance); add(p.sky); add(p.thunder) } } } }.toString())
            load(db)
        }
    }

    fun parse(p: JsonObject): List<Part> = p["periods"]!!.jsonArray.map { it.jsonObject }.map { q ->
        fun time(k: String) = OffsetDateTime.parse(q[k]!!.jsonPrimitive.content).toEpochSecond()
        val t = q["temperature"]!!.jsonPrimitive.float
        Part(time("startTime"), time("endTime"), q["isDaytime"]!!.jsonPrimitive.boolean, if (q["temperatureUnit"]?.jsonPrimitive?.contentOrNull == "C") t * 1.8f + 32 else t,
            ((q["probabilityOfPrecipitation"] as? JsonObject)?.get("value") as? JsonPrimitive)?.floatOrNull?.toInt() ?: 0,          // none is sent for no chance
            q["shortForecast"]!!.jsonPrimitive.content)
    }

    /** Each half day with the highest chance of lightning in any of its hours. */
    fun thunder(parts: List<Part>, p: JsonObject): List<Part> {
        val all = p["probabilityOfThunder"]!!.jsonObject["values"]!!.jsonArray.map { it.jsonObject }.mapNotNull { v ->
            val (start, long) = v["validTime"]!!.jsonPrimitive.content.split('/'); val from = OffsetDateTime.parse(start).toEpochSecond()
            v["value"]!!.jsonPrimitive.floatOrNull?.let { Triple(from, from + java.time.Duration.parse(long).seconds, it.toInt()) } }
        return parts.map { q -> Part(q.from, q.to, q.day, q.temp, q.chance, q.sky, all.filter { it.first < q.to && it.second > q.from }.maxOfOrNull { it.third } ?: 0) }
    }

    private fun later(p: Part, now: Long) = Daily.dayOf(p.from, zone) != Daily.dayOf(now, zone)
    /** By day "High 55° · Low 37° tonight", from the evening on "Low 37° tonight · High 52° tomorrow"; [short] for the widget: "High 55° Low 37°", "Low 37° Tmrw 52°".
     * [seen] is the highest the station has read today: a forecast high it has already passed gives way to it. */
    fun temps(two: List<Part>, now: Long, seen: Float, short: Boolean = false): String = two.joinToString(if (short) " " else " \u00B7 ") { p ->
        if (!p.day) "Low ${num(p.temp, 0)}\u00B0" + if (short) "" else " tonight"
        else if (later(p, now)) (if (short) "Tmrw ${num(p.temp, 0)}\u00B0" else "High ${num(p.temp, 0)}\u00B0 tomorrow")
        else "High ${num(if (seen > p.temp) seen else p.temp, 0)}\u00B0" }
    /** The likelier of the two halves: a snowflake with "Snow 40% tonight"; [short] for the widget: the symbol and "40%". */
    fun chance(two: List<Part>, now: Long, short: Boolean = false): String? = two.maxByOrNull { it.chance }?.let { p ->
        if (p.chance == 0) (if (short) "${Part.DROP} 0%" else "${Part.DROP} Precip 0%") else if (short) "${p.symbol ?: p.kind} ${p.chance}%"
        else listOfNotNull(p.symbol, p.kind, "${p.chance}%").joinToString(" ") + whenever(p, now) }
    private fun whenever(p: Part, now: Long) = if (!p.day) " tonight" else if (later(p, now)) " tomorrow" else " today"
    /** "Lightning 25% tonight" with a bolt, "TSTM 45% tonight" with a storm cloud from [Part.STORM] on, nothing up to [Part.FEW]; [short] for the widget: the bolt and "25%", "TSTM 45%". */
    fun lightning(two: List<Part>, now: Long, short: Boolean = false): String? = two.maxByOrNull { it.thunder }?.takeIf { it.thunder > Part.FEW }?.let { p -> val storm = p.thunder >= Part.STORM
        if (short) "${if (storm) "TSTM" else "\u26A1"} ${p.thunder}%" else "${if (storm) "\u26C8\uFE0F TSTM" else "\u26A1 Lightning"} ${p.thunder}%" + whenever(p, now) }
}
