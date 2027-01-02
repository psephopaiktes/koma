package dev.koma.camera

import kotlin.math.abs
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

internal fun snapCrop(mm: Int, maxZoom: Float): Float =
    (32f / mm.coerceAtLeast(1)).coerceIn(1f, maxZoom.coerceAtLeast(1f))

internal fun levelVisible(angle: Float, showing: Boolean) =
    abs(angle) <= if (showing) 7f else 5f

internal fun ratioAt(start: Ratio, steps: Int) =
    Ratio.entries[(start.ordinal + steps).coerceIn(0, Ratio.entries.lastIndex)]
