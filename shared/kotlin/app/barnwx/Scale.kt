package app.barnwx

import kotlin.math.*

/** An upright scale from [lo] to [hi] and the round numbers marked on it, which need not be its ends. */
class Scale(val lo: Float, val hi: Float, val marks: List<Float>) { constructor(marks: List<Float>) : this(marks.first(), marks.last(), marks) }

/**
 * A scale that fits values from [lo] to [hi]: at least three marks, 1, 2, 5 or 10 (or 0.1, 20 and so on) apart, and ends rounded outward more finely than that,
 * so 47 to 83 is drawn from 45 to 85 with marks at 50, 60, 70 and 80. The scale is never more than about a third taller than the values. With [floor] it starts at [lo] itself, for what cannot be lower.
 */
fun fitted(lo: Float, hi: Float, floor: Boolean = false): Scale {
    var ten = 10f.pow(ceil(log10(hi - lo)).toInt())
    while (true) { for (n in listOf(5, 2, 1)) { val step = ten * n / 10; val end = step / (if (n == 5) 5 else if (n == 2) 4 else 2)
        val a = if (floor) lo else floor(lo / end + 1e-3f) * end; val b = ceil(hi / end - 1e-3f) * end
        val k0 = ceil(a / step - 1e-3f).toInt(); val k1 = floor(b / step + 1e-3f).toInt(); if (k1 - k0 >= 2 && b - a <= (hi - lo) * 1.35f) return Scale(a, b, (k0..k1).map { it * step }) }; ten /= 10 }
}
