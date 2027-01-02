package dev.koma.camera

import kotlin.math.abs

private class Matrix(val m: DoubleArray) {
    operator fun times(v: DoubleArray) = DoubleArray(3) { y ->
        m[y * 3] * v[0] + m[y * 3 + 1] * v[1] + m[y * 3 + 2] * v[2]
    }

    operator fun times(b: Matrix) = Matrix(DoubleArray(9) {
        val y = it / 3 * 3
        val x = it % 3
        m[y] * b.m[x] + m[y + 1] * b.m[x + 3] + m[y + 2] * b.m[x + 6]
    })

    fun blend(other: Matrix?, k: Double) = if (other == null) this
        else Matrix(DoubleArray(9) { m[it] + k * (other.m[it] - m[it]) })

    fun inverse(): Matrix {
        val adj = DoubleArray(9) {
            val a = (it % 3 + 1) % 3 * 3
            val b = (it % 3 + 2) % 3 * 3
            val c = (it / 3 + 1) % 3
            val d = (it / 3 + 2) % 3
            m[a + c] * m[b + d] - m[a + d] * m[b + c]
        }
        val det = m[0] * adj[0] + m[1] * adj[3] + m[2] * adj[6]
        require(abs(det) > 1e-9)
        return Matrix(DoubleArray(9) { adj[it] / det })
    }
}

private fun diagonal(v: DoubleArray) = Matrix(DoubleArray(9) { if (it % 4 == 0) v[it / 4] else 0.0 })

private val d50 = doubleArrayOf(0.96422, 1.0, 0.82521)
private val toSrgb = Matrix(doubleArrayOf(
    3.1338561, -1.6168667, -0.4906146,
    -0.9787684, 1.9161415, 0.0334540,
    0.0719453, -0.2289914, 1.4052427
))
private val bradford = Matrix(doubleArrayOf(
    0.8951, 0.2664, -0.1614,
    -0.7502, 1.7135, 0.0367,
    0.0389, -0.0685, 1.0296
))

private fun temperature(light: Double?) = when (light?.toInt()) {
    17 -> 2856.0
    3 -> 3200.0
    23 -> 5000.0
    1, 4, 9, 20 -> 5500.0
    10, 21 -> 6500.0
    11, 22 -> 7500.0
    else -> null
}

/** White balance before interpolation, followed by one linear camera-to-sRGB transform.
 * Prefer DNG's forward matrix (already adapted to D50). Without it, adapt XYZ via Bradford.
 */
internal class DngColor(read: (Int, Int) -> DoubleArray?) {
    val balance: FloatArray
    val matrix: FloatArray

    init {
        val neutral = requireNotNull(read(50728, 3)).also { require(it.all { n -> n in 0.001..10.0 }) }
        val max = neutral.max()
        val white = DoubleArray(3) { neutral[it] / max }
        balance = FloatArray(3) { (1 / white[it]).toFloat().also { gain -> require(gain <= 32) } }

        val analog = diagonal(read(50727, 3) ?: doubleArrayOf(1.0, 1.0, 1.0))
        val identity = diagonal(doubleArrayOf(1.0, 1.0, 1.0))
        fun profile(tag: Int) = read(tag, 9)?.let { Matrix(it) }
        val cm1 = requireNotNull(profile(50721))
        val cm2 = profile(50722)
        val cal1 = profile(50723) ?: identity
        val cal2 = profile(50724) ?: identity
        val fm1 = profile(50964)
        val fm2 = profile(50965)
        val t1 = temperature(read(50778, 1)?.first())
        val t2 = temperature(read(50779, 1)?.first())
        fun calibration(k: Double) = analog * cal1.blend(cal2, k)
        fun toXyz(k: Double) = (calibration(k) * cm1.blend(cm2, k)).inverse()

        // Recover the illuminant from the as-shot white and blend in reciprocal kelvin.
        var weight = 0.0
        if (cm2 != null && t1 != null && t2 != null && t1 != t2) {
            weight = 0.5
            repeat(5) {
                val xyz = toXyz(weight) * white
                val n = (xyz[0] - 0.332 * xyz.sum()) / (0.1858 * xyz.sum() - xyz[1])
                val cct = (((449 * n + 3525) * n + 6823.3) * n + 5520.33).coerceIn(1800.0, 15000.0)
                weight = ((1 / cct - 1 / t1) / (1 / t2 - 1 / t1)).coerceIn(0.0, 1.0)
            }
        }
        val adapted = if (fm1 != null && (cm2 == null || fm2 != null)) {
            val inv = calibration(weight).inverse()
            val ref = inv * white
            fm1.blend(fm2, weight) * diagonal(DoubleArray(3) { 1 / ref[it] }) * inv
        } else {
            val xyz = toXyz(weight)
            val from = bradford * (xyz * white)
            val to = bradford * d50
            bradford.inverse() * diagonal(DoubleArray(3) { to[it] / from[it] }) * bradford * xyz
        }
        val rgb = (toSrgb * adapted * diagonal(white)).m
        matrix = FloatArray(9) {
            val start = it / 3 * 3
            val total = rgb[start] + rgb[start + 1] + rgb[start + 2]
            require(total in 0.5..1.5 && abs(rgb[it]) < 12)
            (rgb[it] / total).toFloat()
        }
    }
}
