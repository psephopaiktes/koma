package dev.koma.camera

import kotlin.math.abs
import kotlin.math.sqrt

// Keep the three-row reconstruction halo even when the user crops tightly.
// Mirror with an even displacement so the reflected photosite has the same CFA.
internal class DngBayer(private val data: Dng, private val area: Area) {
    private val active = data.active
    private val left = maxOf(active.x, area.x - 3)
    private val right = minOf(active.x + active.width, area.x + area.width + 3)
    private val n = right - left
    private val bytes = ByteArray(n * 2)
    private val mosaic = Array(7) { FloatArray(n) }
    private val green = Array(3) { FloatArray(n) }
    private val mosaicY = IntArray(7) { -1 }
    private val greenY = IntArray(3) { -1 }
    private val cfa = data.cfa
    private val scale = FloatArray(4) {
        data.color.balance[cfa[it]] / (data.white - data.black[it])
    }
    private val shot = data.noise
    private val sigma = sqrt((shot?.get(0) ?: 0.0001) * 0.05 + (shot?.get(1) ?: 1e-6))
        .toFloat().coerceIn(0.0001f, 0.02f)

    private fun phase(y: Int) = ((y - active.y) and 1) * 2 + ((left - active.x) and 1)
    private fun reflect(y: Int) = when {
        y < active.y -> 2 * active.y - y
        y >= active.y + active.height -> 2 * (active.y + active.height - 1) - y
        else -> y
    }

    private fun load(y: Int): FloatArray {
        val key = reflect(y)
        val slot = key % mosaic.size
        val row = mosaic[slot]
        if (mosaicY[slot] == key) return row
        val b = data.line(key, left, bytes)
        val phase = phase(key)
        val lut = data.linear
        for (x in 0 until n) {
            val k = phase xor (x and 1)
            val code = b.short.toInt() and 65535
            val value = if (lut != null) lut[minOf(code, lut.lastIndex)] else code
            row[x] = (value - data.black[k]) * scale[k]
        }
        for (map in data.maps) map.correct(row, key, left, active)
        mosaicY[slot] = key
        return row
    }

    // Gradient-weighted green estimate with same-color Laplacian correction.
    private fun greenLine(y: Int): FloatArray {
        val key = reflect(y)
        val slot = key % green.size
        val dst = green[slot]
        if (greenY[slot] == key) return dst
        val r = load(key)
        val u1 = load(key - 1)
        val d1 = load(key + 1)
        val u2 = load(key - 2)
        val d2 = load(key + 2)
        val phase = phase(key)
        for (x in 0 until n) {
            val center = r[x]
            if (cfa[phase xor (x and 1)] == 1) {
                dst[x] = center
                continue
            }
            val l = r[if (x == 0) 1 else x - 1]
            val h = r[if (x == n - 1) n - 2 else x + 1]
            val t = u1[x]
            val b = d1[x]
            val cx = 2 * center - r[abs(x - 2)] - r[if (x + 2 >= n) 2 * n - x - 4 else x + 2]
            val cy = 2 * center - u2[x] - d2[x]
            val dh = abs(l - h) + abs(cx) + sigma
            val dv = abs(t - b) + abs(cy) + sigma
            val vh = (l + h) * 0.5f + cx * 0.25f
            val vv = (t + b) * 0.5f + cy * 0.25f
            dst[x] = ((vh * dv + vv * dh) / (dh + dv))
                .coerceIn(minOf(minOf(l, h), minOf(t, b)) - sigma, maxOf(maxOf(l, h), maxOf(t, b)) + sigma)
        }
        greenY[slot] = key
        return dst
    }

    /** Sequential scene-linear rows in camera-native orientation, interleaved RGB. */
    fun read(row: Int, out: FloatArray) {
        val y = row + area.y
        val ag = greenLine(y - 1)
        val mg = greenLine(y)
        val bg = greenLine(y + 1)
        val a = load(y - 1)
        val m = load(y)
        val b = load(y + 1)
        val phase = phase(y)
        var p = 0
        for (x in area.x - left until area.x - left + area.width) {
            val k = phase xor (x and 1)
            val c = cfa[k]
            val l = if (x == 0) 1 else x - 1
            val h = if (x == n - 1) n - 2 else x + 1
            val g = mg[x]
            val dr: Float
            val db: Float
            // Interpolate chroma deltas instead of blurring luminance edges.
            if (c == 1) {
                val horizontal = ((m[l] - mg[l]) + (m[h] - mg[h])) * 0.5f
                val vertical = ((a[x] - ag[x]) + (b[x] - bg[x])) * 0.5f
                val redRow = cfa[k xor 1] == 0
                dr = if (redRow) horizontal else vertical
                db = if (redRow) vertical else horizontal
            } else {
                val d1 = abs(ag[l] - bg[h]) + 2 * sigma
                val d2 = abs(ag[h] - bg[l]) + 2 * sigma
                val v1 = (a[l] - ag[l]) + (b[h] - bg[h])
                val v2 = (a[h] - ag[h]) + (b[l] - bg[l])
                val other = 0.5f * (v1 * d2 + v2 * d1) / (d1 + d2)
                dr = if (c == 0) m[x] - g else other
                db = if (c == 2) m[x] - g else other
            }
            color(out, p, g, dr, db)
            p += 3
        }
    }

    // For small previews every complete Bayer cell contributes to a linear
    // half-size proxy. Subsequent area reduction retains tiny bright sources.
    fun preview(row: Int, out: FloatArray) {
        val y = area.y + 2 * row
        val top = load(y)
        val bottom = load(y + 1)
        val start = area.x - left
        val phase = phase(y) xor (start and 1)
        val red = cfa.indexOf(0) xor phase
        val blue = red xor 3
        val greenA = red xor 1
        val greenB = red xor 2
        val rLine = if (red < 2) top else bottom
        val bLine = if (blue < 2) top else bottom
        var p = 0
        for (i in 0 until area.width / 2) {
            val x = start + i * 2
            val g = 0.5f * (rLine[x + (greenA and 1)] + bLine[x + (greenB and 1)])
            color(out, p, g, rLine[x + (red and 1)] - g, bLine[x + (blue and 1)] - g)
            p += 3
        }
    }

    private fun color(out: FloatArray, p: Int, g: Float, dr: Float, db: Float) {
        val mat = data.color.matrix
        // Fade noisy chroma near black and neutralize *jointly* saturated
        // highlights. Keep colored lights and unbounded luminance until tone mapping.
        val low = g + minOf(0f, dr, db)
        val peak = maxOf(0f, g + maxOf(0f, dr, db))
        val clip = ((low - 0.85f) / 0.15f).coerceIn(0f, 1f)
        val chroma = (1 - clip) * peak / (peak + 2 * sigma)
        val mid = g + clip * (peak - g) * 0.25f
        out[p] = mid + chroma * (mat[0] * dr + mat[2] * db)
        out[p + 1] = mid + chroma * (mat[3] * dr + mat[5] * db)
        out[p + 2] = mid + chroma * (mat[6] * dr + mat[8] * db)
    }
}
