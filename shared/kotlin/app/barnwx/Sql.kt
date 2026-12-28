package app.barnwx

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream

// What each platform supplies. Its Platform.kt also has: deviceName, followName, logBench(), Back(), rememberFiles(), rememberGive(), installed(), rememberUpdate(), updateWord.

/** Rows of a query, read forward only; columns count from 0. */
interface Rows {
    val count: Int
    fun next(): Boolean
    fun isNull(i: Int): Boolean
    fun getLong(i: Int): Long
    fun getInt(i: Int): Int
    fun getFloat(i: Int): Float
    fun getString(i: Int): String
}

/** One INSERT run many times; parameters count from 1. */
interface Insert : Closeable {
    fun clear()
    fun bind(i: Int, v: Long)
    /** True if a row went in, false if it was already there. */
    fun run(): Boolean
}

interface Sql : Closeable {
    fun <T> query(sql: String, vararg args: Any, read: (Rows) -> T): T
    fun exec(sql: String, vararg args: Any?)
    fun insert(sql: String): Insert
    fun <T> transaction(block: () -> T): T
}

/** Inserts one row; [or] is REPLACE or IGNORE, for a row whose key is already there. */
fun Sql.put(table: String, or: String, vararg row: Pair<String, Any?>) =
    exec("INSERT OR $or INTO $table (${row.joinToString(",") { it.first }}) VALUES (${row.joinToString(",") { "?" }})", *Array(row.size) { row[it].second })

/** Where the database lives and what seeds it. [stamp] changes when the seed may hold new readings; null means there is no seed. */
interface Place {
    val db: File
    val scratch: File
    val stamp: String?
    fun seed(to: File)
    fun connect(f: File): Sql
    /** Called when readings were added, for whatever shows them outside the app. */
    fun updated() {}
    /** Called when a long download has started: the platform keeps it alive once the app is out of sight. */
    fun downloading() {}
    /** Called when the user's own alerts changed: the platform looks after them once the app is out of sight, if it can. */
    fun watching() {}
    /** Shows the user's own alerts that have come true. */
    fun tell(notes: List<Watch.Note>) {}
}

/** Where a backup goes: [write] it, [read] it back, then [keep] it, or [drop] it when either failed. An older file of that name is only replaced by [keep], where the platform can do that. */
class Saving(val write: () -> OutputStream, val read: () -> InputStream, val keep: () -> Unit = {}, val drop: () -> Unit = {})

/** The platform's file windows. [share] writes a file by that name, hands it to other apps and returns the count written; null where there is no such thing. */
class Files(val share: ((String, (OutputStream) -> Int) -> Int)?, val save: (String) -> Unit, val open: () -> Unit)
