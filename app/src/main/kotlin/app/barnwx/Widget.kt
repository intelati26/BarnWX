package app.barnwx

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.*
import java.io.IOException
import java.time.format.DateTimeFormatter

/** Temperature, feels like, today's rain and the last 24 hours on the home screen, from the stored readings, and the forecast when Today is on; tap opens the app. */
class Widget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val wait = goAsync()
        CoroutineScope(Dispatchers.IO).launch { try { draw(context) } finally { wait.finish() } }
    }
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = onUpdate(context, manager, intArrayOf(id))          // resized
    override fun onDisabled(context: Context) = Refresh.keep(context)       // the last one was removed

    companion object {
        /** Redraws every widget and keeps the background update going; does nothing when there is no widget. */
        fun draw(context: Context) = try { Refresh.keep(context.applicationContext); Notes.current(context.applicationContext); all(context) } catch (e: Exception) { logBench("widget: $e") }          // nobody asked for it just now: it must not bring the app down

        private fun all(context: Context) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app); val me = ComponentName(app, Widget::class.java)
            val ids = manager.getAppWidgetIds(me); if (ids.isEmpty()) return
            val db = Db.shared(PhonePlace(app)); Units.load(db.sql); val day = db.lastTime()?.let { db.readings(it - 86400, it + 1, "widget graph", listOf(Field.TEMP)) }
            ids.forEach { manager.updateAppWidget(it, sized(manager.getAppWidgetOptions(it)) { w, h -> view(app, w, h, day) }) }
        }

        /** One view for each size, in dp, that the home screen may show it at: it picks the right one when it is turned. */
        private fun sized(o: Bundle, make: (Int, Int) -> RemoteViews): RemoteViews {
            if (Build.VERSION.SDK_INT >= 31) {
                @Suppress("DEPRECATION") val all = o.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES).orEmpty().distinct().take(4)
                if (all.isNotEmpty()) return RemoteViews(all.associateWith { make(it.width.toInt(), it.height.toInt()) })
            }
            val (w0, w1, h0, h1) = listOf(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).map { o.getInt(it) }
            return if (w0 <= 0 || h1 <= 0) make(70, 70) else RemoteViews(make(w1, h0), make(w0, h1))          // lying down, upright
        }

        private fun tap(app: Context) = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)

        /** About the size of an icon: whole degrees, as large as they fit, and one line under them. */
        private fun small(app: Context, wide: Int, tall: Int, past: Readings?): RemoteViews {
            val v = RemoteViews(app.packageName, R.layout.widget_small); v.setOnClickPendingIntent(R.id.w_root, tap(app))
            val db = Db.shared(PhonePlace(app)); val last = db.lastTime()
            if (last == null) { v.setTextViewText(R.id.w_temp, "-"); v.setTextViewText(R.id.w_feels, "Tap to set up"); return v }
            val r = db.readings(last - 1800, last + 1, "widget"); val temp = r.last(Field.TEMP); v.setTextViewText(R.id.w_temp, Show.TEMP(temp))
            // an old reading must not pass for a current one: its time, or its day, takes the place of what it feels like
            val day = Daily.dayOf(last, zone); val old = System.currentTimeMillis() / 1000 - last > (if (Airport.home(db.sql) != null) Airport.LATE else 2700); val feels = r.feels10.lastOrNull { !it.isNaN() } ?: temp
            v.setTextViewText(R.id.w_feels, if (!old) "Feels ${Show.TEMP(feels)}" else if (day == java.time.LocalDate.now(zone)) clockTime(last) else day.format(DateTimeFormatter.ofPattern("d MMM")))
            if (past != null) WidgetGraph.draw(app, past, wide - 12, tall - 12, false)?.let { v.setImageViewBitmap(R.id.w_line, it.line); v.setViewVisibility(R.id.w_line, View.VISIBLE) }
            return v
        }

        /** [wide] by [tall] dp: in a low one the forecast takes the place of a line and the graph is behind the numbers. */
        private fun view(app: Context, wide: Int, tall: Int, past: Readings?): RemoteViews {
            if (wide < 150) return small(app, wide, tall, past)
            val full = tall >= 130
            val v = RemoteViews(app.packageName, if (full) R.layout.widget_tall else R.layout.widget); var more = ""
            v.setOnClickPendingIntent(R.id.w_root, tap(app))
            val db = Db.shared(PhonePlace(app)); val last = db.lastTime()
            if (last == null) { v.setTextViewText(R.id.w_temp, "-"); v.setTextViewText(R.id.w_time, "Open to add your station") }
            else {
                val r = db.readings(last - 1800, last + 1, "widget")
                val feels = r.feels10.lastOrNull { !it.isNaN() } ?: Float.NaN
                v.setTextViewText(R.id.w_temp, Show.TEMP(r.last(Field.TEMP), 1))
                v.setTextViewText(R.id.w_feels, "Feels ${Show.TEMP(feels)}")
                // an old reading must not pass for a current one: its day is shown as well
                val day = Daily.dayOf(last, zone); val today = day == java.time.LocalDate.now(zone)
                val rain = db.rainOn(day); v.setTextViewText(R.id.w_rain, "Rain ${Show.RAIN(rain, 2)}")
                v.setTextViewText(R.id.w_time, (if (today) "" else day.format(DateTimeFormatter.ofPattern("d MMM, "))) + clockTime(last))
                val now = System.currentTimeMillis() / 1000; val two = if (Today.wanted(db.sql)) { Forecast.load(db.sql); Forecast.next(now) } else emptyList()
                if (two.isNotEmpty()) {
                    val seen = db.sql.query("SELECT MAX(temp) FROM obs WHERE t >= ?", Daily.dayOf(now, zone).atStartOfDay(zone).toEpochSecond()) { if (it.next() && !it.isNull(0)) it.getInt(0) / Field.TEMP.scale else Float.NaN }
                    val bolt = Forecast.lightning(two, now, true); val temps = Forecast.temps(two, now, seen, true)
                    more = listOfNotNull(if (bolt == null) temps else temps.replace("High", "H").replace("Low", "L"), Forecast.chance(two, now, true), bolt).joinToString("  ")          // with lightning it needs the room
                }
                val low = more.isNotEmpty() && tall in 1..84; val wet = rain > 0f
                v.setViewVisibility(R.id.w_feels, if (low && wet) View.GONE else View.VISIBLE); v.setViewVisibility(R.id.w_rain, if (low && !wet) View.GONE else View.VISIBLE)
            }
            v.setTextViewText(R.id.w_more, more); v.setViewVisibility(R.id.w_more, if (more.isEmpty()) View.GONE else View.VISIBLE)
            if (past != null) WidgetGraph.draw(app, past, if (full) wide - 28 else wide - 20, if (full) tall - 12 - 54 - (if (more.isEmpty()) 0 else 18) else tall - 12, full)?.let { g ->
                v.setImageViewBitmap(R.id.w_line, g.line); v.setViewVisibility(R.id.w_line, View.VISIBLE)
                if (full) { v.setImageViewBitmap(R.id.w_marks, g.marks); v.setViewVisibility(R.id.w_marks, View.VISIBLE); v.setContentDescription(R.id.w_graph, g.words) } }
            return v
        }
    }
}

