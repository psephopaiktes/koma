package dev.koma.camera

import org.junit.Assert.*
import org.junit.Test

class SensorNoiseTest {
    private val wb = floatArrayOf(2f, 1f, 3f)

    @Test fun sensorVarianceUsesEachPlanesOwnProfileAndSquaredGain() {
        val profile = doubleArrayOf(.001, .0001, .002, .0002, .003, .0003)
        val n = requireNotNull(SensorNoise.from(profile, wb))
        // The same 10% raw signal after white balance.
        assertEquals(.0008f, n.variance(0, .2f), 1e-8f)
        assertEquals(.0004f, n.variance(1, .1f), 1e-8f)
        assertEquals(.0054f, n.variance(2, .3f), 1e-8f)
        assertEquals(.0027f, n.variance(2, -.1f), 1e-8f)
        val common = requireNotNull(SensorNoise.from(doubleArrayOf(.001, .0001), wb))
        assertEquals(.0018f, common.variance(2, .3f), 1e-8f)
    }

    @Test fun unusableProfilesLeaveDemosaicAlone() {
        assertNull(SensorNoise.from(null, wb))
        assertNull(SensorNoise.from(DoubleArray(6), wb))
        assertNull(SensorNoise.from(doubleArrayOf(.001, Double.NaN), wb))
        assertNull(SensorNoise.from(doubleArrayOf(.001, -.01), wb))
        assertNull(SensorNoise.from(DoubleArray(4) { .001 }, wb))
    }

    @Test fun attenuatesShadowVariationWithoutBlendingColorOrBrightnessEdges() {
        fun result(site: Float, g: Float, adjacent: Float, guide: Float, variance: Float = .00001f) =
            SensorNoise.smooth(site, g, variance, variance,
                adjacent, guide, adjacent, guide, adjacent, guide, adjacent, guide)
        assertTrue(result(.044f, .04f, .04f, .04f) in .04f.. .042f)
        assertEquals(.044f, result(.044f, .04f, .04f, .04f, 1e-8f), 0f)
        assertEquals(.09f, result(.09f, .04f, .03f, .04f), 0f)
        assertEquals(.04f, result(.04f, .04f, .104f, .10f), 0f)
        assertEquals(.5f, result(.5f, .5f, .497f, .5f), 0f)
    }
}
