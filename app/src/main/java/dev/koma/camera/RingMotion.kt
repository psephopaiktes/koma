package dev.koma.camera

import kotlin.math.abs
import kotlin.math.pow

/** Relative motion only. Never interpret the absolute position at resume as a zoom. */
internal class RingMotion {
    private var position = Float.NaN
    private var pending = 0f
    private var lastTime = 0L

    fun turn(values: FloatArray, timeNs: Long): Float {
        // Xiaomi's calibrated cumulative position. Some firmware exposes only the raw counter.
        val now = values.getOrNull(2) ?: values.firstOrNull() ?: Float.NaN
        val delta = now - position
        position = now
        val elapsed = timeNs - lastTime
        lastTime = timeNs
        if (!delta.isFinite() || abs(delta) > 400f || elapsed < 0L || elapsed > 3_000_000_000L) {
            pending = 0f
            return 1f
        }
        pending += delta
        if (abs(pending) < 3f) return 1f
        // Roughly 3,000 counts per turn. A quarter turn covers 1x to 4x.
        val factor = 2f.pow(-pending / 375f)
        pending = 0f
        return factor
    }
}
