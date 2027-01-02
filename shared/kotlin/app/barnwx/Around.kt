package app.barnwx

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.IOException
import java.time.LocalDate

/**
 * The user's station against the picked nearby ones over weeks, after pair_matrix.py of StationComparisonScripts. Weather Underground keeps averages of each hour, so the user's readings are averaged too.
 * A finished day is asked for once while the app runs. Kept in memory only, like all that is known of those stations.
 */
object Around {
    val spans get() = Agree.spans
    var days by mutableIntStateOf(30)
    /** The picked station whose numbers are shown. */
    var which by mutableStateOf<String?>(null)
    var said by mutableStateOf(""); private set
    /** What is known of a station: every hour there is from one day to another, both included. */
    internal class Held(val hours: Map<Long, FloatArray>, val from: LocalDate, val to: LocalDate)
    private var held = emptyMap<String, Held>()
    /** One hour of the user's own. */
    internal class Mine(val temp: Float, val dew: Float, val wind: Float)
    internal class Shown(val mine: Map<Long, Mine>, val theirs: Map<String, Map<Long, FloatArray>>)
    internal var shown by mutableStateOf<Shown?>(null); private set
    /** Between two requests, milliseconds: the service is said to allow 30 a minute. Changed only by tests. */
    internal var pause = 2_100L

    internal fun forget() { held = emptyMap(); shown = null; said = ""; which = null }

    /** The stretches still to ask for, each next to what is there, so that a stop between two leaves no hole. */
    internal fun missing(h: Held?, from: LocalDate, to: LocalDate): List<Pair<LocalDate, LocalDate>> {
        val n = Neighbors.HISTORY - 1; val out = ArrayList<Pair<LocalDate, LocalDate>>()
        if (h != null) { var a = h.to.plusDays(1); while (a <= to) { val b = minOf(a.plusDays(n), to); out += a to b; a = b.plusDays(1) } }
        var b = h?.from?.minusDays(1) ?: to
        while (b >= from) { val a = maxOf(b.minusDays(n), from); out += a to b; b = a.minusDays(1) }
        return out
    }
    internal fun joined(h: Held?, part: Pair<LocalDate, LocalDate>, got: Map<Long, FloatArray>) = if (h == null) Held(got, part.first, part.second) else Held(h.hours + got, minOf(h.from, part.first), maxOf(h.to, part.second))

    /** The user's readings as averages of each hour that has some in both its halves. */
    internal fun hourly(r: Readings): Map<Long, Mine> {
        val temp = r[Field.TEMP]; val dew = r[Field.DEW]; val wind = r[Field.WIND]; val out = HashMap<Long, Mine>(); var i = 0
        fun mean(v: FloatArray, a: Int, b: Int): Float { var s = 0.0; var n = 0; for (k in a until b) if (!v[k].isNaN()) { s += v[k]; n++ }; return if (n == 0) Float.NaN else (s / n).toFloat() }
        while (i < r.size) { val h = Math.floorDiv(r.t[i], 3600L) * 3600; var j = i; var early = false; var late = false
            while (j < r.size && r.t[j] < h + 3600) { if (!temp[j].isNaN()) { if (r.t[j] < h + 1800) early = true else late = true }; j++ }
            if (early && late) out[h] = Mine(mean(temp, i, j), mean(dew, i, j), mean(wind, i, j)); i = j }
        return out
    }
    internal fun pair(mine: Map<Long, Mine>, theirs: Map<Long, FloatArray>): List<AreaHour> = theirs.keys.sorted().mapNotNull { h -> val m = mine[h] ?: return@mapNotNull null; val v = theirs.getValue(h); AreaHour(h, m.temp - v[0], m.wind, m.dew - v[1], v[0]) }

    /** One station against the middle of the others. Null [id]: the user's own. */
    internal class Stand(val id: String?, val n: Int, val all: Float, val night: Float, val afternoon: Float)
    /** Each station, the user's first, against the median of the others at the same hours, when at least two others are known: who stands apart, whoever it is. */
    internal fun stands(mine: Map<Long, Mine>, theirs: Map<String, Map<Long, FloatArray>>): List<Stand> {
        val all: List<Pair<String?, Map<Long, Float>>> = listOf(null to mine.mapValues { it.value.temp }) + theirs.map { (id, v) -> id to v.mapValues { it.value[0] } }
        return all.map { (id, own) -> val rest = all.filter { it.first != id }.map { it.second }
            val off = own.mapNotNull { (h, t) -> val o = rest.mapNotNull { it[h] }.sorted(); if (o.size < 2) null else AreaHour(h, t - (o[(o.size - 1) / 2] + o[o.size / 2]) / 2, Float.NaN) }
            fun mean(l: List<AreaHour>) = if (l.size < 20) Float.NaN else l.map { it.gap }.average().toFloat()
            Stand(id, off.size, mean(off), mean(off.filter { it.night }), mean(off.filter { it.afternoon })) }
    }

