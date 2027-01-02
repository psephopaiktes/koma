package dev.koma.camera

import kotlin.math.log2
import kotlin.math.sqrt

/** Map measured camera exposure to the nominal exposure of a 400-speed F10, 1/140 s camera.
 * This ratio applies to continuous light. Shutter time cannot predict a flash pulse. */
internal class SnapExposure private constructor(val stops: Double, val flash: Boolean) {
    val veil = if (flash) 0f else SnapPrint.paperVeil(stops)

    companion object {
        private const val REFERENCE = 10.0 * 10.0 * 140 * 100 / 400

        fun forShot(recipe: Recipe, raw: Boolean): SnapExposure? {
            if (recipe.look != Look.SNAP || (!raw && recipe.imported)) return null
            val light = recipe.light ?: return null
            when (light.fired) {
                true -> return SnapExposure(0.0, true)
                null -> return null
                false -> Unit
            }
            val n = light.aperture?.takeIf { it in 0.5..64.0 } ?: return null
            val t = light.seconds?.takeIf { it in 1e-7..120.0 } ?: return null
            val iso = light.iso?.takeIf { it in 1..10_000_000 } ?: return null
            // Undo the sensor's actual gain and integration time. A deliberate AE
            // offset would otherwise cancel out when the sensor settings change.
            val bias = (light.compensation ?: recipe.ev).takeIf { it.isFinite() } ?: 0f
            val delta = log2(n * n * 100 / (t * iso * REFERENCE)) + bias.coerceIn(-5f, 5f)
            // A fallback camera JPEG has already passed through the ISP's tone curve.
            val stops = if (raw) delta.coerceIn(-12.0, 8.0) else (delta * 0.5).coerceIn(-3.0, 1.5)
            return SnapExposure(stops, false)
        }
    }

    /** Uncalibrated print latitude, applied to linear luminance before the existing
     * print curve. Fixed 18% pivot: changing the crop never re-meters the scene. */
    fun printLight(x: Float): Float {
        if (flash) {
            // Retain real falloff. Add contrast below middle grey without inventing distance.
            return if (x < 0.18f) x * (0.5f + x / 0.36f) else x
        }
        return 0.25f * x + 0.75f * sqrt(0.18f * x)
    }
}
