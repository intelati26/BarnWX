package app.barnwx

import app.barnwx.Cards.One
import kotlin.test.*

/** Front cards the user makes for any reading. */
class OwnCardTest {
    private fun readings(v: Map<Field, Float>) = Readings(0, 600, longArrayOf(0, 300), Array(Field.entries.size) { f -> FloatArray(2) { v[Field.entries[f]] ?: Float.NaN } })
    private fun of(vararg v: Pair<Field, Float>) = v.toMap().let { m -> Own.tiles(readings(m), m.keys, m.keys.map { One("own_${it.col}", 1) }).associateBy { it.key } }
    private val every = Field.entries.toSet()

    @Test fun eachKindOfReadingIsSaidInItsUnit() {
        val c = of(Field.AQID to 52f, Field.PM25D to 13.4f, Field.GMAX to 31f, Field.LEAK[0] to 1f, Field.RHAIR to 53f)
        assertEquals(listOf("Outdoor AQI, 24 hours", "52", ""), c.getValue("own_aqid").let { listOf(it.name, it.value, it.note) })
        assertEquals(listOf("13.4", "\u00B5g/m\u00B3"), c.getValue("own_pm25d").let { listOf(it.value, it.note) })
        assertEquals(Show.WIND.short, c.getValue("own_gmax").note); assertEquals("leak", c.getValue("own_${Field.LEAK[0].col}").value); assertEquals(listOf("53", "%"), c.getValue("own_rhair").let { listOf(it.value, it.note) })
    }
    /** Whatever the alerts can be about can have a card and a graph. */
    @Test fun everyReadingCanHaveOne() {
        val all = Sense.all(every); val r = readings(every.associateWith { 1f }); val c = Own.tiles(r, every, all.map { One(Own.key(it), 1) }); val graphs = panels(every)
        assertEquals(all.map(Own::key), c.map { it.key }); for (s in all) { val p = Own.graph(s, graphs); assertEquals(r.size, p.series[0].get(r).size, s.key) }
    }
    @Test fun onlyWhatWasAskedForAndIsThere() { assertTrue(Own.tiles(readings(emptyMap()), every, listOf(One("wind", 1))).isEmpty()); assertTrue(Own.tiles(readings(emptyMap()), setOf(Field.TEMP), listOf(One("own_co2", 1))).isEmpty()) }
    @Test fun aTapOpensTheGraphThatHasIt() {
        val graphs = panels(every); fun id(key: String) = Own.graph(Own.sense(key, every)!!, graphs).id
        assertEquals("pm25", id("own_pm25d")); assertEquals("rhair", id("own_rhair")); assertEquals("feels", id("own_feels")); assertEquals("own_aqi", id("own_aqi"))
    }
    @Test fun itStandsOnItsSideOfTheHouse() {
        val l = listOf(One(Cards.GRAPH, 3), One("wind", 1), One("rh", 1), One(Cards.SUN, 3), One(Cards.INDOORS, 3), One("in", 1))
        assertEquals(3, Own.add(l, "own_gmax").indexOfFirst { it.key == "own_gmax" }); assertEquals("own_co2ind", Own.add(l, "own_co2ind").last().key); assertTrue(Places.tile("own_co2ind")); assertFalse(Places.tile("own_gmax"))
        assertEquals(l + One("own_co2ind", 1), Own.add(Own.add(l, "own_co2ind"), "own_co2ind"))
    }
    @Test fun itIsKeptWithTheOthers() { val l = listOf(One("wind", 1), One("own_aqid", 2)); assertEquals(l, Cards.parse(Cards.text(l))); assertEquals(l, Cards.order(l, listOf("wind", "own_aqid"))) }
}