    suspend fun fetch(db: Db, today: LocalDate = LocalDate.now(zone)) {
        val picks = Neighbors.picks; if (!Neighbors.ready || picks.isEmpty()) return
        try {
            val first = withContext(Dispatchers.IO) { db.sql.query("SELECT MIN(t) FROM obs") { if (it.next() && !it.isNull(0)) it.getLong(0) else null } } ?: return
            val to = today.minusDays(1); val from = maxOf(today.minusDays(days.toLong()), java.time.Instant.ofEpochSecond(first).atZone(zone).toLocalDate()); if (from > to) return
            val a = from.atStartOfDay(zone).toEpochSecond(); val b = today.atStartOfDay(zone).toEpochSecond()
            val mine = withContext(Dispatchers.Default) { hourly(withContext(Dispatchers.IO) { db.readings(a, b, "against nearby stations", listOf(Field.TEMP, Field.DEW, Field.WIND)) }) }
            fun show() { shown = Shown(mine, picks.mapNotNull { p -> held[p.id]?.let { h -> p.id to h.hours.filterKeys { it in a until b } } }.toMap()) }
            show(); var wait = false
            for (p in picks) { val parts = missing(held[p.id], from, to)
                parts.forEachIndexed { k, part -> said = "Fetching ${p.name}" + if (parts.size > 1) ", ${k + 1} of ${parts.size} months" else ""
                    if (wait) delay(pause); wait = true
                    val got = withContext(Dispatchers.IO) { Neighbors.history(db.sql, p.id, part.first, part.second) }; held = held + (p.id to joined(held[p.id], part, got)) }
                if (parts.isNotEmpty()) show() }
            said = ""
        } catch (e: CancellationException) { throw e } catch (e: IOException) { said = "Not all fetched: ${e.why}" } catch (e: RuntimeException) { said = "Not all fetched: the answer could not be read" }
    }
}

/** The user's station against the picked nearby ones over weeks or a year, on the compare page. */
@Composable
internal fun AroundCard(h: Home, go: (LocalDate) -> Unit) {
    val c = look(); val picks = Neighbors.picks; LaunchedEffect(h.db, picks, Around.days) { delay(400); Around.fetch(h.db) }
    val on = picks.firstOrNull { it.id == Around.which } ?: picks.firstOrNull() ?: return
    Card {
        Text("How you compare with nearby stations", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Row { Around.spans.forEach { (n, name) -> Choice(name, Around.days == n) { Around.days = n } } }
        if (Around.said.isNotEmpty()) Small(Around.said)
        val s = Around.shown ?: return@Card
        val stands = figured(s) { Around.stands(s.mine, s.theirs).filter { !it.all.isNaN() } }.orEmpty()
        if (stands.size > 2) { Small("Each against the middle of the others, ${Show.TEMP.short}")
            @Composable fun row(head: Boolean, vararg cells: String) = Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) { cells.forEachIndexed { i, t ->
                Text(t, color = if (i == 0 || head) c.soft else c.ink, fontSize = if (head) 11.sp else 13.sp, textAlign = if (i == 0) TextAlign.Start else TextAlign.End, modifier = Modifier.weight(if (i == 0) 1.5f else if (i == 3) 1.25f else 0.9f)) } }
            row(true, "", "All", "Nights", "Afternoons")
            fun say(v: Float) = if (v.isNaN()) "-" else Show.GAP.off(v, 1)
            stands.forEach { x -> row(false, if (x.id == null) "Yours" else picks.firstOrNull { it.id == x.id }?.name ?: x.id, say(x.all), say(x.night), say(x.afternoon)) } }
        if (picks.size > 1) FlowRow { picks.forEach { p -> Choice(p.name, p.id == on.id) { Around.which = p.id } } }
        val gaps = figured(s, on.id) { s.theirs[on.id]?.let { Around.pair(s.mine, it) } } ?: return@Card
        if (gaps.size < 20) { if (Around.said.isEmpty()) Small("Too few hours in common with ${on.name} to compare."); return@Card }
        val f = remember(gaps) { fit(gaps) }
        Small("${"%,d".format(java.util.Locale.US, f.n)} hours in common with ${on.name} since ${gaps[0].date.format(dayName)}, up to yesterday, each an average of the hour. Correlation ${num(f.r, 3)}, RMSE ${Show.GAP(f.rmse, 1)}.")
        Verdict(gaps, on.name, null, go)
        if (gaps.size < 240) Small("The graphs need at least 240 hours in common.")
    }
}
