package app.barnwx

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect

class MainActivity : ComponentActivity() {
    companion object { var visible = false; private set }
    override fun onStart() { super.onStart(); visible = true }
    override fun onStop() { visible = false; super.onStop() }
    private val allow = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}          // a no only hides the notification

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prepare()
        enableEdgeToEdge()
        val place by lazy { PhonePlace(applicationContext) }
        val bench = intent.getBooleanExtra("bench", false)
        setContent {
            LaunchedEffect(Live.want != null, Watch.changes, NowNote.on) {          // asked when a download or an alert first needs it, not at the start
                if ((Live.want != null || NowNote.on || Watch.changes > 0 && Watch.rules.isNotEmpty()) && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) allow.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            Root(place, bench,
                bars = { dark ->      // status and navigation bar icons must contrast with the chosen theme, not the phone's
                    val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    enableEdgeToEdge(style, style)
                },
                drawn = {
                    logBench("first frame with data at +${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()} ms since process start")
                    reportFullyDrawn()
                    place.updated()
                })
        }
    }
}
