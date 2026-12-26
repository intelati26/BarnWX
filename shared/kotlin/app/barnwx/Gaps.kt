package app.barnwx

/**
 * The stretches of time still to be asked of Ambient: the newest readings are fetched first, and what lies between them and the older ones is filled in behind.
 * Kept in the database, so that a stop at any point leaves nothing forgotten. Each is (from, to], in seconds.
 */
object Gaps {
    private const val KEY = "gaps"
    fun all(db: Sql): List<Pair<Long, Long>> = db.query("SELECT v FROM meta WHERE k = ?", KEY) { if (it.next()) it.getString(0) else "" }
        .split(',').mapNotNull { s -> val a = s.substringBefore('-').toLongOrNull(); val b = s.substringAfter('-').toLongOrNull(); if (a == null || b == null) null else a to b }
    private fun keep(db: Sql, all: List<Pair<Long, Long>>) = db.put("meta", "REPLACE", "k" to KEY, "v" to all.joinToString(",") { "${it.first}-${it.second}" })

    fun merge(all: List<Pair<Long, Long>>): List<Pair<Long, Long>> = all.filter { it.second > it.first }.sortedBy { it.first }.fold(emptyList()) { out, g ->
        val last = out.lastOrNull(); if (last != null && g.first <= last.second) out.dropLast(1) + (last.first to maxOf(last.second, g.second)) else out + g }
    fun without(all: List<Pair<Long, Long>>, from: Long, to: Long): List<Pair<Long, Long>> = all.flatMap { (a, b) -> listOf(a to minOf(b, from), maxOf(a, to) to b).filter { it.second > it.first } }

    @Synchronized fun add(db: Sql, from: Long, to: Long) = keep(db, merge(all(db) + (from to to)))
    @Synchronized fun done(db: Sql, from: Long, to: Long) = keep(db, without(all(db), from, to))
}
