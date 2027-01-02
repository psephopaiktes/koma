package dev.koma.camera

import kotlin.math.max

/** Geometry and print controls for Snap with known exposure. All light is
 * linear here. The phone flash stays in the captured signal. */
internal object SnapPrint {
    // tan²(theta) at the corner of a 36×24 mm gate with a 32 mm lens.
    private const val CORNER = (18f * 18f + 12f * 12f) / (32f * 32f)
    fun transmission(radiusSquared: Float): Float {
        val d = 1f + CORNER * radiusSquared
        // Half of the ideal cos^4 loss. The phone lens and scanner are uncalibrated.
        return .5f + .5f / (d * d)
    }

    fun paperVeil(stops: Double): Float {
        // The published indoor and night scans show lifted, compressed shadows.
        // Constrain the darkest paper value rather than normalizing a dark shot.
        val t = ((-stops.toFloat() - 2f) / 6f).coerceIn(0f, 1f)
        return .018f * t * t * (3f - 2f * t)
    }

    fun paper(channel: Float, veil: Float) = channel + (1f - channel) * veil

    // A small long-wavelength return, separate from the lens spread. Subtract
    // donated energy at source so a constant patch stays constant. Approximation
    // only, with no inferred film stock or chemistry.
    fun donor(red: Float) = .04f * max(0f, red - .65f)
}

/**
 * Separable binomial spread of excess red light. A mirrored border conserves
 * impulse energy even at a corner. Five single-channel scanlines, no second bitmap.
 */
internal class RedScatter(private val width: Int, private val height: Int) {
    private val rows = Array(5) { FloatArray(width) }
    private val donated = FloatArray(width)

    private fun mirror(p: Int, n: Int): Int = when {
        n <= 1 -> 0
        p < 0 -> -1 - p
        p >= n -> 2 * n - 1 - p
        else -> p
    }

    fun load(y: Int, line: FloatArray, exposure: Float) {
        val target = rows[y % 5]
        for (x in 0 until width) donated[x] = SnapPrint.donor(line[3 * x] * exposure)
        for (x in 0 until width) {
            target[x] = (donated[mirror(x - 2, width)] + donated[mirror(x + 2, width)] +
                4f * (donated[mirror(x - 1, width)] + donated[mirror(x + 1, width)]) +
                6f * donated[x]) * (1f / 16f)
        }
    }

    fun fill(y: Int, out: FloatArray) {
        val a = rows[mirror(y - 2, height) % 5]
        val b = rows[mirror(y - 1, height) % 5]
        val c = rows[y % 5]
        val d = rows[mirror(y + 1, height) % 5]
        val e = rows[mirror(y + 2, height) % 5]
        for (x in 0 until width) {
            out[x] = (a[x] + e[x] + 4f * (b[x] + d[x]) + 6f * c[x]) * (1f / 16f)
        }
    }
}
