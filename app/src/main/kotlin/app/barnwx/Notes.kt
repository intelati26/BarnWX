package app.barnwx

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.*
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat

/** The user's own alerts as notifications; a new one of the same alert takes the place of the last. */
object Notes {
    private const val CHANNEL = "alerts"; private const val CURRENT = "current"; private const val NOW = 50; private const val FIRST = 100          // the numbers below are the download's
    private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java)
    fun allowed(c: Context) = manager(c).areNotificationsEnabled() && manager(c).getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    /** In its top line stands when the phone looked: that is about every 15 minutes, so what it tells of can be older. */
    fun show(c: Context, notes: List<Watch.Note>) {
        if (notes.isEmpty()) return; val m = manager(c)
        m.createNotificationChannel(NotificationChannel(CHANNEL, "Your alerts", NotificationManager.IMPORTANCE_HIGH).apply { description = "The alerts you set in BarnWX" })
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        for (n in notes) m.notify(FIRST + n.id, NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.icon_note).setContentTitle(n.title).setContentText(n.text).setStyle(NotificationCompat.BigTextStyle().bigText(n.text)).setSubText("Updated ${clockTime(System.currentTimeMillis() / 1000)}")
            .setWhen(n.t * 1000).setShowWhen(true).setContentIntent(open).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build())
    }

    /** Shows the current weather, or takes it away when it was turned off. Silent, and the temperature is its icon. */
    fun current(c: Context) {
        val m = manager(c); val db = Db.shared(PhonePlace(c)); if (!NowNote.wanted(db.sql)) { m.cancel(NOW); return }
        Units.load(db.sql); val last = db.lastTime() ?: return; val live = Live.latest?.takeIf { it.first > last && it.first - last < 7200 }
        val r = db.readings(last - 1800, last + 1, "notification").let { if (live == null) it else it.plus(live.first, live.second) }; val now = System.currentTimeMillis() / 1000
        val w = NowNote.words(r, db.rainOn(Daily.dayOf(now, zone)), now, if (Airport.home(db.sql) != null) Airport.LATE else 2700) ?: return
        m.createNotificationChannel(NotificationChannel(CURRENT, "Current weather", NotificationManager.IMPORTANCE_LOW).apply { description = "The temperature in the status bar"; setShowBadge(false) })
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        m.notify(NOW, NotificationCompat.Builder(c, CURRENT).setSmallIcon(IconCompat.createWithBitmap(icon(w.short))).setContentTitle(w.title).setContentText(w.text).setSubText(if (w.short == "?") null else "at ${clockTime(r.t.last())}").setShowWhen(false)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setSilent(true).setPriority(NotificationCompat.PRIORITY_LOW).setVisibility(NotificationCompat.VISIBILITY_PUBLIC).build())
    }
    /** Android draws the status bar's icons from their shape alone, so this is white on nothing. */
    private fun icon(text: String): Bitmap { val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888); val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); textSize = 76f }
        p.textSize *= minOf(1f, 94f / p.measureText(text)); val box = Rect().also { p.getTextBounds(text, 0, text.length, it) }; Canvas(b).drawText(text, 48f, 48f - box.exactCenterY(), p); return b }
}
