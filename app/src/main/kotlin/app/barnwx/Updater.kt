package app.barnwx

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

const val updateWord = "Update"

/** The test build is of any branch, so no release is newer than it. */
@Composable
fun installed(): Installed? { val context = LocalContext.current.applicationContext
    return remember { if (context.packageName.endsWith(".test")) null else context.packageManager.getPackageInfo(context.packageName, 0).let { Installed(PackageInfoCompat.getLongVersionCode(it).toInt(), it.versionName.orEmpty(), context.packageName.endsWith(".alpha")) } } }

/** Downloads a build and hands it to Android, which asks the user and checks that it is signed with this app's key. */
@Composable
fun rememberUpdate(): suspend (Updates.Build) -> Unit { val context = LocalContext.current.applicationContext
    return remember { { b ->
        if (!context.packageManager.canRequestPackageInstalls()) {
            Updates.said = "Android asks this once: allow BarnWX to install apps, then come back and tap Update again"
            context.startActivity(Intent(ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else { val f = Updates.download(b, File(context.cacheDir, "update")); Updates.said = "Android asks before it installs"; withContext(Dispatchers.IO) { hand(context, f) } }
    } } }

private fun hand(context: Context, f: File) {
    val installer = context.packageManager.packageInstaller
    installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }          // left by one that was called off
    val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(context.packageName) })
    installer.openSession(id).use { s ->
        s.openWrite("update", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o) }; s.fsync(o) }
        // Android writes its answer into the intent, so it has to be one that can be changed; it names this app's own receiver
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        s.commit(PendingIntent.getBroadcast(context, id, Intent(context, UpdateReceiver::class.java), flags).intentSender)
    }
}

/** Android's answer: its question to the user, or why it was not installed. After a success this app has been replaced. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val ask = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                ask?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Updates.said = ""
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updates.said = "Not installed. Tap Update to try again"
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> Updates.said = "Android refused it: it is signed with another key or not for this phone"
            else -> Updates.said = "Not installed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Android gave no reason"}"
        }
    }
}
