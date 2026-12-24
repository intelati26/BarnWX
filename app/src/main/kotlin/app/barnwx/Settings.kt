package app.barnwx

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/**
 * Everything the user can change (so far the theme). A setting is read and written here, and is then
 * part of every backup without more work. Names of secrets must end in "_key" or "_token": those never leave the phone.
 */
object Settings {
    private fun secret(name: String) = name.endsWith("_key") || name.endsWith("_token")

    fun get(db: SQLiteDatabase, name: String): String? =
        db.rawQuery("SELECT v FROM settings WHERE k = ?", arrayOf(name)).use { if (it.moveToFirst()) it.getString(0) else null }

    fun set(db: SQLiteDatabase, name: String, value: String) {
        db.insertWithOnConflict("settings", null, row(name, value), SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** A setting from a backup: only if this phone has not set it itself. */
    fun restore(db: SQLiteDatabase, name: String, value: String) {
        if (!secret(name)) db.insertWithOnConflict("settings", null, row(name, value), SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun forBackup(db: SQLiteDatabase): List<Pair<String, String>> =
        db.rawQuery("SELECT k, v FROM settings ORDER BY k", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
            .filterNot { secret(it.first) }

    private fun row(name: String, value: String) = ContentValues().apply { put("k", name); put("v", value) }
}
