package dev.koma.camera

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

class SnapGrainTest {
    private fun codes(v: Float): Double =
        255.0 * if (v < .0031308f) 12.92 * v else 1.055 * v.toDouble().pow(1.0 / 2.4) - .055

    private fun stats(edge: Int, detail: Float): Double {
        val stage = SnapGrain(42, edge)
        val out = FloatArray(3)
        val square = DoubleArray(3)
        val sum = DoubleArray(3)
        val neighbors = DoubleArray(2)
        val previous = DoubleArray(3)
        val mean = codes(.18f)
        val start = edge / 2 - 128
        for (y in 0..255) for (x in 0..255) {
            stage.apply(start + x, edge / 3 - 128 + y, detail, .18f, .18f, .18f, out)
            for (c in 0..2) {
                val delta = codes(out[c]) - mean
                sum[c] += delta
                square[c] += delta * delta
                if (x > 0) neighbors[x % 2] += previous[c] * delta
                previous[c] = delta
            }
        }
        for (c in 0..2) assertEquals(0.0, sum[c] / 65536, .1)
        val correlation = neighbors.map { 2 * it / square.sum() }
        assertTrue(correlation.all { it in .10.. .75 })
        assertTrue(abs(correlation[0] - correlation[1]) < .10)
        val rms = square.map { sqrt(it / 65536) }
        if (edge == 3000 && detail == 0f) assertTrue(rms.all { it in .4..6.0 })
        return rms.average()
    }

    @Test fun stableMeanAndNoTwoPixelPattern() {
        val full = stats(3000, 0f)
        assertEquals(.5, stats(1500, 0f) / full, .025)
        assertTrue(stats(3000, .2f) < .25 * full)
    }

    @Test fun grainIsBoundedAcrossExposures() {
        val stage = SnapGrain(0x25ff12, 3000)
        val out = FloatArray(3)
        for (i in 0..2000) {
            val v = i / 2000f
            stage.apply(i, 412, 0f, v, v, v, out)
            assertTrue(out.all { it in 0f..1f })
            if (v == 0f || v == 1f) assertTrue(out.all { it == v })
        }
    }

    @Test fun repeatedCropsReferToTheSameFilmCoordinates() {
        val source = Area(0, 0, 903, 602)
        fun make(ratio: Ratio, seed: Int, keep: Boolean = false): IntArray {
            val recipe = Recipe(Look.SNAP, ratio, keepRaw = keep)
            val frame = RenderFrame(source, recipe, true, false)
            val out = IntArray(frame.width * frame.height)
            Film(frame, recipe, true, seed).process({ _, line -> line.fill(.18f) },
                { y, line -> line.copyInto(out, frame.width * y) })
            return out
        }
        val full = make(Ratio.FILM, 42)
        val crop = make(Ratio.SQUARE, 42)
        assertArrayEquals(crop, make(Ratio.SQUARE, 42, true))
        assertFalse(crop.contentEquals(make(Ratio.SQUARE, 312)))
        // The half-pixel optical center difference for an odd crop may
        // change endpoint rounding by one code, independently of grain.
        for (j in 0..601) for (i in 0..601) {
            val a = full[j * 903 + 150 + i]
            val b = crop[j * 602 + i]
            for (shift in 0..16 step 8) {
                assertTrue(abs(((a ushr shift) and 255) - ((b ushr shift) and 255)) <= 1)
            }
        }
    }
}
