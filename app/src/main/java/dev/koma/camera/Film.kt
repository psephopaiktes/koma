package dev.koma.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** All dimensions are in native file orientation. The 3:2 gate precedes a Snap ratio crop. */
internal class RenderFrame(
    bounds: Area,
    recipe: Recipe,
    raw: Boolean,
    preview: Boolean
) {
    val area: Area
    val width: Int
    val height: Int
    val gateWidth: Double
    val gateHeight: Double
    val sampleScale: Double

    init {
        require(recipe.crop.isFinite() && recipe.crop >= 1f && recipe.editEv.isFinite())
        val landscape = bounds.width >= bounds.height
        var w = bounds.width / recipe.crop.toDouble()
        var h = bounds.height / recipe.crop.toDouble()
        fun fit(ratio: Ratio) {
            val a = if (landscape) ratio.long.toDouble() / ratio.short else ratio.short.toDouble() / ratio.long
            if (w > h * a) w = h * a else h = w / a
        }
        val snap = recipe.look == Look.SNAP
        if (snap) fit(Ratio.FILM)
        gateWidth = w
        gateHeight = h
        fit(recipe.ratio)
        val cols = w.roundToInt()
        val rows = h.roundToInt()
        require(cols >= 2 && rows >= 2) { "切り抜き後の写真が小さすぎます" }
        area = Area(bounds.x + (bounds.width - cols) / 2, bounds.y + (bounds.height - rows) / 2, cols, rows)
        // A single destination bitmap. For ImageDecoder bound the entire resized
        // input as well, since some codecs allocate it before honoring the crop.
        val limit = if (preview) 990_000.0 else if (raw) 19_950_000.0 else 15_950_000.0
        var scale = min(1.0, sqrt(limit / (w * h)))
        if (!raw) scale = min(scale, sqrt(15_950_000.0 / bounds.width / bounds.height))
        if (snap) scale = min(scale, 3000.0 / max(gateWidth, gateHeight))
        width = (w * scale).roundToInt().coerceIn(1, cols)
        height = (h * scale).roundToInt().coerceIn(1, rows)
        sampleScale = scale
    }
}

/** Exact area integration, including fractional pixel coverage, before the display transform. */
internal class ResizeRows(
    private val frame: RenderFrame,
    proxy: Boolean = false,
    private val read: (Int, FloatArray) -> Unit
) {
    private val source = if (proxy) Area(0, 0, frame.area.width / 2, frame.area.height / 2) else frame.area
    private val input = FloatArray(source.width * 3)
    private val line = FloatArray(frame.width * 3)
    private var loaded = -1

    fun row(y: Int, out: FloatArray) {
        if (source.width == frame.width && source.height == frame.height) return read(y, out)
        out.fill(0f)
        // Coordinates use integer units of 1 / outputSize; no accumulated drift.
        var py = y * source.height
        val endY = py + source.height
        while (py < endY) {
            val sy = py / frame.height
            if (loaded != sy) {
                read(sy, input)
                loaded = sy
                var px = 0
                var j = 0
                for (x in 0 until frame.width) {
                    val endX = px + source.width
                    var r = 0f
                    var g = 0f
                    var b = 0f
                    while (px < endX) {
                        val sx = px / frame.width
                        val next = min(endX, (sx + 1) * frame.width)
                        val weight = (next - px).toFloat() / source.width
                        r += weight * input[3 * sx]
                        g += weight * input[3 * sx + 1]
                        b += weight * input[3 * sx + 2]
                        px = next
                    }
                    line[j++] = r
                    line[j++] = g
                    line[j++] = b
                }
            }
            val next = min(endY, (sy + 1) * frame.height)
            val weight = (next - py).toFloat() / source.height
            for (i in out.indices) out[i] += line[i] * weight
            py = next
        }
    }
}

internal val decodeSrgb = FloatArray(256) {
    val x = it / 255.0
    (if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)).toFloat()
}

private val gamma = FloatArray(16385) {
    val x = it / 16384.0
    ((if (x <= 0.0031308) x * 12.92 else 1.055 * x.pow(1.0 / 2.4) - 0.055) * 255).toFloat()
}

