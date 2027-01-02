package app.barnwx

/**
 * Front cards the user makes, one for any reading the station sends. What a reading is called, its unit and its decimals come from the list the alerts choose from ([Sense]),
 * so a sensor the app learns of later can have a card without more work here. They stand in the setting of the other cards, by the key of their reading.
 */
object Own {
    private const val MARK = "own_"
    fun key(s: Sense) = MARK + s.key
    fun made(key: String) = key.startsWith(MARK)
    fun sense(key: String, seen: Set<Field>) = if (made(key)) Sense.all(seen).firstOrNull { key(it) == key } else null
    /** Whether it reads something inside the house. */
    fun indoors(key: String) = made(key) && Field.entries.firstOrNull { MARK + it.col == key }?.let { Places.indoors(it) } == true

    private fun values(s: Sense, r: Readings) = when { s.key == "feels" -> r.feels10; s.key == Heat.KEY -> r.heat; s.field == Field.LDIST -> r.strikeDist; else -> r[s.field!!] }
    private fun least(s: Sense) = when (s.show) { Show.TEMP -> 5f; Show.PRESS -> 4f; Show.RAIN -> 0.2f; Show.PLAIN -> if (s.words != null) 1f else s.step; else -> 10f }
    private fun say(s: Sense, v: Float) = if (v.isNaN()) "-" else if (s.words != null || s.show == Show.TEMP) s.say(v) else s.show.n(v, s.dec)

    /** The cards among [cards] that the sensors in [seen] can fill. */
    fun tiles(r: Readings, seen: Set<Field>, cards: List<Cards.One>): List<Tile> {
        val keys = cards.map { it.key }.filter(::made); if (keys.isEmpty()) return emptyList(); val by = Sense.all(seen).associateBy(::key)
        return keys.mapNotNull { k -> by[k]?.let { s -> val v = values(s, r); Tile(k, s.name, say(s, v.lastOrNull { !it.isNaN() } ?: Float.NaN), s.tag, v, least(s), "last 24 hours") { say(s, it) } } }
    }
    /** What a tap on the card of [s] opens: the graph among [all] that draws this reading, or else one of its own. */
    fun graph(s: Sense, all: List<Panel>): Panel = all.firstOrNull { p -> when (s.key) { "feels" -> p.id == "feels"; Heat.KEY -> p.id == "wbgt"; else -> p.series.any { it.need == s.field } } }
        ?: Panel(key(s), s.name, s.show, s.tag, s.dec, listOf(Series("Reading", slotColor(1), need = s.field!!) { values(s, it) }), emptyList(), if (s.show == Show.TEMP || s.show == Show.PRESS) null else 0f, null, least(s), false, false, s.words, { null })

    /** [list] with a card for the reading [key], after the last sensor's card that is on its side of the house. */
    fun add(list: List<Cards.One>, key: String): List<Cards.One> { if (list.any { it.key == key }) return list
        val at = list.indexOfLast { it.key !in Cards.pages && Places.tile(it.key) == indoors(key) }; return list.toMutableList().apply { add(if (at < 0) size else at + 1, Cards.One(key, 1)) } }
}
