package app.barnwx

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.cancellation.CancellationException

/** What went wrong, for the user: many errors of Java's own have no message, or a technical one. */
val Throwable.why: String get() = when (this) { is UnknownHostException -> "no connection"; is SocketTimeoutException -> "it took too long"; is EOFException -> "it was cut short"; else -> message ?: javaClass.name }

/** Runs [block] and gives [wrong] the reason when something cannot be fetched or read. Being stopped is not a failure. */
inline fun tried(wrong: (String) -> Unit, block: () -> Unit) {
    try { block() } catch (e: IOException) { wrong(e.why) } catch (e: CancellationException) { throw e } catch (e: RuntimeException) { wrong("the answer could not be read") }
}

/** Replaces this file in one step, so that a stop halfway leaves the old one. */
fun File.swap(b: ByteArray) { parentFile?.mkdirs(); val part = File("$path.part"); part.writeBytes(b); Files.move(part.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING) }
