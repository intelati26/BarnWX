package app.barnwx

import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "BarnWX", state = rememberWindowState(width = 1200.dp, height = 860.dp),
        onKeyEvent = { it.type == KeyEventType.KeyDown && it.key == Key.Escape && goBack() }) {
        Root(remember { ComputerPlace() }, drawn = { logBench("first screen with data") })
    }
}
