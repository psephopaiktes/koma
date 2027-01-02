package dev.koma.camera

import kotlin.math.abs

/** Convert the cumulative sensor position into discrete intent. A step selects
 * one adjacent lens, never a zoom ratio. Keep fractional motion until a step. */
internal class RingMotion {
    private var position = Float.NaN
    private var pending = 0f
    private var lastTime = 0L
    var received = false
        private set

    fun turn(values: FloatArray, timeNs: Long): Int {
        val now = values.getOrNull(2) ?: values.firstOrNull() ?: Float.NaN
        val delta = now - position
        position = now
        val elapsed = timeNs - lastTime
        lastTime = timeNs
        if (!delta.isFinite() || abs(delta) > 400f || elapsed < 0L || elapsed > 3_000_000_000L) {
            pending = 0f
            return 0
        }
        if (elapsed > 400_000_000L) pending = 0f
        // Approx. 3,000 counts/turn on Leitzphone. Start at ~12 degrees per lens.
        return accumulate(-delta)
    }

    fun wheel(steps: Float): Int =
        if (steps.isFinite()) accumulate(steps.coerceIn(-4f, 4f) * 100f) else 0

    private fun accumulate(delta: Float): Int {
        // A one- or two-count bounce must not discard a nearly completed turn.
        if (abs(delta) >= 3f && pending * delta < 0f) pending = 0f
        pending += delta
        if (abs(pending) >= 3f) received = true
        val steps = (pending / 100f).toInt()
        pending -= steps * 100f
        return steps
    }
}

/** Use only the camera's advertised buttons, including on single-lens phones. */
internal fun adjacentLens(lenses: List<Lens>, current: Lens?, steps: Int): Lens? {
    if (current == null || steps == 0) return null
    val choices = lenses.sortedBy { it.mm }.distinctBy { it.mm }
    val start = choices.indexOfFirst { it.mm == current.mm }
    if (start < 0) return null
    val end = start + steps.coerceIn(-start, choices.lastIndex - start)
    return choices[end].takeIf { end != start }
}
