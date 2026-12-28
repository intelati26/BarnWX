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
val Throwable.why: String get() = when (this) { is UnknownHostException -> "no connection"; is SocketTimeoutException -> "it took too long"; is EOFException -> "it was cut short"; else -> { val m = message.orEmpty(); val name = javaClass.name
    if ("No space left" in m || "SQLITE_FULL" in m || "SQLiteFull" in name) "the storage is full" else if ("SQLITE_BUSY" in m || "Locked" in name) "another BarnWX is using the readings"
    else if (this is IOException) m.ifEmpty { name } else if ("SQL" in name) "the stored readings could not be read or written" else if (this is RuntimeException) "the answer could not be read" else m.ifEmpty { name } } }

/** The error itself, unless it only says that the work was stopped: that goes on up. For work that must never take the app down with it, whatever goes wrong. */
fun <E : Exception> E.real(): E = if (this is CancellationException) throw this else this

/** Runs [block] and gives [wrong] the reason when something cannot be fetched or read. Being stopped is not a failure. */
inline fun tried(wrong: (String) -> Unit, block: () -> Unit) {
    try { block() } catch (e: Exception) { wrong(e.real().why) }
}

/** Replaces this file in one step, so that a stop halfway leaves the old one. */
fun File.swap(b: ByteArray) { parentFile?.mkdirs(); val part = File("$path.part"); part.writeBytes(b); Files.move(part.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING) }
