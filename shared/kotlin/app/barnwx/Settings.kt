package app.barnwx

/**
 * Everything the user can change. A setting is read and written here, and is then
 * part of every backup without more work. Names of secrets must end in "_key" or "_token": those never leave the device.
 */
object Settings {
    private fun secret(name: String) = name.endsWith("_key") || name.endsWith("_token")

    fun get(db: Sql, name: String): String? =
        db.query("SELECT v FROM settings WHERE k = ?", name) { if (it.next()) it.getString(0) else null }

    fun set(db: Sql, name: String, value: String) {
        db.put("settings", "REPLACE", "k" to name, "v" to value)
    }

    fun remove(db: Sql, name: String) = db.exec("DELETE FROM settings WHERE k = ?", name)

    /** A setting from a backup: only if this phone has not set it itself. */
    fun restore(db: Sql, name: String, value: String) {
        if (!secret(name)) db.put("settings", "IGNORE", "k" to name, "v" to value)
    }

    fun forBackup(db: Sql): List<Pair<String, String>> =
        db.query("SELECT k, v FROM settings ORDER BY k") { c -> buildList { while (c.next()) add(c.getString(0) to c.getString(1)) } }
            .filterNot { secret(it.first) }
}
