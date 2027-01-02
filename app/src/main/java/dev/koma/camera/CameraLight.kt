package dev.koma.camera

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** RAW Camera only. Measure scene-linear Bayer cells after DNG white balance and profile
 * conversion. Meter the same crop for preview and export, independently of JPEG and RAW retention. */
internal class CameraLight private constructor(
    val lift: Float, val red: Float, val green: Float, val blue: Float
) {
    /** Positive, monotone response. The extra signal approaches zero at black and
     * a finite offset in the highlights: protect the noise floor and bright skies. */
    fun map(x: Float): Float = x + (lift - 1f) * x * x / ((x + .003f) * (1f + 3.4f * x))

    companion object {
        val identity = CameraLight(1f, 1f, 1f, 1f)

        fun measure(bayer: DngBayer, area: Area, recipe: Recipe, baselineEv: Double): CameraLight {
            if (recipe.look != Look.CAMERA) return identity
            val bias = (recipe.light?.compensation ?: recipe.ev).takeIf { it.isFinite() } ?: 0f
            // Remove the requested offset only for metering. The RAW already contains
            // it. Editing EV belongs downstream and never changes these estimates.
            val scale = 2.0.pow(baselineEv - bias.coerceIn(-5f, 5f)).toFloat()
            return sample(area.width / 2, area.height / 2, scale, bayer::preview)
        }

        internal fun sample(width: Int, height: Int, scale: Float,
                            read: (Int, FloatArray) -> Unit): CameraLight {
            val cols = min(80, width)
            val rows = min(48, height)
            if (cols < 8 || rows < 8 || !scale.isFinite() || scale <= 0f) return identity
            val pixels = FloatArray(rows * cols * 3)
            val values = FloatArray(rows * cols)
            val line = FloatArray(width * 3)
            for (y in 0 until rows) {
                read((2 * y + 1) * height / (2 * rows), line)
                for (x in 0 until cols) {
                    val i = (2 * x + 1) * width / (2 * cols) * 3
                    val p = y * cols + x
                    val r = line[i]
                    val g = line[i + 1]
                    val b = line[i + 2]
                    val lum = (.2126f * r + .7152f * g + .0722f * b) * scale
                    if (!lum.isFinite()) return identity
                    values[p] = max(0f, lum)
                    pixels[p * 3] = r
                    pixels[p * 3 + 1] = g
                    pixels[p * 3 + 2] = b
                }
            }
            val sorted = values.sortedArray()
            val mid = sorted[sorted.size / 2]
            val upper = sorted[sorted.size * 85 / 100]
            val high = sorted[sorted.size * 95 / 100]
            // Do not normalize a black frame or let tiny specular reflections set the exposure.
            val signal = ((high - .025f) / .085f).coerceIn(0f, 1f)
            val key = max(mid, upper * .095f).coerceAtLeast(.001f)
            val lift = 1f + signal * (.15f / key - 1f).coerceIn(0f, 3.6f)
            fun unchanged() = CameraLight(lift, 1f, 1f, 1f)

            // Residual green/cyan cast: require several separate bright, near-neutral
            // regions in a varied scene. Avoid colored objects, blue sky and clipped channels.
            if (high < .10f || high < 1.6f * mid) return unchanged()
            val reds = FloatArray(values.size)
            val blues = FloatArray(values.size)
            var count = 0
            var regions = 0L
            val floor = max(.09f, high * .9f)
            for (p in values.indices) {
                if (values[p] < floor) continue
                val r = pixels[p * 3]
                val g = pixels[p * 3 + 1]
                val b = pixels[p * 3 + 2]
                if (g <= .01f || maxOf(r, g, b) >= .94f) continue
                val rg = r / g
                val bg = b / g
                if (rg !in .74f..1.20f || bg !in .80f..1.10f) continue
                reds[count] = rg
                blues[count++] = bg
                val tile = (p / cols * 8 / rows) * 8 + p % cols * 8 / cols
                regions = regions or (1L shl tile)
            }
            if (count < max(12, values.size / 150) || regions.countOneBits() < 3) return unchanged()
            reds.sort(0, count)
            blues.sort(0, count)
            val rg = reds[count / 2]
            val bg = blues[count / 2]
            fun spread(a: FloatArray) = a[count * 3 / 4] - a[count / 4]
            val dispersion = max(spread(reds), spread(blues))
            // Neutral input and warm light are deliberately left alone. Fade correction
            // near the confidence boundaries instead of switching white points abruptly.
            val confidence = ((.985f - rg) / .07f).coerceIn(0f, 1f) *
                ((.16f - dispersion) / .09f).coerceIn(0f, 1f) *
                ((1.10f - bg) / .09f).coerceIn(0f, 1f) *
                (count * 60f / values.size).coerceAtMost(1f)
            val r = 1f + confidence * (1f / rg - 1f).coerceIn(0f, .22f)
            val b = 1f + confidence * (1f / bg - 1f).coerceIn(-.06f, .09f) * .6f
            val norm = .2126f * r + .7152f + .0722f * b
            return CameraLight(lift, r / norm, 1f / norm, b / norm)
        }
    }
}
