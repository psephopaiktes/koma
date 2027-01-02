package dev.koma.camera

/** NoiseProfile is in normalized sensor units. For white balance k and
 * already-balanced signal u = k*x, variance is k*S*u + k²*O. GainMap
 * propagates the remaining spatial gain squared during mosaic loading. */
internal class SensorNoise private constructor(
    private val slope: FloatArray, private val offset: FloatArray
) {
    fun variance(channel: Int, u: Float): Float =
        slope[channel] * u.coerceAtLeast(0f) + offset[channel]

    companion object {
        fun from(profile: DoubleArray?, balance: FloatArray): SensorNoise? {
            if (profile == null || (profile.size != 2 && profile.size != 6)) return null
            if (profile.any { !it.isFinite() || it < 0.0 } || profile.all { it == 0.0 }) return null
            fun pair(c: Int) = if (profile.size == 2) 0 else 2 * c
            return SensorNoise(
                FloatArray(3) { profile[pair(it)].toFloat() * balance[it] },
                FloatArray(3) { profile[pair(it) + 1].toFloat() * balance[it] * balance[it] }
            )
        }

        // Four same-channel neighbors at distance two. A compact support in both
        // green and color difference rejects edges, including isoluminant edges.
        // Variance of a difference of two similar samples is about twice that of one.
        fun smooth(
            site: Float, green: Float, siteVar: Float, greenVar: Float,
            l: Float, lg: Float, r: Float, rg: Float, t: Float, tg: Float, b: Float, bg: Float
        ): Float {
            val level = maxOf(green, site)
            if (level >= .24f || siteVar <= 0f || greenVar <= 0f) return site
            val marginG = 1f / (18f * greenVar.coerceIn(1e-12f, .0004f))
            val marginC = 1f / (18f * (siteVar + .5f * greenVar).coerceIn(1e-12f, .0016f))
            val center = site - green
            val dl = (l - lg) - center
            val dr = (r - rg) - center
            val dt = (t - tg) - center
            val db = (b - bg) - center
            fun weight(dc: Float, dg: Float) =
                (1f - dc * dc * marginC - dg * dg * marginG).coerceAtLeast(0f)
            val wl = weight(dl, lg - green)
            val wr = weight(dr, rg - green)
            val wt = weight(dt, tg - green)
            val wb = weight(db, bg - green)
            val sum = wl * dl + wr * dr + wt * dt + wb * db
            val weight = 1f + wl + wr + wt + wb
            val strength = ((.24f - level) / .18f).coerceAtMost(1f)
            return site + strength * (sum / weight)
        }
    }
}
