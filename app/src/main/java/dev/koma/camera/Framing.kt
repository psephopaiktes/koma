package dev.koma.camera

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal data class FinderFrame(val left: Float, val top: Float, val width: Float, val height: Float) {
    fun contains(x: Float, y: Float) = x in left..(left + width) && y in top..(top + height)
}

internal fun frameFor(width: Float, height: Float, ratio: Ratio): FinderFrame {
    val aspect = ratio.aspect(width > height)
    val w = min(width, height * aspect)
    val h = w / aspect
    return FinderFrame((width - w) / 2, (height - h) / 2, w, h)
}

internal val fullFrameDiagonal = hypot(36f, 24f)

/** Equivalent focal length after fitting the 36 × 24 mm gate, before any extra crop.
 * Camera2's physical size covers the entire pixel array. Use the same centered
 * active-array → still → 3:2 fits as Framing, in native sensor coordinates.
 * The square-pixel model does not attempt to calibrate lens distortion. */
internal fun snapBaseMm(
    diagonalMm: Float, arrayWidth: Int, arrayHeight: Int,
    activeWidth: Int, activeHeight: Int, stillAspect: Float
): Float? {
    if (activeWidth !in 1..arrayWidth || activeHeight !in 1..arrayHeight ||
        !stillAspect.isFinite() || stillAspect <= 0f) return null
    val focalPx = diagonalMm * hypot(arrayWidth.toFloat(), arrayHeight.toFloat()) / fullFrameDiagonal
    val w = min(activeWidth.toFloat(), activeHeight * stillAspect)
    val h = min(activeHeight.toFloat(), activeWidth / stillAspect)
    val gateLong = min(max(w, h), min(w, h) * 1.5f)
    return (36f * focalPx / gateLong).takeIf { it.isFinite() && it > 0f }
}

internal fun snapCrop(baseMm: Float, maxZoom: Float): Float =
    (32f / baseMm.coerceAtLeast(1f)).coerceIn(1f, maxZoom.coerceAtLeast(1f))

internal fun levelVisible(angle: Float, showing: Boolean) =
    abs(angle) <= if (showing) 7f else 5f

internal fun ratioAt(start: Ratio, steps: Int) =
    Ratio.entries[(start.ordinal + steps).coerceIn(0, Ratio.entries.lastIndex)]
