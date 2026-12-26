package app.barnwx

import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random
import kotlin.test.*

class ZoomTest {
    private val last = 1_792_000_000L
    @Test fun marksAreInOrderInsideAndFew() { val r = Random(3)
        repeat(20_000) { val long = (600 * exp(r.nextDouble() * ln(10 * 365 * 86400 / 600.0))).toLong(); val a = 1_600_000_000L + r.nextLong(126_000_000L); val x = axis(a, a + long)
            assertTrue(x.size <= 8 && x.all { it.first in a..a + long } && x.zipWithNext().all { (p, q) -> p.first < q.first }, "$a $long: $x") } }
    @Test fun aLengthIsCenteredOnTheTimePicked() { val z = Zoom().length(8 * Zoom.HOUR, last - 40_000, last); assertTrue(kotlin.math.abs(z.start!! + 4 * Zoom.HOUR - (last - 40_000)) <= 1800) }
    @Test fun nearTheEndItIsTheLatest() = assertNull(Zoom().length(8 * Zoom.HOUR, last - 600, last).start)
    @Test fun earlierAndLaterAreOpposites() { val z = Zoom(Zoom.DAY, last - 10 * Zoom.DAY); assertEquals(z, z.earlier(last).later(last)); assertNull(Zoom(8 * Zoom.HOUR).earlier(last).later(last).start) }
}
