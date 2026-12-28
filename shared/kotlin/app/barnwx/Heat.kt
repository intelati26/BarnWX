package app.barnwx

import kotlin.math.*

/**
 * Heat stress, the wet bulb globe temperature (WBGT), worked out from a station's temperature, humidity, wind, sun and pressure: 0.7 of a wet thermometer in the open, 0.2 of one inside a black
 * globe and 0.1 of the shaded one. The method is that of Liljegren and others (2008), "Modeling the Wet Bulb Globe Temperature Using Standard Meteorological Measurements", which the National Weather
 * Service uses too: both thermometers settle where the heat they take up from the sun, the sky and the ground is what the wind, and the drying of the wick, takes away. Written from the published
 * equations. The wind counts as measured at 2 m, the height the method is for: a higher sensor sees more wind, which makes the estimate a little low.
 */
object Heat {
    /** The key of the estimate among the sensors, and what it is called. */
    const val KEY = "heat"; const val LABEL = "Estimated"
    /** Whether a station with the sensors in [seen] has all it takes; the sun's height needs a rough place too. */
    fun can(seen: Set<Field>) = Climate.place != null && listOf(Field.TEMP, Field.RH, Field.WIND, Field.SOLAR).all { it in seen }

    private const val SB = 5.6696e-8; private const val CP = 1003.5; private const val AIR = 28.97; private const val WATER = 18.015; private const val R = 8314.34 / AIR
    private const val PR = CP / (CP + 1.25 * R); private const val SOME = 0.95          // how well globe and wick give off heat
    private val prGlobe = PR.pow(0.3333); private val prWick = PR.pow(0.44)
    private val mix = 1e-4 * 3.640e-4 * (36.4 * 218).pow(1 / 3.0) * (132 * 647.3).pow(5 / 12.0) * sqrt(1 / AIR + 1 / WATER); private val mid = sqrt(132 * 647.3)

    /** Water vapor over water at [k] kelvin, hPa. */
    private fun vapor(k: Double) = 1.004 * 6.1121 * exp(17.502 * (k - 273.15) / (k - 32.18))
    private fun thick(k: Double) = 2.6693e-6 * sqrt(AIR * k) / (3.617 * 3.617 * ((k / 97 - 2.9) / 0.4 * -0.034 + 1.048))
    private fun sky(ta: Double, e: Double) = 0.5 * (0.575 * e.pow(0.143) + 0.999) * ta.pow(4)
    /** Where [f], which falls, crosses 0. */
    private inline fun settle(from: Double, to: Double, f: (Double) -> Double): Double {
        var a = from; var b = to; var fa = f(a); var fb = f(b); if (fa.isNaN() || fb.isNaN() || fa < 0 || fb > 0) return Double.NaN; var side = 0
        repeat(60) { val x = (a * fb - b * fa) / (fb - fa); val y = f(x); if (abs(y) < 0.005) return x          // each step in degrees
            if (y > 0) { a = x; fa = y; if (side == 1) fb /= 2; side = 1 } else { b = x; fb = y; if (side == -1) fa /= 2; side = -1 }; if (b - a < 0.005) return x }
        return (a + b) / 2 }

