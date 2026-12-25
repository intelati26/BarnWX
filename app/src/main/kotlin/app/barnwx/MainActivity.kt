package app.barnwx

import android.graphics.Color
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val place by lazy { PhonePlace(applicationContext) }
        val bench = intent.getBooleanExtra("bench", false)
        setContent {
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
