package app.barnwx

import kotlin.math.abs

/** Temperature, humidity and dew point at one moment. */
class Moment(val t: Long, val temp: Float, val rh: Float, val dew: Float)

/**
 * Dusk of a day and the night after it, told by the station's own light sensor, so no position is needed. Dusk is the last light of the day.
 * [before] and [after] are an hour either side of it; [morning] is the next first light, null while the night is not over.
 */
class Night(val dusk: Moment, val before: Moment?, val after: Moment?, val morning: Moment?, val low: Moment?)

/** The temperature 24 hours before each reading of [r] taken from it; NaN without a reading within 5 minutes of that time. */
fun Db.change24(r: Readings): FloatArray {
    val y = readings(r.from - 86700, r.to - 86100, "temperature a day earlier", listOf(Field.TEMP)); val was = y[Field.TEMP]; val now = r[Field.TEMP]
    return FloatArray(r.size) { i -> val at = r.t[i] - 86400; val j = nearest(y.t, at); if (j < 0 || abs(y.t[j] - at) > 300) Float.NaN else now[i] - was[j] }
}

private const val LIGHT = 1f            // W/m2: moonlight and lamps stay below it

fun Db.night(d: Day): Night? {
    if (d.solar.isNaN() || !d.whole) return null
    val r = readings(d.start + 43200, d.end + 50400, "dusk and overnight", listOf(Field.TEMP, Field.RH, Field.DEW, Field.SOLAR))
    val sun = r[Field.SOLAR]; val temp = r[Field.TEMP]
    val k = r.t.indices.lastOrNull { r.t[it] < d.end && sun[it] >= LIGHT } ?: return null
    if (k + 1 >= r.size || r.t[k + 1] - r.t[k] > 900) return null          // readings stop there, so it need not have been dusk
    fun at(t: Long): Moment? { val j = nearest(r.t, t); return if (j < 0 || abs(r.t[j] - t) > 600 || temp[j].isNaN()) null else Moment(r.t[j], temp[j], r[Field.RH][j], r[Field.DEW][j]) }
    val dusk = at(r.t[k]) ?: return null
    val m = (k + 1 until r.size).firstOrNull { sun[it] >= LIGHT }
    val dawn = m?.takeIf { r.t[it] - r.t[it - 1] <= 900 && r.t[it] - r.t[k] in 21600..64800 }
    // a night with an hour or more missing may hide its low, so it is not summed up
    val full = dawn != null && (k + 1..dawn).all { r.t[it] - r.t[it - 1] < 3600 }
    val low = if (full) (k..dawn!!).filter { !temp[it].isNaN() }.minByOrNull { temp[it] }?.let { at(r.t[it]) } else null
    return Night(dusk, at(dusk.t - 3600), at(dusk.t + 3600), if (full) at(r.t[dawn!!]) else null, low)
}

private fun pair(name: String, a: Float, b: Float, show: Show, unit: String = show.unit) = if (a.isNaN() || b.isNaN()) null else "$name ${show.n(a)} \u2192 ${show.n(b)}$unit"
private fun Moment.to(o: Moment) = listOfNotNull(pair("RH", rh, o.rh, Show.PLAIN, "%"), pair("temp", temp, o.temp, Show.TEMP), pair("dew point", dew, o.dew, Show.TEMP)).joinToString()

/** The rows of a day card. */
fun Night.facts(): List<Pair<String, String>> = buildList {
    val a = before; val b = after; val m = morning
    if (a != null && b != null) add("Dusk" to "${clockTime(dusk.t)}, hour before to hour after: ${a.to(b)}")
    if (m != null) add("Overnight" to "to ${clockTime(m.t)}: ${dusk.to(m)}" + (low?.let { ", lowest ${Show.TEMP(it.temp, 1)} at ${clockTime(it.t)}" } ?: ""))
}
