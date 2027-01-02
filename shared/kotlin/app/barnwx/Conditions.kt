package app.barnwx

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** What is worth noticing now, in a word and a color. The word is always shown, so the color never stands alone. */
enum class Tone(val onLight: Color, val onDark: Color) {
    COLD(Color(0xFF1F6FC9), Color(0xFF6FB1FF)), NOTE(Color(0xFF8A6100), Color(0xFFE8C04A)), WARN(Color(0xFFC2500A), Color(0xFFFF9A4D)),
    BAD(Color(0xFFC62828), Color(0xFFFF7B7B)), WORST(Color(0xFF7B3FB5), Color(0xFFC79BFF));
    @Composable fun ink() = if (isDark()) onDark else onLight
    @Composable fun wash() = if (isDark()) onDark.copy(alpha = 0.22f) else onLight.copy(alpha = 0.13f)
}
class Condition(val word: String, val tone: Tone)

/** The headline temperature: freezing by the thermometer, the rest by what it feels like (heat steps as in the NWS heat index chart). */
fun outdoor(temp: Float, feels: Float): Condition? = when {
    feels >= 125f -> Condition("Extreme heat", Tone.WORST); feels >= 107f -> Condition("Brutal heat", Tone.WORST); feels >= 103f -> Condition("Dangerous heat", Tone.BAD); feels >= 90f -> Condition("Hot", Tone.WARN)
    feels <= -20f -> Condition("Dangerous cold", Tone.WORST); feels <= 0f -> Condition("Bitter cold", Tone.COLD); temp <= 32f -> Condition("Freezing", Tone.COLD)
    else -> null
}

/** Minutes of rest in each hour of work or sport in the sun at a wet bulb globe temperature of [w], as the National Weather Service in Tulsa advises; null below 80 °F. */
fun rest(w: Float): Int? = if (w >= 90f) 45 else if (w >= 88f) 40 else if (w >= 85f) 30 else if (w >= 80f) 15 else null

/** The front card [key], judged on readings no older than half an hour at [now], or an hour and a half where they are hourly; null when nothing stands out. */
fun condition(key: String, r: Readings, now: Long): Condition? {
    if (r.size == 0 || now - r.t.last() > maxOf(1800, usualStep(r.t) * 3 / 2)) return null
    fun most(a: FloatArray, seconds: Long): Float { var m = Float.NaN; var i = r.size - 1; while (i >= 0 && r.t.last() - r.t[i] < seconds) { if (!a[i].isNaN() && !(m >= a[i])) m = a[i]; i-- }; return m }
    return when {
        key == "wind" -> most(r[Field.GUST], 900).let { if (it >= 58f) Condition("Severe", Tone.BAD) else if (it >= 40f) Condition("Very windy", Tone.WARN) else if (it >= 25f) Condition("Windy", Tone.NOTE) else null }
        key == "rh" -> r.last(Field.DEW).let { d -> val h = r.last(Field.RH); val warm = r.last(Field.TEMP) >= 70f          // damp air only feels bad when it is warm
            if (warm && d >= 75f) Condition("Oppressive", Tone.WARN) else if (warm && d >= 60f) Condition("Muggy", Tone.NOTE) else if (h <= 25f) Condition("Dry", Tone.NOTE) else null }
        key == "wbgt" -> r.stress.let { if (it >= 90f) Condition("Extreme", Tone.WORST) else if (it >= 88f) Condition("Very high", Tone.BAD) else if (it >= 85f) Condition("High", Tone.WARN) else if (it >= 80f) Condition("Raised", Tone.NOTE) else null }
        key == "pres" -> { val p = r[Field.PRES]; val j = nearest(r.t, r.t.last() - 10800); if (kotlin.math.abs(r.t[j] - (r.t.last() - 10800)) > 1200) return null
            val d = r.last(Field.PRES) - p[j]; if (d <= -3.5f) Condition("Falling", Tone.NOTE) else if (d >= 3.5f) Condition("Rising", Tone.COLD) else null }
        key == "rain" -> r.last(Field.RRATE).let { if (it > 0.3f) Condition("Heavy", Tone.WARN) else if (it > 0f) Condition("Raining", Tone.COLD) else null }
        key == "lightning" -> if (most(r.strikes, 1800) > 0f) { var i = r.size - 1; while (r.strikeDist[i].isNaN() && i > 0) i--; if (r.strikeDist[i] <= 10f) Condition("Close", Tone.BAD) else Condition("Nearby", Tone.WARN) } else null
        key == "sun" -> r.last(Field.UV).let { if (it >= 11f) Condition("Extreme", Tone.WORST) else if (it >= 8f) Condition("Very high", Tone.BAD) else if (it >= 6f) Condition("High", Tone.WARN) else null }
        key == "air" || key == "airin" -> (if (key == "air") listOf(Field.PM25 to Field.AQI) else listOf(Field.PM25IN to Field.AQIN, Field.PM25I to Field.AQII)).firstOrNull { !r.last(it.first).isNaN() }?.let { r.last(it.second) }?.let {
            if (it > 200f) Condition("Very bad", Tone.WORST) else if (it > 150f) Condition("Unhealthy", Tone.BAD) else if (it > 100f) Condition("Sensitive", Tone.WARN) else if (it > 50f) Condition("Moderate", Tone.NOTE) else null }
        key == "in" || key == Names.AIR || key.startsWith("temp") && Places.indoors(key) -> r.last(if (key == "in") Field.TIN else if (key == Names.AIR) Field.TAIR else Field.T[key.drop(4).toInt() - 1]).let { if (it <= 40f) Condition("Cold", Tone.COLD) else if (it >= 90f) Condition("Hot", Tone.WARN) else null }
        key.startsWith("temp") && key.length > 4 -> r.last(Field.T[key.drop(4).toInt() - 1]).let { if (it <= 32f) Condition("Freezing", Tone.COLD) else if (it >= 100f) Condition("Hot", Tone.WARN) else null }
        key == Places.CARBON || key == Places.METER && Places.indoors(key) -> r.last(if (key == Places.CARBON) Field.CO2 else Field.CO2X).let {          // the steps of carbonLimits
            if (it > 5000f) Condition("Very high", Tone.BAD) else if (it > 2000f) Condition("High", Tone.WARN) else if (it > 1000f) Condition("Caution", Tone.NOTE) else null }
        key == "leak" -> if (Field.LEAK.any { r.last(it) == 1f }) Condition("Water", Tone.BAD) else null
        else -> null
    }
}
