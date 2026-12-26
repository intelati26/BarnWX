package app.barnwx

import kotlin.math.pow
import kotlin.random.Random
import kotlin.test.*

class ScaleTest {
    @Test fun fitsADay() { val s = fitted(47.5f, 82.7f); assertEquals(45f to 85f, s.lo to s.hi); assertEquals(listOf(50f, 60f, 70f, 80f), s.marks) }
    @Test fun neverMuchTallerThanTheValues() { val r = Random(1)
        repeat(50_000) { val floor = r.nextBoolean(); val lo = if (floor) 0f else r.nextFloat() * 1100 - 60; val tall = 10f.pow(r.nextFloat() * 4 - 1); val least = r.nextInt(3, 5); val s = fitted(lo, lo + tall, floor, least)
            assertTrue(s.marks.size in least..10, "$lo $tall: ${s.marks}"); assertTrue(s.lo <= lo + tall * 0.01f && s.hi >= lo + tall * 0.99f, "$lo $tall is not inside"); assertTrue(s.hi - s.lo <= tall * 1.36f, "$lo $tall: ${s.lo} to ${s.hi}")
            assertTrue(s.marks.all { s.up(it) in -0.01f..1.01f }) } }
    @Test fun oddValuesStillGiveAScale() { for ((a, b) in listOf(0f to 0f, 5f to 5f, 1e6f to 1e6f, Float.NaN to 1f, 0f to Float.POSITIVE_INFINITY, 3f to 1f, 1013.2f to 1013.201f)) for (floor in listOf(true, false)) fitted(a, b, floor).let { assertTrue(it.hi > it.lo && it.marks.size >= 2, "$a $b") }
        assertNull(scaleOf(listOf(floatArrayOf(Float.NaN)), 5f)); assertEquals(0f, scaleOf(listOf(floatArrayOf(3f)), 5f, 0f)!!.lo) }
}
