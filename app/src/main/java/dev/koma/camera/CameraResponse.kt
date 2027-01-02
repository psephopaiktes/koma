package dev.koma.camera

/**
 * DSLR chart transfer in scene-linear sRGB, after WB and metering.
 * See scripts/reference for patch registration, normalization and controls.
 * These are samples from one light, not a universal camera characterization.
 */
internal object CameraResponse {
    private val input = floatArrayOf(0f, .03259f, .08608f, .18f, .34663f, .55691f, .85578f)
    private val print = floatArrayOf(0f, .01166f, .05722f, .19389f, .45444f, .68569f, .86903f)
    private const val LAST_SLOPE = .46f
    private const val STEPS = 4096
    private val table: FloatArray

    init {
        val slope = FloatArray(input.lastIndex) {
            (print[it + 1] - print[it]) / (input[it + 1] - input[it])
        }
        // Harmonic means bound the derivatives at joins and prevent reversals.
        val m = FloatArray(input.size) { i ->
            when (i) {
                0 -> slope[0]
                input.lastIndex -> LAST_SLOPE
                else -> 2f / (1f / slope[i - 1] + 1f / slope[i])
            }
        }
        var i = 0
        table = FloatArray(STEPS + 1) { k ->
            val x = k.toFloat() / STEPS
            if (x >= input.last()) shoulder(x) else {
                while (x > input[i + 1]) i++
                val span = input[i + 1] - input[i]
                val t = (x - input[i]) / span
                val u = 1f - t
                val measured = print[i] + (print[i + 1] - print[i]) * t * t * (3f - 2f * t) +
                    span * u * t * (u * m[i] - t * m[i + 1])
                // Keep deep shadows close to the existing response. A backlit
                // phone RAW can have much less useful signal than a studio chart.
                val a = (x / .14f).coerceAtMost(1f)
                val original = base(x)
                original + .6f * a * a * (3f - 2f * a) * (measured - original)
            }
        }
    }

    private fun base(x: Float) = x * (x + .28f) / (x * (x + .545f) + .24f)

    private fun shoulder(x: Float): Float {
        val headroom = 1f - print.last()
        val reference = 1f - headroom / (1f + (x - input.last()) * LAST_SLOPE / headroom)
        return .4f * base(x) + .6f * reference
    }

    fun tone(x: Float): Float {
        if (x >= 1f) return shoulder(x)
        if (x <= 0f) return 0f
        val p = x * STEPS
        val i = p.toInt()
        return table[i] + (p - i) * (table[i + 1] - table[i])
    }

    // Weighted ridge fit on (R-G, B-G)/Y. G is reconstructed in Film so
    // .2126*dR + .7152*dG + .0722*dB = 0, including at the fade boundary.
    fun redDelta(rg: Float, bg: Float) = .10366f * rg + .02970f * bg
    fun blueDelta(rg: Float, bg: Float) = .00770f * rg + .20505f * bg

    // At the same luminance, saturated surfaces can print lighter than
    // a gray. The ISO 100 residual fit gives 0.151 EV at full strength.
    // Bound the linear gain to 1.11, preserving neutral tones and black.
    fun printLight(y: Float, rg: Float, bg: Float, amount: Float): Float {
        val energy = rg * rg + bg * bg
        return y * (1f + .11f * amount * energy / (energy + y * y + 1e-8f))
    }

    fun amount(y: Float): Float {
        val t = ((y - .005f) / .055f).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
