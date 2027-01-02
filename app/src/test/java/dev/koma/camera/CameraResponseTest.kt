package dev.koma.camera

import org.junit.Assert.*
import org.junit.Test

class CameraResponseTest {
    private val base = Recipe(Look.CAMERA, Ratio.SENSOR)

    private fun render(rgb: FloatArray, recipe: Recipe = base, raw: Boolean = true): Int {
        val frame = RenderFrame(Area(0, 0, 4, 4), recipe, raw, false)
        var result = 0
        Film(frame, recipe, raw, 17).process(
            { _, row -> for (i in row.indices) row[i] = rgb[i % 3] },
            { _, row -> result = row[0] }
        )
        return result
    }

    @Test fun rampIsStrictlyIncreasingIncludingTableJoinAndWhiteShoulder() {
        assertEquals(0f, CameraResponse.tone(0f), 0f)
        var previous = 0f
        for (i in 1..65536) {
            val value = CameraResponse.tone(i / 16384f)
            assertTrue("step $i", value > previous && value < 1f)
            previous = value
        }
        assertTrue(CameraResponse.tone(64f) < 1f)
        assertTrue(CameraResponse.tone(.18f) in .20f.. .21f)
        assertTrue(CameraResponse.tone(.85578f) in .78f.. .80f)
        assertEquals(0f, CameraResponse.amount(.003f), 0f)
    }

    @Test fun grayAxisIsStableAndEditGainAppliedOnce() {
        for (i in 0..72) {
            val pixels = FloatArray(3) { i * i / 1024f }
            val pixel = render(pixels)
            assertEquals(pixel and 255, pixel ushr 8 and 255)
            assertEquals(pixel and 255, pixel ushr 16 and 255)
            assertEquals(pixel, render(pixels, base.copy(keepRaw = true)))
        }
        val mid = FloatArray(3) { .18f }
        val plus = render(mid, base.copy(editEv = 1f))
        assertEquals(plus, render(FloatArray(3) { .36f }))
        assertTrue((plus and 255) > (render(mid) and 255))
        assertEquals(render(mid), render(mid, base.copy(ev = 1f)))
    }

    @Test fun highChromaExposureRemainsBoundedWithoutClippingNegativeInputsEarly() {
        for (y in listOf(.0f, .001f, .18f, .8f, 1.8f, 8f)) {
            val boost = CameraResponse.printLight(y, 4f, -1f, CameraResponse.amount(y))
            assertTrue(boost >= y && boost <= y * 1.111f)
            assertEquals(y, CameraResponse.printLight(y, 0f, 0f, 1f), 0f)
        }
        val red = render(floatArrayOf(1.8f, -.02f, .03f))
        val blue = render(floatArrayOf(-.05f, .15f, 2f))
        assertTrue((red ushr 16 and 255) > (red and 255))
        assertTrue((blue and 255) > (blue ushr 16 and 255))
        assertEquals(0, render(floatArrayOf(-.1f, 0f, -.1f)) and 0xffffff)
    }

    @Test fun alreadyRenderedSourcesKeepTheOriginalToneAndGain() {
        val film = Film(RenderFrame(Area(0, 0, 6, 4), base, false, false), base, false, 3)
        val v = .18f
        assertEquals(v + v * (1f - v) * (v - .25f) * .17f, film.tone(v), 0f)
        val pixel = floatArrayOf(.66f, .27f, .10f)
        assertEquals(render(pixel, raw = false), render(pixel, base.copy(keepRaw = true), false))
    }
}
