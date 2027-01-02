package dev.koma.camera

import org.junit.Assert.*
import org.junit.Test

class RingMotionTest {
    private val motion = RingMotion()
    private var time = 0L
    private fun sample(value: Float) = motion.turn(floatArrayOf(555f, 1f, value), ++time)

    @Test fun firstReadingIsBaselineAndSmallMovesAccumulate() {
        assertEquals(0, sample(4000f))
        assertEquals(0, sample(4000f))
        assertEquals(0, sample(3999f))
        assertFalse(motion.received)
        repeat(98) { assertEquals(0, sample(3998f - it)) }
        assertEquals(1, sample(3900f))
        assertTrue(motion.received)
        assertEquals(2, sample(3650f))
        assertEquals(1, sample(3600f))
        assertEquals(-1, sample(3700f))
    }

    @Test fun ignoreMinorBounceWithoutLosingProgress() {
        sample(4000f)
        assertEquals(0, sample(3940f))
        assertEquals(0, sample(3941f))
        assertEquals(1, sample(3900f))
        repeat(80) {
            assertEquals(0, sample(3899f))
            assertEquals(0, sample(3900f))
        }
    }

    @Test fun pausesAndDirectionChangesDiscardPartialSteps() {
        sample(0f)
        assertEquals(0, sample(90f))
        time += 500_000_000L
        assertEquals(0, sample(110f))
        assertEquals(1, sample(10f))
        assertEquals(0, motion.wheel(.6f))
        assertEquals(1, motion.wheel(.4f))
        assertEquals(-1, motion.wheel(-1f))
        assertEquals(0, motion.wheel(Float.NaN))
    }

    @Test fun resetOnWrapInvalidValueAndIdle() {
        sample(3300f)
        assertEquals(0, sample(-3300f))
        assertEquals(0, sample(Float.NaN))
        assertEquals(0, sample(0f))
        time += 4_000_000_000L
        assertEquals(0, sample(375f))
        assertEquals(0, motion.turn(floatArrayOf(), ++time))
        assertEquals(0, motion.turn(floatArrayOf(500f), ++time))
        assertEquals(1, motion.turn(floatArrayOf(400f), ++time))
    }

    @Test fun stepThroughAvailableFocalLengthsWithoutWrappingOrZoomingPastTheEnds() {
        val wide = Lens("w", 14)
        val primary = Lens("p", 23)
        val tele = Lens("t", 75)
        val lenses = listOf(tele, wide, primary, Lens("other", 23))
        assertEquals(primary, adjacentLens(lenses, wide, 1))
        assertEquals(tele, adjacentLens(lenses, primary, 1))
        assertEquals(wide, adjacentLens(lenses, primary, -1))
        assertEquals(tele, adjacentLens(lenses, wide, 4))
        assertEquals(wide, adjacentLens(lenses, tele, -4))
        assertNull(adjacentLens(lenses, wide, -1))
        assertNull(adjacentLens(lenses, tele, 1))
        assertNull(adjacentLens(listOf(primary), primary, 1))
        assertNull(adjacentLens(lenses, null, 1))
        assertNull(adjacentLens(emptyList(), primary, -1))
        assertNull(adjacentLens(lenses, primary, 0))
    }
}
