package app.barnwx

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The current weather as a notification that stays (phone only; off until it is turned on in Settings). */
object NowNote {
    private const val KEY = "now_note"
    var on by mutableStateOf(false); private set
    fun load(db: Sql) { on = wanted(db) }
    fun wanted(db: Sql) = Settings.get(db, KEY) == "1"
    fun set(db: Sql, yes: Boolean) { on = yes; if (yes) Settings.set(db, KEY, "1") else Settings.remove(db, KEY) }

    /** Its [title], its [text], and the few characters for the status bar. */
    class Words(val title: String, val text: String, val short: String)
    /** Of the last reading in [r]; [rain] is today's, [now] tells whether it is an old one, which must not pass for a current one. Null without a reading. */
    fun words(r: Readings, rain: Float, now: Long, late: Long = 2700): Words? {
        if (r.size == 0) return null; val i = r.size - 1; val t = r.t[i]; fun v(f: Field) = r[f][i]
        val temp = v(Field.TEMP); val feels = r.feels10[i]
        if (now - t > late) return Words("No reading since " + stamp(t, now - t + 86400), if (temp.isNaN()) "" else "It was ${Show.TEMP(temp, 1)} then", "?")
        val wind = v(Field.WIND); val gust = v(Field.GUST)
        val rest = listOfNotNull(v(Field.RH).takeIf { !it.isNaN() }?.let { "Humidity ${num(it, 0)}%" }, wind.takeIf { !it.isNaN() }?.let { "wind ${Show.WIND(it)}" + if (gust > it) ", gust ${Show.WIND(gust)}" else "" }, rain.takeIf { it > 0f }?.let { "rain ${Show.RAIN(it, 2)}" }).joinToString(" \u00B7 ").replaceFirstChar(Char::uppercase)
        return Words(if (temp.isNaN()) "BarnWX" else Show.TEMP(temp, 1) + if (feels.isNaN() || Show.TEMP(feels) == Show.TEMP(temp)) "" else ", feels like ${Show.TEMP(feels)}", rest, if (temp.isNaN()) "-" else Show.TEMP(temp))
    }
}
