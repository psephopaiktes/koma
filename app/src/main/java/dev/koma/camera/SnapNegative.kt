package dev.koma.camera

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Approximate a color negative followed by one direct scan. The sensor has
 * already supplied linear RGB. No scene spectrum or scanner calibration is
 * implied. See docs/snap-negative.md for the measurements and assumptions.
 */
internal object SnapNegative {
    private const val LAST = 32
    private const val N = LAST + 1
    private const val R = N * N * 3
    private const val G = N * 3
    private const val B = 3
    private const val MAX = 9.0
    private val pivot = sqrt(.18)
    private val extent = sqrt(MAX) / (sqrt(MAX) + pivot)
    private val scale = (LAST / extent).toFloat()
    private val root = pivot.toFloat()

    private fun light(fraction: Double): Double {
        val u = fraction * extent
        val s = pivot * u / (1.0 - u)
        return s * s
    }

    private fun coordinate(x: Float): Float {
        val s = sqrt(x.coerceIn(0f, MAX.toFloat()))
        return min(LAST.toFloat(), scale * s / (s + root))
    }

    // The model and its temporary arrays are released once the table is built.
    // Class initialization safely publishes the immutable table to render workers.
    private val cube = Scanner().build()
    internal val tableBytes get() = cube.size * Float.SIZE_BYTES

    /** Tetrahedral interpolation keeps equal channels on the neutral diagonal.
     * Only the scan copy is bounded. Film restores Y from the extended input. */
    fun sample(red: Float, green: Float, blue: Float, out: FloatArray) {
        val x = coordinate(red)
        val y = coordinate(green)
        val z = coordinate(blue)
        val i = min(LAST - 1, x.toInt())
        val j = min(LAST - 1, y.toInt())
        val k = min(LAST - 1, z.toInt())
        val p = i * R + j * G + k * B
        val a = x - i
        val b = y - j
        val c = z - k
        if (a >= b) {
            if (b >= c) interpolate(out, p, R, G, a, b, c)
            else if (a >= c) interpolate(out, p, R, B, a, c, b)
            else interpolate(out, p, B, R, c, a, b)
        } else {
            if (a >= c) interpolate(out, p, G, R, b, a, c)
            else if (b >= c) interpolate(out, p, G, B, b, c, a)
            else interpolate(out, p, B, G, c, b, a)
        }
    }

    private fun interpolate(out: FloatArray, p: Int, first: Int, second: Int, a: Float, b: Float, c: Float) {
        val q = p + first
        val r = q + second
        val s = p + R + G + B
        for (i in 0..2) {
            out[i] = (1f - a) * cube[p+i] + (a - b) * cube[q+i] +
                (b - c) * cube[r+i] + c * cube[s+i]
        }
    }

    /** Restore scene luminance after interpolation, then blend color only. */
    fun color(red: Float, green: Float, blue: Float, y: Float, out: FloatArray) {
        sample(red, green, blue, out)
        val measured = .2126f * out[0] + .7152f * out[1] + .0722f * out[2]
        val mix = if (y >= 1e-5f && measured >= 1e-5f) .55f else 0f
        val original = 1.10f * (1f - mix)
        val gain = if (mix > 0f) mix * y / measured else 0f
        val base = y * (1f - mix)
        out[0] = base + original * (red - y) + gain * out[0]
        out[1] = base + original * (green - y) + gain * out[1]
        out[2] = base + original * (blue - y) + gain * out[2]
    }

    private const val WAVES = 31
    private const val RAMP = 256

    internal class Scanner {
        // ISO 400 color negative film. Approximate
        // incremental densities at log H = -3.5 ... .25, 1/4 decade apart.
        private val layers = arrayOf(
            doubleArrayOf(.005,.031,.080,.152,.241,.364,.509,.660,.813,.967,1.120,1.273,1.427,1.581,1.737,1.895),
            doubleArrayOf(.002,.015,.047,.115,.234,.392,.554,.718,.884,1.050,1.217,1.385,1.554,1.725,1.897,2.071),
            doubleArrayOf(.003,.013,.035,.087,.207,.371,.548,.729,.908,1.084,1.257,1.428,1.600,1.772,1.947,2.119)
        )
        // 400–700 nm in 10 nm steps. These are combined densities.
        // Splitting the difference into individual dye contributions is an estimate.
        private val fog = doubleArrayOf(
            .921,.848,.843,.863,.870,.854,.829,.799,.765,.731,.699,.674,.653,.630,.604,.577,
            .549,.501,.426,.350,.283,.246,.236,.237,.246,.260,.275,.277,.265,.251,.236
        )
        private val medium = doubleArrayOf(
            1.506,1.547,1.646,1.839,1.933,1.957,1.922,1.819,1.673,1.557,1.517,1.550,1.617,1.679,1.722,1.735,
            1.669,1.536,1.377,1.212,1.095,1.092,1.181,1.285,1.389,1.489,1.581,1.661,1.724,1.763,1.768
        )
        private val density = Array(3) { DoubleArray(WAVES) }
        private val reader = Array(3) { DoubleArray(WAVES) }
        private val ramp = Array(3) { DoubleArray(RAMP + 1) }
        private val levels = DoubleArray(RAMP + 1) { light(it.toDouble() / RAMP) }

