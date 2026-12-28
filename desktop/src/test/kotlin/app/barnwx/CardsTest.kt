package app.barnwx

import app.barnwx.Cards.One
import kotlin.test.*

/** The order, sizes and hiding of the front page's cards. */
class CardsTest {
    private val now = listOf(Cards.GRAPH, "wind", "rh", "pres", Cards.SUN, Cards.INDOORS, "in")
    private fun keys(l: List<One>) = l.map { it.key }

    @Test fun withoutASettingItIsAsItComes() { val l = Cards.order(emptyList(), now); assertEquals(now, keys(l)); assertEquals(listOf(3, 1, 1, 1, 3, 3, 1), l.map(Cards::span)) }
    @Test fun aSettingComesBackAsItWas() { val l = listOf(One("rh", 2), One("wind", 1, true), One(Cards.GRAPH, 4)); assertEquals(l, Cards.parse(Cards.text(l))); assertEquals(3, Cards.span(l[2])); assertEquals(listOf(One("a", 4)), Cards.parse("a:9;;x;b:;a:1;-:2")) }
    @Test fun aNewSensorGoesWhereItWouldAndOneThatIsAwayKeepsItsPlace() {
        val l = Cards.order(listOf(One("pres", 1), One("soil1", 2), One("wind", 3, true), One(Cards.GRAPH, 3)), now); assertEquals(listOf("pres", Cards.SUN, Cards.INDOORS, "in", "soil1", "wind", "rh", Cards.GRAPH), keys(l)); assertTrue(l.first { it.key == "wind" }.hidden); assertEquals(l, Cards.order(l, now)) }
    @Test fun aSizeACardCannotHaveIsItsUsual() = assertEquals(listOf(1, 3, 3), Cards.order(listOf(One("wind", 4), One(Cards.SUN, 1), One(Cards.GRAPH, 2)), listOf("wind", Cards.SUN, Cards.GRAPH)).map { it.size })
    @Test fun movingTakesThePlace() { val l = Cards.order(emptyList(), listOf("a", "b", "c", "d")); assertEquals(listOf("b", "c", "a", "d"), keys(Cards.move(l, "a", "c"))); assertEquals(listOf("a", "d", "b", "c"), keys(Cards.move(l, "d", "b"))); assertEquals(l, Cards.move(l, "a", "x")); assertEquals(l, Cards.move(Cards.move(l, "a", "c"), "a", "b")) }
    @Test fun rowsFillUp() { assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3, 4, 5), listOf(6)), Cards.rows(listOf(3, 2, 1, 1, 1, 1, 2))); assertEquals(listOf(listOf(0, 1), listOf(2)), Cards.rows(listOf(1, 1, 3))); assertTrue(Cards.rows(emptyList()).isEmpty()) }
}