/** Fetches new readings about every 15 minutes (the shortest Android allows) while there is a widget or notification to show them or an alert to look after, then redraws the ones and checks the other. */
class Refresh : JobService() {
    private var work: Job? = null

    override fun onStartJob(p: JobParameters): Boolean {
        work = CoroutineScope(Dispatchers.IO).launch {
            try {
            val db = Db.shared(PhonePlace(applicationContext))
            try { if (Live.ready(db.sql)) Live.refresh(db.sql) } catch (e: Exception) { logBench("background update: ${e.real().why}") }
            if (Today.wanted(db.sql)) try { Forecast.update(db.sql, System.currentTimeMillis() / 1000, { Live.position(db.sql) }, Today::fetch) }
                catch (e: Exception) { logBench("forecast: ${e.real().why}") }          // the last one is shown until it is half a day old
            Widget.draw(applicationContext)
            try { Units.load(db.sql); Names.load(db.sql); Notes.show(applicationContext, Watch.check(db)) } catch (e: Exception) { logBench("alerts: ${e.real().why}") }
            try { if (Live.ready(db.sql)) for (i in 1..20) if (!Live.fill(db.sql)) break } catch (e: Exception) { logBench("older days: ${e.real().why}") }          // a few older days at a time
            } catch (e: Exception) { logBench("background update: ${e.real().why}") }
            jobFinished(p, false)
        }
        return true
    }
    override fun onStopJob(p: JobParameters): Boolean { work?.cancel(); return false }          // the next round catches up

    companion object {
        private const val ID = 1
        /** Starts it where it is needed, or ends it. Android forgets it after a forced stop, and after a restart unless it is told to keep it. */
        fun keep(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java); val widgets = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, Widget::class.java)).isNotEmpty()
            val sql = Db.shared(PhonePlace(context)).sql; if (!widgets && !Watch.any(sql) && !NowNote.wanted(sql)) { jobs.cancel(ID); return }
            if (jobs.getPendingJob(ID)?.isPersisted != true) jobs.schedule(JobInfo.Builder(ID, ComponentName(context, Refresh::class.java))
                .setPeriodic(15 * 60_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
        }
    }
}
