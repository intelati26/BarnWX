package app.barnwx

import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlin.system.exitProcess

private val icon = BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(object {}.javaClass.getResourceAsStream("/icon.png")!!.readBytes()).toComposeImageBitmap())

fun main(args: Array<String>) { if (args.size == 2 && args[0] == "--check") exitProcess(selfCheck(java.io.File(args[1]))); prepare(); application {
    Window(onCloseRequest = ::exitApplication, title = "BarnWX", icon = icon, state = rememberWindowState(width = 1200.dp, height = 860.dp),
        onKeyEvent = { it.type == KeyEventType.KeyDown && it.key == Key.Escape && goBack() }) {
        Root(remember { ComputerPlace() }, drawn = { logBench("first screen with data") })
    }
} }