private fun encode(x: Float, noise: Float): Int {
    val index = (x * 16384f + 0.5f).toInt().coerceIn(0, 16384)
    return (gamma[index] + noise + 0.5f).toInt().coerceIn(0, 255)
}

// RAW Camera has its own measured tone response. Snap and display inputs retain
// their separate exposure paths. No depth blur or simulated flash.
internal class Film(
    private val frame: RenderFrame,
    recipe: Recipe,
    private val raw: Boolean,
    private val seed: Int,
    baselineEv: Double = 0.0,
    private val camera: CameraLight = CameraLight.identity
) {
    private val snap = recipe.look == Look.SNAP
    private val exposure = SnapExposure.forShot(recipe, raw)
    private val measuredSnap = snap && raw && exposure != null
    private val veil = if (measuredSnap) exposure!!.veil else 0f
    private val multiplier = 2.0.pow(
        baselineEv + recipe.editEv.coerceIn(-5f, 5f) + (exposure?.stops ?: 0.0)
    ).toFloat()
    private val gateW = (frame.gateWidth * frame.sampleScale).roundToInt()
    private val gateH = (frame.gateHeight * frame.sampleScale).roundToInt()
    private val x0 = (gateW - frame.width) / 2
    private val y0 = (gateH - frame.height) / 2
    private val radialScale = 4f / (gateW * gateW + gateH * gateH)

    // Scan all RAW Snap sources, including older DNGs without flash metadata.
    // Meter-dependent optical effects and exposure keep their separate guard.
    private val negative = if (snap && raw) SnapGrain(seed, max(gateW, gateH)) else null
    private val channels = FloatArray(3)

    // Camera: highlight shoulder on scene luminance. Snap: negative + print
    // toe and shoulder. Display sources already have a shoulder; avoid applying it twice.
    internal fun tone(x: Float): Float {
        if (raw) {
            if (!snap) return CameraResponse.tone(camera.map(x))
            val h = exposure?.printLight(x) ?: x
            return h * (h + 0.12f) / (h * (h + 0.38f) + 0.195f)
        }
        val v = if (multiplier > 1f) x / (1f + (1f - 1f / multiplier) * x) else x.coerceAtMost(1f)
        return if (snap) v + v * (1f - v) * (v - 0.32f) * 0.6f
        else v + v * (1f - v) * (v - 0.25f) * 0.17f
    }

    private fun finish(redIn: Float, greenIn: Float, blueIn: Float, x: Int, y: Int, detail: Float): Int {
        var r = redIn
        var g = greenIn
        var b = blueIn
        val lum = max(0f, r * 0.2126f + g * 0.7152f + b * 0.0722f)
        var printLight = lum
        val sat = when {
            negative != null -> {
                SnapNegative.color(r, g, b, lum, channels)
                r = channels[0]
                g = channels[1]
                b = channels[2]
                1f
            }
            snap -> 1.10f
            !raw -> 1.025f
            else -> {
                val amount = CameraResponse.amount(lum)
                printLight = CameraResponse.printLight(lum, r - g, b - g, amount)
                val dr = amount * CameraResponse.redDelta(r - g, b - g)
                val db = amount * CameraResponse.blueDelta(r - g, b - g)
                val dg = -.2126f * dr - .0722f * db
                r += dr + dg
                g += dg
                b += db + dg
                1f
            }
        }
        val v = tone(printLight)
        // Project toward the neutral axis at constant hue, retaining extended
        // and negative scene channels until the output gamut is known.
        val cap = min(v / max(0.00001f, lum - minOf(r, g, b)),
            (1f - v) / max(0.00001f, maxOf(r, g, b) - lum))
        val target = sat * v / max(lum, 0.00001f)
        // Roll bright colors toward the display gamut boundary instead of
        // pinning a channel to its maximum over an entire patch of sky.
        val color = if (raw && cap > 0f && target > .75f * cap) {
            cap * (1f - .25f / (1f + 4f * (target / cap - .75f)))
        } else min(cap, target)
        var red = v + (r - lum) * color
        var green = v + (g - lum) * color
        var blue = v + (b - lum) * color
        var grain = 0f
        var tint = 0f
        if (snap) {
            if (negative != null) {
                negative.apply(x + x0, y + y0, detail, red, green, blue, channels)
                red = channels[0]
                green = channels[1]
                blue = channels[2]
            }
            // The existing paper white and shadow floor follow film grain.
            red = 0.0028f + 0.994f * red + 0.032f * v * (1 - v)
            green = 0.0048f + 0.975f * green + 0.016f * v * (1 - v)
            blue = 0.0064f + 0.912f * blue + 0.018f * (1 - v) * v
            if (veil > 0f) {
                red = SnapPrint.paper(red, veil)
                green = SnapPrint.paper(green, veil)
                blue = SnapPrint.paper(blue, veil)
            }
        }
        if (snap && !raw) {
            // Standard images have already been developed. Keep the JPEG path.
            val amplitude = 3.5f * (1 - v * v) / (1 + 28 * detail)
            val bits = grainHash(seed, x + x0, y + y0)
            val cloud = grainHash(seed, (x + x0) / 2, (y + y0) / 2)
            grain = ((bits and 255) + ((bits ushr 8) and 255) - 255 +
                ((cloud and 255) - 127.5f) * 0.48f) * (amplitude / 110f)
            tint = ((bits ushr 24) - 127.5f) * (amplitude / 430f)
        }
        return -0x1000000 or (encode(red, grain + tint) shl 16) or
            (encode(green, grain - tint * 0.4f) shl 8) or encode(blue, grain + tint * 0.3f)
    }

    fun process(read: (Int, FloatArray) -> Unit, emit: (Int, IntArray) -> Unit) {
        val w = frame.width
        val h = frame.height
        val rows = Array(if (snap) 5 else 1) { FloatArray(w * 3) }
        val out = IntArray(w)
        val scatter = if (measuredSnap) RedScatter(w, h) else null
        val returned = if (measuredSnap) FloatArray(w) else null
        fun line(y: Int) = rows[y.coerceIn(0, h - 1) % rows.size]
        var next = 0
        for (y in 0 until h) {
            val last = min(h - 1, if (snap) y + 2 else y)
            while (next <= last) {
                read(next, line(next))
                scatter?.load(next, line(next), multiplier)
                next++
            }
            if (returned != null) scatter!!.fill(y, returned)
            val row = line(y)
            val up = line(y - 1)
            val down = line(y + 1)
            val north = line(y - 2)
            val south = line(y + 2)
            val dy = y - (h - 1) * 0.5f
            for (x in 0 until w) {
                val i = x * 3
                var r = row[i]
                var g = row[i + 1]
                var b = row[i + 2]
                var detail = 0f
                var scale = multiplier
                if (!snap && raw) {
                    r *= camera.red
                    g *= camera.green
                    b *= camera.blue
                }
                if (snap) {
                    val l = max(i - 3, 0)
                    val right = min(i + 3, row.size - 3)
                    val mean = (row[l + 1] + row[right + 1] + up[i + 1] + down[i + 1]) * 0.25f
                    detail = abs(g - mean) * scale
                    if (raw) {
                        val dx = x - (w - 1) * 0.5f
                        val radius2 = (dx * dx + dy * dy) * radialScale
                        scale *= if (measuredSnap) SnapPrint.transmission(radius2) else 1f - 0.23f * radius2
                        // Unit-sum short-range diffusion, stronger at the gate edge.
                        val near = 0.09f + 0.37f * radius2
                        val far = 0.018f + 0.075f * radius2
                        val west = max(i - 6, 0)
                        val east = min(i + 6, row.size - 3)
                        for (c in 0..2) {
                            val p = i + c
                            val a = (row[l + c] + row[right + c] + up[p] + down[p]) * 0.25f
                            val d = (row[west + c] + row[east + c] + north[p] + south[p]) * 0.25f
                            val z = row[p] + near * (a - row[p]) + far * (d - row[p])
                            when (c) {
                                0 -> r = z
                                1 -> g = z
                                else -> b = z
                            }
                        }
                    }
                }
                val red = if (returned != null) {
                    // The donor threshold uses exposure, not display-space RGB.
                    val delta = returned[x] - SnapPrint.donor(row[i] * multiplier)
                    r * scale + delta * (scale / multiplier)
                } else r * scale
                out[x] = finish(red, g * scale, b * scale, x, y, detail)
            }
            emit(y, out)
        }
    }
}
