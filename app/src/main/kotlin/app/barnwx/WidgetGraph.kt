package app.barnwx

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.TypedValue

/** The last 24 hours' temperature as pictures for the widget, which cannot draw by itself. They are white: the layout gives them their colors, by day and by night. */
class WidgetGraph private constructor(val line: Bitmap, val marks: Bitmap?, val words: String) {
    companion object {
        /** [wide] by [tall] dp; [full] with times, the highest and lowest value and the freezing point, otherwise a faint shape to go behind the numbers. Null when there is too little to draw. */
        fun draw(app: Context, r: Readings, wide: Int, tall: Int, full: Boolean): WidgetGraph? {
            val v = r[Field.TEMP]; val on = r.t.indices.filter { !v[it].isNaN() }; if (on.size < 6 || wide < 40 || tall < 24) return null
            val m = app.resources.displayMetrics; val dp = m.density; val w = (wide * dp).toInt(); val h = (tall * dp).toInt()
            fun picture() = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE; textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, m) }; val row = text.textSize * 1.25f
            val top = if (full) row else 4 * dp; val foot = if (full) h - row else h.toFloat(); val low = if (full) foot - row else h - 4 * dp          // the lowest value is written under the line, above the times
            if (low - top < 12 * dp) return null
            val hi = on.maxBy { v[it] }; val lo = on.minBy { v[it] }; val mid = (v[hi] + v[lo]) / 2; val half = maxOf(v[hi] - v[lo], 5f) / 2          // a still day stays nearly flat
            fun x(t: Long) = (t - r.from).toFloat() / (r.to - r.from) * w
            fun y(f: Float) = low - (f - mid + half) / (2 * half) * (low - top)
            val line = picture(); val c = Canvas(line); val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE; style = Paint.Style.STROKE; strokeWidth = 2 * dp; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND; if (!full) alpha = 115 }
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE; alpha = 38 }
            // a new stretch after every outage
            on.fold(ArrayList<ArrayList<Int>>()) { all, i -> if (all.isEmpty() || r.t[i] - r.t[all.last().last()] > r.gap) all += arrayListOf(i) else all.last() += i; all }.forEach { s ->
                val p = Path(); s.forEachIndexed { k, i -> if (k == 0) p.moveTo(x(r.t[i]), y(v[i])) else p.lineTo(x(r.t[i]), y(v[i])) }; c.drawPath(p, pen)
                if (!full) { p.lineTo(x(r.t[s.last()]), h.toFloat()); p.lineTo(x(r.t[s.first()]), h.toFloat()); p.close(); c.drawPath(p, fill) } }
            val words = "Last 24 hours: low ${Show.TEMP.n(v[lo])}, high ${Show.TEMP.n(v[hi])} degrees"
            if (!full) return WidgetGraph(line, null, words)
            val marks = picture(); val k = Canvas(marks); val thin = Paint().apply { color = WHITE; alpha = 60; strokeWidth = dp }
            fun name(s: String, at: Float, base: Float): Float { val n = text.measureText(s); val left = (at - n / 2).coerceIn(0f, maxOf(0f, w - n)); k.drawText(s, left, base, text); return left + n }
            var free = 0f
            axis(r.from, r.to).forEach { (t, s) -> k.drawLine(x(t), top, x(t), low, thin); if (minOf(x(t) - text.measureText(s) / 2, w - text.measureText(s)) >= free) free = name(s, x(t), h - text.descent()) + 6 * dp }
            name(Show.TEMP(v[hi]), x(r.t[hi]), y(v[hi]) - 3 * dp); if (Show.TEMP(v[lo]) != Show.TEMP(v[hi])) name(Show.TEMP(v[lo]), x(r.t[lo]), y(v[lo]) + row - 2 * dp)
            if (32f > v[lo] && 32f < v[hi]) { thin.alpha = 170; thin.style = Paint.Style.STROKE; thin.pathEffect = DashPathEffect(floatArrayOf(4 * dp, 3 * dp), 0f); k.drawPath(Path().apply { moveTo(0f, y(32f)); lineTo(w.toFloat(), y(32f)) }, thin); name(Show.TEMP(32f), w.toFloat(), y(32f) - 3 * dp) }
            return WidgetGraph(line, marks, words)
        }
        private const val WHITE = -1
    }
}
