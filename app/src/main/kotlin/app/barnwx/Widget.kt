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
import android.widget.RemoteViews
import kotlinx.coroutines.*
import java.io.IOException
import java.time.format.DateTimeFormatter

/** Temperature, feels like and today's rain on the home screen, from the stored readings; tap opens the app. */
class Widget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val wait = goAsync()
        CoroutineScope(Dispatchers.IO).launch { try { draw(context) } finally { wait.finish() } }
    }
    override fun onDisabled(context: Context) = Refresh.cancel(context)       // the last one was removed

    companion object {
        /** Redraws every widget and keeps the background update going; does nothing when there is no widget. */
        fun draw(context: Context) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app); val me = ComponentName(app, Widget::class.java)
            if (manager.getAppWidgetIds(me).isEmpty()) return
            Refresh.schedule(app)                              // Android forgets it after a restart or a forced stop
            val v = RemoteViews(app.packageName, R.layout.widget)
            v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
            val db = Db.shared(PhonePlace(app)); val last = db.lastTime()
            if (last == null) { v.setTextViewText(R.id.w_temp, "-"); v.setTextViewText(R.id.w_time, "Open to add your station") }
            else {
                val r = db.readings(last - 1800, last + 1, "widget")
                val feels = r.feels10.lastOrNull { !it.isNaN() } ?: Float.NaN
                v.setTextViewText(R.id.w_temp, "${num(r.last(Field.TEMP), 1)}\u00B0")
                v.setTextViewText(R.id.w_feels, "Feels ${num(feels, 0)}\u00B0")
                // an old reading must not pass for a current one: its day is shown as well
                val day = Daily.dayOf(last, zone); val today = day == java.time.LocalDate.now(zone)
                v.setTextViewText(R.id.w_rain, "Rain ${num(db.rainOn(day), 2)} in")
                v.setTextViewText(R.id.w_time, (if (today) "" else day.format(DateTimeFormatter.ofPattern("d MMM, "))) + clockTime(last))
            }
            manager.updateAppWidget(me, v)
        }
    }
}

/** Fetches new readings about every 15 minutes (the shortest Android allows) while there is a widget to show them, then redraws it. */
class Refresh : JobService() {
    private var work: Job? = null

    override fun onStartJob(p: JobParameters): Boolean {
        work = CoroutineScope(Dispatchers.IO).launch {
            val db = Db.shared(PhonePlace(applicationContext))
            try { if (Live.ready(db.sql)) Live.refresh(db.sql) } catch (e: IOException) { logBench("background update: ${e.message}") }
            Widget.draw(applicationContext)
            jobFinished(p, false)
        }
        return true
    }
    override fun onStopJob(p: JobParameters): Boolean { work?.cancel(); return false }          // the next round catches up

    companion object {
        private const val ID = 1
        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(ID) == null) jobs.schedule(JobInfo.Builder(ID, ComponentName(context, Refresh::class.java))
                .setPeriodic(15 * 60_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
        }
        fun cancel(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(ID)
    }
}
