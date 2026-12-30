package app.barnwx

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * The units values are shown in. Everything is stored, worked out and compared in °F, inches, mph, miles and hPa. Only what is written on the screen is converted,
 * by [Show], so a change of units changes no reading and no backup.
 */
object Units {
    class One(val key: String, val name: String)
    class Group(val setting: String, val name: String, vararg val all: One) {
        var now by mutableStateOf(all[0])
            private set
        fun load(db: Sql) { val k = Settings.get(db, setting); now = all.firstOrNull { it.key == k } ?: all[0] }
        fun set(db: Sql, o: One) { Settings.set(db, setting, o.key); now = o }
    }
    val temp = Group("unit_temp", "Temperature", One("f", "\u00B0F"), One("c", "\u00B0C"))
    val rain = Group("unit_rain", "Rain and snow", One("in", "inches"), One("mm", "mm and cm"))
    val wind = Group("unit_wind", "Wind", One("mph", "mph"), One("kmh", "km/h"), One("ms", "m/s"), One("kn", "knots"))
    val far = Group("unit_far", "Distance", One("mi", "miles"), One("km", "km"))
    val press = Group("unit_press", "Pressure", One("hpa", "hPa"), One("inhg", "inHg"))
    val clock = Group("unit_clock", "Clock", One("12", "12-hour"), One("24", "24-hour"))
    val groups = listOf(temp, rain, wind, far, press, clock)
    fun load(db: Sql) = groups.forEach { it.load(db) }

    val celsius get() = temp.now.key == "c"
    val metric get() = rain.now.key == "mm"
    val km get() = far.now.key == "km"
    val mercury get() = press.now.key == "inhg"
    val day24 get() = clock.now.key == "24"

    /** The temperatures a limit can be set to, as shown. */
    val limits get() = if (celsius) -50..55 else -60..130
    /** The shown whole degree nearest to [f] °F, and that degree in °F again: to a tenth, as readings are stored, so that a day of exactly 0 °C counts as one. */
    fun degree(f: Float) = Show.TEMP.to(f).roundToInt()
    fun ofDegree(d: Int) = round(Show.TEMP.back(d.toFloat()) * 10) / 10
    /** How far from average still counts as near it: the choices, °F. */
    val close get() = if (celsius) listOf(0.9f, 1.8f, 2.7f, 3.6f, 5.4f) else listOf(1f, 2f, 3f, 4f, 5f)
    /** Where one class of wind speed ends and the next begins, as shown. */
    val speeds get() = when (wind.now.key) { "kmh" -> listOf(10, 20, 30); "ms" -> listOf(2, 4, 6); else -> listOf(5, 10, 15) }
}

/** What kind of value a number is, and so how it is written. */
enum class Show {
    TEMP, /** A difference of temperatures. */ GAP, /** Degree days. */ DAYS, RAIN, SNOW, WIND, FAR, /** Of the air; vapor pressure stays in hPa. */ PRESS, PLAIN;

    private val size: Double get() = when (this) {
        TEMP, GAP, DAYS -> if (Units.celsius) 1 / 1.8 else 1.0
        RAIN -> if (Units.metric) 25.4 else 1.0
        SNOW -> if (Units.metric) 2.54 else 1.0
        WIND -> when (Units.wind.now.key) { "kmh" -> 1.609344; "ms" -> 0.44704; "kn" -> 0.868976; else -> 1.0 }
        FAR -> if (Units.km) 1.609344 else 1.0
        PRESS -> if (Units.mercury) 1 / 33.8639 else 1.0
        PLAIN -> 1.0 }
    private val from: Double get() = if (this == TEMP && Units.celsius) 32.0 else 0.0
    /** From the stored unit to the shown one, and back. */
    fun to(v: Float): Float = size.let { if (it == 1.0) v else ((v - from) * it).toFloat() }
    /** The same for a value that needs more digits than a Float has. */
    fun exact(v: Double): Double = (v - from) * size
    /** Shown in the unit it is stored in. */
    val kept: Boolean get() = size == 1.0
    fun back(v: Float): Float = size.let { if (it == 1.0) v else (v / it + from).toFloat() }

    /** What is written right behind the number. */
    val unit: String get() = when (this) {
        TEMP, GAP -> "\u00B0"; RAIN -> if (Units.metric) " mm" else " in"; SNOW -> if (Units.metric) " cm" else " in"
        WIND -> when (Units.wind.now.key) { "kmh" -> " km/h"; "ms" -> " m/s"; "kn" -> " kn"; else -> " mph" }
        FAR -> if (Units.km) " km" else " mi"; PRESS -> if (Units.mercury) " inHg" else " hPa"; else -> "" }
    /** For a title: "°F", "in". */
    val short: String get() = if (this == TEMP || this == GAP) (if (Units.celsius) "\u00B0C" else "\u00B0F") else unit.trim()
    /** The same in full, where there is room for it. */
    val word: String get() = when (this) { RAIN -> if (Units.metric) "millimeters" else "inches"; SNOW -> if (Units.metric) "centimeters" else "inches"; FAR -> if (Units.km) "km" else "miles"; else -> short }
    /** The decimals to show where the stored unit has [d]: a millimeter is a small thing, a meter per second or an inch of mercury a large one. */
    fun dec(d: Int) = if (this == RAIN && Units.metric) max(0, d - 1) else if (this == WIND && Units.wind.now.key == "ms") max(1, d) else if (this == PRESS && Units.mercury) 2 else d

    /** The number alone, from a stored value. */
    fun n(v: Float, dec: Int = 0) = num(to(v), dec(dec))
    /** The number and its unit. */
    operator fun invoke(v: Float, dec: Int = 0) = n(v, dec) + unit
    /** A difference with its sign: "+2.5°", "−3°", "0°". */
    fun off(v: Float, dec: Int = 0) = app.barnwx.off(to(v), dec(dec)) + unit
    /** "7 miles", in a sentence. */
    fun words(v: Float, dec: Int = 0) = n(v, dec) + " " + word
}

/** Settings: a row for each kind of unit. */
@Composable
fun UnitsChoice(db: Sql, changed: () -> Unit) {
    val c = look()
    Units.groups.forEach { g -> Row(verticalAlignment = Alignment.CenterVertically) {
        Text(g.name, color = c.soft, fontSize = 13.sp, modifier = Modifier.width(110.dp).padding(end = 4.dp))
        Scroller { g.all.forEach { o -> Choice(o.name, o == g.now) { if (o != g.now) { g.set(db, o); changed() } } } } } }
    Text("Readings are kept as they arrive, so this can be changed at any time. Vapor pressure is always in hPa.", color = c.soft, fontSize = 13.sp)
}
