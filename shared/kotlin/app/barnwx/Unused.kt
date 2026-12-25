package app.barnwx

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Something that arrived and could not be used: its name in Ambient's record, what it said, why it was left out, and when it last came. */
class Issue(val name: String, val value: String, val why: String, val t: Long) {
    /** Says it in one line. */
    val text get() = name + (if (value.isEmpty()) "" else " = $value") + ": $why"
}

/** Every value that is not stored, with the reason, for the app to show. One row of meta holds the list. It is there for a sensor BarnWX has never seen; the faults known sensors report are left out without a word. */
object Unused {
    const val UNKNOWN = "this version of BarnWX does not know it"
    /** Faults these sensors are known for: never listed. */
    const val EVENT = "no rain event brings that much"
    const val STRIKE = "it is not a recent time"
    const val SENSOR = "the sensor reports an error"
    const val FROM = "it comes from a sensor that reports an error"
    private val faults = setOf(EVENT, STRIKE, SENSOR, FROM)
    /** Sent with every reading, but not readings. The passkey, location and addresses must never be shown or stored. */
    private val aside = setOf("dateutc", "date", "tz", "time", "loc", "passkey", "macaddress", "deviceid", "device")

    /** Newest first. */
    var list by mutableStateOf<List<Issue>>(emptyList())
        private set

    fun known(name: String) = name.lowercase() in aside || Field.entries.any { it.ambient == name }

    fun load(db: Sql) { list = read(db) }

    private fun read(db: Sql): List<Issue> = (db.query("SELECT v FROM meta WHERE k = 'unused'") { if (it.next()) it.getString(0) else null } ?: "").lines()
        .mapNotNull { l -> l.split('\t').takeIf { it.size == 4 }?.let { Issue(it[0], it[1], it[2], it[3].toLongOrNull() ?: 0) } }
        .filter { it.why !in faults }.filterNot { it.why == UNKNOWN && known(it.name) }                     // an update has learned it since

    /** Adds to the list; the newest of each name and reason stays. */
    @Synchronized
    fun report(db: Sql, found: List<Issue>) {
        val new = found.filter { it.why !in faults }; val old = read(db)
        if (new.isEmpty()) { if (list.size != old.size) list = old; return }
        val now = (old + new).groupBy { it.name to it.why }.map { (_, q) -> q.maxBy { it.t } }.sortedWith(compareByDescending<Issue> { it.t }.thenBy { it.name }).take(200)
        if (now.map { it.text to it.t } == old.map { it.text to it.t }) return
        db.put("meta", "REPLACE", "k" to "unused", "v" to now.joinToString("\n") { q -> listOf(q.name, q.value, q.why, "${q.t}").joinToString("\t") { it.replace(Regex("[\\t\\r\\n]"), " ") } })
        list = now
    }
}
