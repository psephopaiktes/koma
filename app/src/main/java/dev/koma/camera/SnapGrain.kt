package dev.koma.camera

import kotlin.math.sqrt

/** Shared by both grain paths. Keep the older JPEG sequence bit-for-bit. */
internal fun grainHash(seed: Int, x: Int, y: Int): Int {
    var v = seed xor (x * -1640531527) xor (y * 0x6d2b79f5)
    v = (v xor (v ushr 16)) * 0x7feb352d
    v = (v xor (v ushr 15)) * -2073254261
    return v xor (v ushr 16)
}

/**
 * Estimate density fluctuations at the output pixel footprint. At 48µm
 * aperture and Dmin + 1, the proxy stock has diffuse RMS 4 (.004 density).
 * The field correlation and its response away from Dmin + 1 are estimates.
 */
internal class SnapGrain(private val seed: Int, gateLongEdge: Int) {
    private val pitch = 36_000f / gateLongEdge
    // Equal-area square side for the circular aperture. Convert decimal density
    // to relative linear-light noise using the mid-range green slope.
    private val strength = .004f * 42.539f / pitch * (2.302585f / .663f)

    private fun unit(bits: Int) = ((bits and 255) - 127.5f) * (1f / 73.90027f)

    private fun vary(value: Float, amount: Float): Float {
        // A first-order perturbation of inverse density avoids shifting mean
        // brightness. Fade at the toe and shoulder and keep channels in gamut.
        return value + value * (1f - value) * amount.coerceIn(-.30f, .30f)
    }

    fun apply(x: Int, y: Int, detail: Float, r: Float, g: Float, b: Float, out: FloatArray) {
        val bits = grainHash(seed, x, y)
        // Sample across crop edges in full gate coordinates. The center has
        // twice the weight of each neighbor. Variance of the kernel is eight.
        val common = (2f * unit(bits) +
            unit(grainHash(seed, x - 1, y)) + unit(grainHash(seed, x + 1, y)) +
            unit(grainHash(seed, x, y - 1)) + unit(grainHash(seed, x, y + 1))) * (.8f / sqrt(8f))
        val amount = strength / (1f + 28f * detail)
        out[0] = vary(r, amount * (common + .6f * unit(bits ushr 8)))
        out[1] = vary(g, amount * (common + .6f * unit(bits ushr 16)))
        out[2] = vary(b, amount * (common + .6f * unit(bits ushr 24)))
    }
}