        init {
            val center = doubleArrayOf(660.0, 540.0, 450.0)
            val width = doubleArrayOf(46.0, 34.0, 34.0)
            fun weight(x: Double) = exp(-.5 * x * x)
            for (w in 0 until WAVES) {
                var sum = 0.0
                for (c in 0..2) {
                    val offset = 400 + w * 10 - center[c]
                    density[c][w] = weight(offset / width[c])
                    sum += density[c][w]
                    reader[c][w] = weight(offset / 18.0)
                }
                for (c in 0..2) density[c][w] *= (medium[w] - fog[w]) / (sum * layers[c][8])
            }
            // Factor the constant film base into each detector's sensitivity.
            for (band in reader) {
                val sum = band.sum()
                for (w in band.indices) band[w] *= 10.0.pow(-fog[w]) / sum
            }
            for (i in levels.indices) {
                val x = levels[i]
                val light = integrate(transmit(0, x), transmit(1, x), transmit(2, x))
                for (c in 0..2) ramp[c][i] = light[c]
            }
        }

        private fun transmit(c: Int, x: Double): DoubleArray {
            val curve = layers[c]
            // .18 corresponds to log H -1.5. Extend the toe to zero continuously.
            val index = 8.0 + 4.0 * log10(x / .18)
            val amount = when {
                x <= .0018 -> curve[0] * x / .0018
                index >= curve.lastIndex -> curve.last()
                else -> {
                    val i = index.toInt()
                    curve[i] + (index - i) * (curve[i+1] - curve[i])
                }
            }
            return DoubleArray(WAVES) { 10.0.pow(-amount * density[c][it]) }
        }

        // Integrate transmission in linear light. Multiplication here is
        // addition of optical densities before the light reaches each detector.
        private fun integrate(r: DoubleArray, g: DoubleArray, b: DoubleArray): DoubleArray {
            var a = 0.0
            var m = 0.0
            var z = 0.0
            for (w in 0 until WAVES) {
                val t = r[w] * g[w] * b[w]
                a += t * reader[0][w]
                m += t * reader[1][w]
                z += t * reader[2][w]
            }
            return doubleArrayOf(a, m, z)
        }

        // A neutral wedge removes the orange film base and each band's gamma.
        private fun invert(channel: Int, t: Double): Double {
            val curve = ramp[channel]
            if (t >= curve[0]) return 0.0
            if (t <= curve.last()) return MAX
            var lo = 0
            var hi = RAMP
            while (hi - lo > 1) {
                val mid = (lo + hi) ushr 1
                if (curve[mid] > t) lo = mid else hi = mid
            }
            val span = curve[lo] - curve[hi]
            if (span <= 0) return levels[lo]
            return levels[lo] + (levels[hi] - levels[lo]) * ((curve[lo] - t) / span)
        }

        /** Slow integration for numerical tests, never called per image pixel. */
        fun direct(r: Double, g: Double, b: Double): DoubleArray {
            val t = integrate(transmit(0, r), transmit(1, g), transmit(2, b))
            return DoubleArray(3) { invert(it, t[it]) }
        }

        fun build(): FloatArray {
            val out = FloatArray(N * N * N * 3)
            // Only 3 × 33 sets of layer transmissions are needed for the whole cube.
            val grid = Array(3) { c -> Array(N) { transmit(c, levels[it * (RAMP / LAST)]) } }
            var p = 0
            for (i in 0..LAST) for (j in 0..LAST) for (k in 0..LAST) {
                val t = integrate(grid[0][i], grid[1][j], grid[2][k])
                for (c in 0..2) out[p++] = invert(c, t[c]).toFloat()
            }
            return out
        }
    }
}
