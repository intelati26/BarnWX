package app.barnwx

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/** The user's own alerts as notifications; a new one of the same alert takes the place of the last. */
object Notes {
    private const val CHANNEL = "alerts"; private const val FIRST = 100          // the numbers below are the download's
    private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java)
    fun allowed(c: Context) = manager(c).areNotificationsEnabled() && manager(c).getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    fun show(c: Context, notes: List<Watch.Note>) {
        if (notes.isEmpty()) return; val m = manager(c)
        m.createNotificationChannel(NotificationChannel(CHANNEL, "Your alerts", NotificationManager.IMPORTANCE_HIGH).apply { description = "The alerts you set in BarnWX" })
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        for (n in notes) m.notify(FIRST + n.id, NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.icon_note).setContentTitle(n.title).setContentText(n.text).setStyle(NotificationCompat.BigTextStyle().bigText(n.text))
            .setWhen(n.t * 1000).setShowWhen(true).setContentIntent(open).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build())
    }
}
