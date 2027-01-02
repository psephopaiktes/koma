package dev.koma.camera

import org.junit.Assert.*
import org.junit.Test

class SnapNegativeTest {
    private fun y(rgb: FloatArray) = .2126f * rgb[0] + .7152f * rgb[1] + .0722f * rgb[2]

    @Test fun scanTracksIntegratedTransmissionAndRespectsTheMemoryLimit() {
        val model = SnapNegative.Scanner()
        assertTrue(SnapNegative.tableBytes < 512 * 1024)
        // Independent reference integration of the published inputs. The scanner
        // and the density split are assumptions, not measured lab scan colors.
        assertArrayEquals(doubleArrayOf(.58209, .08602, .04178), model.direct(.60, .08, .04), .00002)
        assertArrayEquals(doubleArrayOf(.04026, .08531, .50708), model.direct(.04, .08, .60), .00002)
        val out = FloatArray(3)
        for (i in 0..8) for (j in 0..8) for (k in 0..8) {
            val exact = model.direct(i / 8.0, j / 8.0, k / 8.0)
            SnapNegative.sample(i / 8f, j / 8f, k / 8f, out)
            for (c in 0..2) assertEquals(exact[c], out[c].toDouble(), .025)
        }
    }

    @Test fun grayRemainsNeutralBetweenNodesAndOutsideTheScanRange() {
        val out = FloatArray(3)
        for (i in 0..641) {
            val x = i * i / 16000f
            SnapNegative.color(x, x, x, x, out)
            for (v in out) assertEquals(x, v, .0001f)
        }
        for (v in listOf(-.5f, 0f, .000001f, .002f, .18f, 1f, 4f, 9f, 30f)) {
            val rgb = floatArrayOf(v, .25f, 1.2f)
            SnapNegative.color(rgb[0], rgb[1], rgb[2], y(rgb), out)
            assertTrue(out.all(Float::isFinite))
            assertEquals(y(rgb), y(out), .0001f)
        }
    }

    @Test fun redAndBlueHaveDistinctResponsesToExposureAtMatchedLuminance() {
        val out = FloatArray(3)
        for (hue in listOf(floatArrayOf(.6f, .08f, .04f), floatArrayOf(.04f, .08f, .6f))) {
            val shifts = listOf(.018f, .18f, .36f).map { light ->
                val k = light / y(hue)
                SnapNegative.color(hue[0] * k, hue[1] * k, hue[2] * k, light, out)
                assertEquals(light, y(out), .00001f)
                val peak = if (hue[0] > hue[2]) 0 else 2
                val old = 1f + 1.10f * (hue[peak] / y(hue) - 1f)
                old - out[peak] / light
            }
            assertTrue(shifts.all { it > .01f })
            assertTrue(shifts.max() - shifts.min() > .005f)
        }
    }

    @Test fun jpegAndSlrStillMatchTheAlpha10PixelSequences() {
        val source = Area(0, 0, 345, 231)
        fun render(look: Look, raw: Boolean): Long {
            val recipe = Recipe(look, Ratio.FILM, light = ShotLight(1.67, 1.0 / 1654, 52, false, 0f))
            val frame = RenderFrame(source, recipe, raw, false)
            var hash = 0L
            Film(frame, recipe, raw, 42).process({ row, line ->
                for (j in line.indices) line[j] = ((j * 317 + row * 4667) % 1592 - 57) / 1280f
            }, { _, pixels -> hash = hash * 31 + pixels.contentHashCode() })
            return hash
        }
        assertEquals(8784254980571988637L, render(Look.CAMERA, true))
        assertEquals(3301711216857335554L, render(Look.CAMERA, false))
        assertEquals(-1220354378301298924L, render(Look.SNAP, false))
    }
}
