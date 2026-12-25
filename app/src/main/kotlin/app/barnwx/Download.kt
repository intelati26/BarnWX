package app.barnwx

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.*

/**
 * Keeps a download of older readings going while the app is out of sight, and shows how far it is. The download itself is [Live]'s;
 * this only holds the process and the processor awake for it. If the notification is not allowed the download goes on without one.
 */
class Download : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var awake: PowerManager.WakeLock? = null
    private var watch: Job? = null
    private var stopped = false
    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        // Android wants the notification at once after every start, whatever the start was for
        try { ServiceCompat.startForeground(this, RUNNING, note(Live.progress, true), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
        catch (e: IllegalStateException) { logBench("download notification: ${e.message}"); stopSelf(); return START_NOT_STICKY }          // the day's allowance is used up
        if (i?.action == STOP) { stopped = true; Live.stop() }
        if (watch == null) {
            awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "barnwx:download").apply { acquire(6 * 3600_000L) }
            watch = scope.launch {
                var said = ""
                while (Live.want != null) { if (Live.progress != said) { said = Live.progress; manager().notify(RUNNING, note(said, true)) }; delay(1000) }
                ServiceCompat.stopForeground(this@Download, ServiceCompat.STOP_FOREGROUND_REMOVE)
                if (!stopped && !MainActivity.visible) manager().notify(ENDED, note(Live.progress, false))
                withContext(Dispatchers.IO) { Widget.draw(applicationContext) }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15 and later allow this kind of work 6 hours a day. */
    override fun onTimeout(id: Int, type: Int) { Live.stop("Android's daily limit for background downloads was reached. Start it again to carry on.") ; ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf() }
    override fun onDestroy() { scope.cancel(); awake?.let { if (it.isHeld) it.release() } }

    private fun manager() = getSystemService(NotificationManager::class.java)
    private fun note(text: String, running: Boolean): Notification {
        manager().createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))          // no sound
        val open = PendingIntent.getActivity(this, 0, packageManager.getLaunchIntentForPackage(packageName), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.icon_note).setContentTitle((if (Live.last?.area == true) "area estimates" else "station readings").let { if (running) "Downloading $it" else "Download of $it ended" })
            .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open).setOnlyAlertOnce(true).setOngoing(running).setAutoCancel(!running)
            .apply { if (running) { setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                addAction(0, "Stop", PendingIntent.getService(this@Download, 1, Intent(this@Download, Download::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)) } }.build()
    }

    companion object {
        private const val CHANNEL = "download"; private const val STOP = "stop"; private const val RUNNING = 1; private const val ENDED = 2
        fun start(context: Context) {
            context.getSystemService(NotificationManager::class.java).cancel(ENDED)
            try { context.startForegroundService(Intent(context, Download::class.java)) } catch (e: IllegalStateException) { logBench("download service: ${e.message}") }          // out of sight already: it goes on as long as Android lets it
        }
    }
}
