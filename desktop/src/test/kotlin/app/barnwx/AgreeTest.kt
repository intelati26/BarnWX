package app.barnwx

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.sql.DriverManager
import java.time.*
import java.util.Collections
import kotlin.math.abs
import kotlin.test.*

/** The station against an airport over weeks, all made up. The expected numbers were worked out by station_compare.py itself (pair and compare_stats, 5 minutes) from the same readings. */
class AgreeTest {
    private val t0 = 1_790_000_400L / 3600 * 3600
    private fun readings(t: LongArray, temp: FloatArray, dew: FloatArray = FloatArray(t.size) { Float.NaN }) = Readings(t.first(), t.last() + 1, t, Array(Field.entries.size) { f -> when (Field.entries[f]) { Field.TEMP -> temp; Field.DEW -> dew; else -> FloatArray(t.size) { Float.NaN } } })
    private fun report(t: Long, temp: Long?, dew: Long? = null) = t to arrayOfNulls<Long>(Field.entries.size).also { it[Field.TEMP.ordinal] = temp; it[Field.DEW.ordinal] = dew }

    @Test fun theNumbersAreThoseOfStationCompare() {
        val own = (0 until 30 * 288).filter { it !in 2000 until 2100 }; val r = readings(LongArray(own.size) { t0 + own[it] * 300L }, FloatArray(own.size) { k -> val i = own[k].toLong(); (400 + abs(i % 288 - 144) * 2 + i * i * 3 % 37) / 10f })
        val f = fit(Agree.pair(r, (0L until 720).map { h -> report(t0 + h * 3600 + 3180, 420 + abs(h % 24 - 12) * 21 + h * h * 7 % 41) }))
        assertEquals(711, f.n); for ((want, got) in listOf(-0.386779 to f.bias, 2.343179 to f.typical, 2.826273 to f.rmse, -5.878020 to f.lo, 5.104461 to f.hi, 0.945892 to f.r, 1.151209 to f.slope, -8.931399 to f.base)) assertEquals(want, got.toDouble(), 0.0005) }
    @Test fun onlyAReadingWithinFiveMinutesCounts() { val r = readings(longArrayOf(t0, t0 + 3600), floatArrayOf(50f, 52f))
        val p = Agree.pair(r, listOf(report(t0 + 300, 480), report(t0 + 3600 + 301, 480))); assertEquals(listOf(t0 + 300), p.map { it.t }); assertEquals(2f, p[0].gap, 0.001f) }
    @Test fun aReadingWithoutATemperatureStandsInNoOnesWay() { val p = Agree.pair(readings(longArrayOf(t0, t0 + 200), floatArrayOf(50f, Float.NaN)), listOf(report(t0 + 180, 480))); assertEquals(2f, p.single().gap, 0.001f) }
    @Test fun anHourCountsOnce() { val r = readings(LongArray(13) { t0 + it * 300L }, FloatArray(13) { 50f }); assertEquals(listOf(48f), Agree.pair(r, listOf(report(t0 + 900, 480), report(t0 + 2100, 470), report(t0 + 3300, 460))).map { it.area }) }
    @Test fun aReportWithoutDewPointStillHasItsTemperature() { val r = readings(longArrayOf(t0, t0 + 3600), floatArrayOf(50f, 50f), floatArrayOf(40f, 40f)); val p = Agree.pair(r, listOf(report(t0, 480, 390), report(t0 + 3600, 480), report(t0 + 7200, null, 390))); assertEquals(1f, p[0].dew, 0.001f); assertTrue(p[1].dew.isNaN()); assertEquals(2, p.size) }

    /** A year is asked for in parts, from the first reading on, and not again within the hour. */
    @Test fun onlyWhatCanBeComparedIsAskedFor() = runBlocking {
        val now = System.currentTimeMillis() / 1000 / 3600 * 3600; val first = now - 200 * 86400L; val asked = Collections.synchronizedList(ArrayList<Pair<Long, Long>>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { x -> fun at(k: String) = Instant.parse(Regex("$k=([^&]+)").find(x.requestURI.query)!!.groupValues[1]).epochSecond
            val a = at("sts"); val b = at("ets"); asked += a to b
            val text = (listOf("station,valid,tmpf,dwpf,relh,drct,sknt,gust,mslp,alti,p01i") + (a / 3600 * 3600 + 3600..b step 3600).map { "XYZ,${LocalDateTime.ofEpochSecond(it, 0, ZoneOffset.UTC).toString().replace('T', ' ').take(16)},48.00,41.00,71.00,180.00,10.00,,1013.00,30.00," }).joinToString("\n").toByteArray()
            x.sendResponseHeaders(200, text.size.toLong()); x.responseBody.write(text); x.close() }; start() }
        val dir = Files.createTempDirectory("barnwx").toFile(); val db = Db(object : Place { override val db = File(dir, "g.db"); override val scratch = File(dir, "s.db"); override val stamp: String? = null; override fun seed(to: File) {}; override fun connect(f: File): Sql = ComputerSql(DriverManager.getConnection("jdbc:sqlite:$f")) })
        try { db.sql.put("meta", "REPLACE", "k" to "airport_server", "v" to "http://127.0.0.1:${server.address.port}"); Elsewhere.load(db.sql); Elsewhere.choose(db.sql, Airport.Site("XYZ", "Made Up", 40.0, -100.0, true, LocalDate.of(2000, 1, 1)))
            Store.add(db.sql, (first..now step 1800).map { t -> t to arrayOfNulls<Long>(Field.entries.size).also { it[Field.TEMP.ordinal] = 500 } }); Agree.days = 365; Agree.fetch(db, now)
            assertEquals("", Agree.said); assertEquals(2, asked.size); assertEquals(first, asked.minOf { it.first }); assertTrue(asked.all { it.second - it.first <= 121 * 86400L })
            val p = Agree.pairs!!; assertTrue(p.size in 4790..4801, "${p.size}"); assertTrue(p.all { abs(it.gap - 2f) < 0.001f }); Agree.fetch(db, now + 60); assertEquals(2, asked.size)
            Elsewhere.choose(db.sql, null); Agree.fetch(db, now); assertNull(Agree.pairs)
        } finally { Agree.days = 30; Elsewhere.choose(db.sql, null); db.sql.close(); server.stop(0) } }
}
