package app.barnwx

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.time.YearMonth
import kotlin.math.*

/**
 * `BarnWX --check report.txt`: tries out a packaged copy, whose libraries have had their unused parts taken out. In a folder of its own, with made-up readings and without the network,
 * it stores, reads and draws the pages, opens a window for a moment where there is a screen, writes what it did to the report and ends with 0, or 1 when something failed. The workflows run it on every package.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun selfCheck(report: File): Int {
    val said = StringBuilder(); var bad = 0
    fun step(name: String, what: () -> Unit) { try { what(); said.appendLine("ok      $name") } catch (e: Throwable) { bad++; said.appendLine("FAILED  $name\n${e.stackTraceToString()}") }; report.writeText(said.toString()) }
    val dir = Files.createTempDirectory("barnwx-check").toFile()
    try {
        prepare(); var home: Home? = null
        step("store and read") {
            val d = Db.shared(ComputerPlace(dir)); val now = System.currentTimeMillis() / 1000 / 300 * 300
            Store.add(d.sql, (now - 400 * 86400L..now step 1800).map { t -> t to arrayOfNulls<Long>(Field.entries.size).also { fun p(f: Field, v: Double) { it[f.ordinal] = (v * f.scale).roundToLong() }
                val s = sin(t / 13751.0); p(Field.TEMP, 55 + 25 * sin(t / 5022635.0) + 9 * s); p(Field.DEW, 40 + 4 * s); p(Field.RH, 60 - 20 * s); p(Field.WIND, 6 + 5 * s); p(Field.GUST, 10 + 8 * s); p(Field.DIR, 180 + 90 * s)
                p(Field.PRES, 1014 + 6 * s); p(Field.RDAY, 0.1); p(Field.SOLAR, max(0.0, 700 * s)); p(Field.TIN, 70.0) } })
            Climate.choose(d.sql, Climate.sites().first().id)
            val last = d.lastTime()!!; val r = d.readings(last - 86399, last + 1, "check").also { it.change = d.change24(it) }; val days = d.days()
            home = Home(d, d.count(), last, r, d.tempNear(last - 86400), days, DayContext(days), d.seen(last)); check(days.size > 390)
        }
        step("the window's thread") { runBlocking { withContext(Dispatchers.Main) {} } }
        val h = home ?: return 1
        val owner = object : LifecycleOwner { val g = LifecycleRegistry.createUnsafe(this); override val lifecycle: Lifecycle get() = g }; owner.g.currentState = Lifecycle.State.RESUMED
        fun draw(name: String, page: @Composable () -> Unit) = step("draw $name") {
            val s = ImageComposeScene(1000, 1400, Density(1.5f)) { CompositionLocalProvider(LocalLifecycleOwner provides owner) { Box(Modifier.fillMaxSize().background(look().page)) { page() } } }
            try { for (i in 0..6) { s.render(i * 50_000_000L).close(); Thread.sleep(40) } } finally { s.close() } }
        draw("Now") { Front(h, {}) {} }
        draw("Graphs") { val at = remember { mutableStateOf<Long?>(null) }; Page { panels(h.seen, h.days[0].date).forEach { PanelView(it, h.now, at) } } }
        draw("Calendar") { MonthCalendar(h, YearMonth.from(h.days[0].date), {}) {} }
        draw("Months") { MonthList(h) {} }; draw("Years") { Years(h) {} }; draw("Records") { Records(h) {} }; draw("Explore") { Explore(h) {} }; draw("Drought") { DroughtPage(h) }
        for (l in Csv.Lines.entries) step("CSV, ${l.label.lowercase()}") { check(Csv.write(h.db, l, Times.Since.MONTH, java.io.OutputStream.nullOutputStream()) > 0) }
        draw("Settings, folded") { Page { DataScreen(h.db, h.count, h.seen) {} } }
        Folds.all = true; draw("Explore, unfolded") { Explore(h) {} }          // all that is folded away is drawn as well
        step("an alert") { Watch.put(h.db.sql, Watch.Rule(0, "temp", Sense.Kind.ABOVE, 60f, 1)) }; draw("Alerts") { TimesPage(h, {}) {} }
        draw("Settings") { Page { DataScreen(h.db, h.count, h.seen) {} } }
        step("backup and import") { val out = java.io.ByteArrayOutputStream(); check(Store.export(h.db.sql, out) > 0); Store.import(h.db.sql, out.toByteArray().inputStream()) }
        if (java.awt.GraphicsEnvironment.isHeadless()) said.appendLine("no screen: no window tried")
        else step("a window") { var drawn = false; application(exitProcessOnExit = false) { Window(::exitApplication, title = "BarnWX") { Front(h, {}) {}; LaunchedEffect(Unit) { repeat(3) { withFrameNanos {} }; drawn = true; exitApplication() } } }; check(drawn) }
        step("close") { h.db.sql.close() }
    } finally { dir.deleteRecursively() }
    report.appendText("finished, $bad failed\n")
    return if (bad == 0) 0 else 1
}