    /** The black globe, in kelvin: [ta] kelvin, [e] and [p] hPa, [v] m/s, [s] W/m2, of which the part [beam] comes straight from a sun with the cosine [cz] from overhead; [d] is its width. */
    internal fun globe(ta: Double, e: Double, p: Double, v: Double, s: Double, beam: Double, cz: Double, d: Double = 0.0508): Double {
        val gain = SB * SOME * sky(ta, e) + s / 2 * (1 - 0.05) * (beam * (1 / (2 * cz) - 1) + 1.45)
        return settle(ta - 40, ta + 90) { t -> val m = (t + ta) / 2; val mu = thick(m); val h = (2 + 0.6 * sqrt(max(v, 0.13) * p * 100 / (R * m) * d / mu) * prGlobe) * (CP + 1.25 * R) * mu / d
            (gain - SB * SOME * t.pow(4)) / h - (t - ta) } }
    /** The wet thermometer in the open, in kelvin. */
    internal fun wick(ta: Double, e: Double, p: Double, v: Double, s: Double, beam: Double, cz: Double): Double {
        val d = 0.007; val end = 0.25 * d / 0.0254; val gain = SB * SOME * sky(ta, e) + 0.6 * s * ((1 - beam) * (1 + end) + beam * (sqrt(1 - cz * cz) / cz / PI + end) + 0.45)
        return settle(ta - 60, ta + 30) { t -> val m = (t + ta) / 2; val mu = thick(m); val rho = p * 100 / (R * m); val h = 0.281 * (max(v, 0.13) * rho * d / mu).pow(0.6) * prWick * (CP + 1.25 * R) * mu / d
            val sc = mu / (rho * mix * (m / mid).pow(2.334) / (p / 1013.25)); val w = vapor(t)
            ta - (2.4073e6 - 2370 * (313.15 - m)) / (CP * AIR / WATER) * (w - e) / (p - w) * (PR / sc).pow(0.56) + (gain - SB * SOME * t.pow(4)) / h - t } }

    /** WBGT in °F from °F, %, mph, W/m2 and hPa at the station, with the sun [height] degrees up; NaN when a reading is missing or makes no sense. */
    fun wbgt(temp: Float, rh: Float, wind: Float, sun: Float, pressure: Float, height: Double): Float {
        if (temp.isNaN() || rh.isNaN() || wind.isNaN() || sun.isNaN() || temp !in -40f..140f || rh !in 1f..100f) return Float.NaN
        val p = if (pressure in 500f..1100f) pressure.toDouble() else 1000.0; val ta = (temp - 32) / 1.8 + 273.15; val e = rh / 100.0 * vapor(ta); val v = wind * 0.44704
        var cz = sin(Math.toRadians(height)); var s = 0.0; var beam = 0.0
        // with the sun low, the published split takes any light that is left for a strong beam from the side, and the place here is only near the station's: so no more beam than a clear sky lets through
        if (sun > 0) { val top = 1367 * cz; s = min(sun.toDouble(), max(200.0, 0.85 * top))
            if (cz > 0.00873) { val n = min(min(sun / top, 0.85), 1.15 * Sun.haurwitz(height) / top); if (n > 0) beam = exp(3 - 1.34 * n - 1.65 / n).coerceIn(0.0, 0.9) } }
        if (cz <= 0.00873) cz = 1.0
        val k = 0.1 * ta + 0.2 * globe(ta, e, p, v, s, beam, cz) + 0.7 * wick(ta, e, p, v, s, beam, cz)
        return ((k - 273.15) * 1.8 + 32).toFloat()
    }

    /** Takes readings one after another, oldest first. Wind and sun are means of the last 10 minutes: the real thermometers are slow, and single readings jump about. */
    class Run(private val lat: Double, private val lon: Double) {
        private val t = LongArray(64); private val w = FloatArray(64); private val s = FloatArray(64); private var from = 0; private var to = 0
        fun next(at: Long, temp: Float, rh: Float, wind: Float, sun: Float, pressure: Float): Float {
            if (sun.isNaN() || wind.isNaN()) return Float.NaN
            if (to - from == 64) from++; (to++ and 63).let { t[it] = at; w[it] = wind; s[it] = sun }; while (t[from and 63] < at - 600) from++
            var a = 0f; var b = 0f; for (i in from until to) { a += w[i and 63]; b += s[i and 63] }; val n = to - from
            return wbgt(temp, rh, a / n, b / n, pressure, Sun.height(at, lat, lon)) }
    }
    /** One for each of the readings in [r]; all NaN without a place. */
    fun line(r: Readings): FloatArray { val (lat, lon) = Climate.place ?: return FloatArray(r.size) { Float.NaN }; val run = Run(lat, lon); val a = r[Field.TEMP]; val b = r[Field.RH]; val c = r[Field.WIND]; val d = r[Field.SOLAR]; val e = r[Field.PABS]
        return FloatArray(r.size) { run.next(r.t[it], a[it], b[it], c[it], d[it], e[it]) } }
}
