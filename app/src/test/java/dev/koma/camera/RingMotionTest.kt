package dev.koma.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class RingMotionTest {
    private val motion = RingMotion()
    private var time = 0L
    private fun sample(value: Float) = motion.turn(floatArrayOf(555f, 1f, value), ++time)

    @Test fun firstValueSetsReferenceAndReverseMovementCancels() {
        assertEquals(1f, sample(4000f))
        assertEquals(1f, sample(4000f))
        assertEquals(2f, sample(3625f))
        assertEquals(.5f, sample(4000f))
    }

    @Test fun accumulateFineStepsIgnoreJitter() {
        assertEquals(1f, sample(0f))
        assertEquals(1f, sample(-1f))
        assertEquals(1f, sample(0f))
        var crop = 1f
        repeat(375) { crop *= sample(-(it + 1f)) }
        assertEquals(2f, crop, .0001f)
    }

    @Test fun resetOnWrapInvalidValueAndIdle() {
        sample(3300f)
        assertEquals(1f, sample(-3300f))
        assertEquals(1f, sample(Float.NaN))
        assertEquals(1f, sample(0f))
        time += 4_000_000_000L
        assertEquals(1f, sample(375f))
        assertEquals(1f, motion.turn(floatArrayOf(), ++time))
        assertEquals(1f, motion.turn(floatArrayOf(500f), ++time))
        assertEquals(2f, motion.turn(floatArrayOf(125f), ++time))
    }
}
