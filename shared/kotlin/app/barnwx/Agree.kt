package app.barnwx

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.IOException
import java.time.LocalDate
import kotlin.math.abs

/**
 * How well the user's station and the chosen airport agree over weeks, after station_compare.py of StationComparisonScripts: each report beside the reading nearest to it.
 * The same numbers and graphs as on the Area page. The reports are kept in memory only.
 */
object Agree {
    /** A report and a reading further apart than this, in seconds, are not compared: station_compare.py's own limit between two stations. */
    const val APART = 300L
    private const val PART = 120 * 86400L                      // asked for at once, as in Airport
    private const val AGAIN = 3600L
    val spans = listOf(30 to "30 days", 120 to "120 days", 365 to "1 year")
    var days by mutableIntStateOf(30)
    var pairs by mutableStateOf<List<AreaHour>?>(null); private set
    var said by mutableStateOf(""); private set
    private var have: Triple<String, Int, Long>? = null

    /** The airport's reports against the readings. An hour counts once, by its first report, so that an airport with three an hour does not weigh more in some hours. */
    internal fun pair(r: Readings, reports: List<Pair<Long, Array<Long?>>>): List<AreaHour> {
        val temp = r[Field.TEMP]; val dew = r[Field.DEW]; val wind = r[Field.WIND]; val seen = HashSet<Long>()
        // only readings with a temperature: one without must not stand in the way of the next
        val at = r.t.indices.filter { !temp[it].isNaN() }.toIntArray(); val t = LongArray(at.size) { r.t[at[it]] }
        return reports.mapNotNull { (time, v) -> val there = v[Field.TEMP.ordinal]?.let { it / Field.TEMP.scale } ?: return@mapNotNull null
            val k = nearest(t, time); if (k < 0 || abs(t[k] - time) > APART || !seen.add(time / 3600)) return@mapNotNull null; val i = at[k]
            AreaHour(time, temp[i] - there, wind[i], v[Field.DEW.ordinal]?.let { dew[i] - it / Field.DEW.scale } ?: Float.NaN, there) }
    }

    suspend fun fetch(db: Db, now: Long = System.currentTimeMillis() / 1000) {
        val s = Elsewhere.site; val n = days; if (s == null) { pairs = null; have = null; said = ""; return }
        have?.let { (id, d, at) -> if (id == s.id && d == n && now - at < AGAIN) return }
        if (have?.first != s.id) pairs = null
        val from = maxOf(now - n * 86400L, withContext(Dispatchers.IO) { db.sql.query("SELECT MIN(t) FROM obs") { if (it.next() && !it.isNull(0)) it.getLong(0) else now } })
        try { said = "Fetching ${s.name}"; val got = ArrayList<Pair<Long, Array<Long?>>>(); var a = from
            while (a < now) { val b = minOf(a + PART, now); got += Airport.reports(db.sql, s, a, b); a = b }
            val r = withContext(Dispatchers.IO) { db.readings(from - APART, now + 1, "against an airport", listOf(Field.TEMP, Field.DEW, Field.WIND)) }
            pairs = withContext(Dispatchers.Default) { pair(r, got.distinctBy { it.first }) }; have = Triple(s.id, n, now); said = ""
        } catch (e: IOException) { said = "${s.name} not fetched: ${e.why}" } catch (e: CancellationException) { said = ""; throw e }
    }
}

/** The user's station against the airport over weeks or a year, under the graphs of the compare page. */
@Composable
internal fun AgreeCard(h: Home, go: (LocalDate) -> Unit) {
    val site = Elsewhere.site ?: return; val c = look(); LaunchedEffect(h.db, site, Agree.days) { delay(400); Agree.fetch(h.db) }
    Card {
        Text("How you compare with ${site.name}", color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Row { Agree.spans.forEach { (n, name) -> Choice(name, Agree.days == n) { Agree.days = n } } }
        if (Agree.said.isNotEmpty()) Small(Agree.said)
        val gaps = Agree.pairs ?: return@Card
        if (gaps.size < 20) { Small("Too few reports close to a reading of yours to compare."); return@Card }
        val f = remember(gaps) { fit(gaps) }
        Small("${"%,d".format(java.util.Locale.US, f.n)} hourly reports since ${gaps[0].date.format(dayName)}, each beside your reading within ${Agree.APART / 60} minutes of it. Correlation ${num(f.r, 3)}, RMSE ${Show.GAP(f.rmse, 1)}.")
        Verdict(gaps, "the airport", null, go)
        if (gaps.size < 240) Small("The graphs need at least 240 hours in common.")
    }
}
