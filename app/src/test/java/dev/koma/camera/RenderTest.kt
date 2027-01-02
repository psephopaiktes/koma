package dev.koma.camera

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class RenderTest {
    @Test fun snapUsesFilmGateBeforeSelectedRatio() {
        val source = Area(10, 15, 4500, 3375)
        val frame = RenderFrame(source, Recipe(Look.SNAP, Ratio.SQUARE, crop = 1.5f), true, false)
        assertEquals(Area(1260, 702, 2000, 2000), frame.area)
        assertEquals(2000, frame.width)
        val wide = RenderFrame(source, Recipe(Look.SNAP, Ratio.WIDE), true, false)
        assertEquals(3000, wide.width)
        assertEquals(1688, wide.height)
        val portrait = RenderFrame(Area(0, 0, 3072, 4096), Recipe(Look.SNAP, Ratio.PRINT), true, false)
        assertEquals(2000, portrait.width)
        assertEquals(2500, portrait.height)
    }

    @Test fun cropsStayInsideAndScaleToMemoryLimits() {
        for (source in listOf(Area(0, 0, 8192, 6144), Area(4, 3, 3025, 4033))) {
            for (look in Look.entries) for (ratio in Ratio.entries) for (raw in listOf(false, true)) {
                val recipe = Recipe(look, ratio)
                val main = RenderFrame(source, recipe, raw, false)
                val preview = RenderFrame(source, recipe, raw, true)
                assertEquals(main.area, preview.area)
                assertTrue(main.area.x >= source.x && main.area.y >= source.y)
                assertTrue(main.area.x + main.area.width <= source.width + source.x)
                assertTrue(main.area.y + main.area.height <= source.height + source.y)
                assertTrue(main.width * main.height <= if (raw) 20_000_000 else 16_000_000)
                assertTrue(preview.width * preview.height <= 1_000_000)
                for (frame in listOf(main, preview)) {
                    assertTrue(abs(frame.width - frame.height * ratio.aspect(source.width > source.height)) < 2f)
                }
            }
        }
    }

    @Test fun allExifOrientationsIncludingPartialBand() {
        val w = 5
        val h = 35
        for (orientation in 1..8) {
            val writer = Upright(w, h, orientation)
            val result = IntArray(w * h)
            for (y in 0 until h) {
                writer.accept(y, IntArray(w) { y * w + it }) { strip, x, top, width, height ->
                    for (j in 0 until height) {
                        strip.copyInto(result, (top + j) * writer.width + x, j * width, (j + 1) * width)
                    }
                }
            }
            val expected = IntArray(w * h) {
                val x = it % writer.width
                val y = it / writer.width
                when (orientation) {
                    1 -> y * w + x
                    2 -> y * w + (w - x - 1)
                    3 -> (h - y - 1) * w + (w - x - 1)
                    4 -> (h - y - 1) * w + x
                    5 -> x * w + y
                    6 -> (h - x - 1) * w + y
                    7 -> (h - x - 1) * w + (w - y - 1)
                    else -> x * w + (w - y - 1)
                }
            }
            assertArrayEquals("Orientation $orientation", expected, result)
        }
    }

    @Test fun linearResizePreservesIntegralAndIncludesLastPixel() {
        val frame = RenderFrame(Area(0, 0, 1501, 1501), Recipe(Look.CAMERA, Ratio.SQUARE), true, true)
        val resized = ResizeRows(frame) { y, input ->
            input.fill(0f)
            if (y == 1500) input[input.lastIndex] = 1f
        }
        val output = FloatArray(frame.width * 3)
        var total = 0.0
        for (y in 0 until frame.height) {
            resized.row(y, output)
            total += output.sum()
        }
        assertEquals(1.0, total * 1501 * 1501 / frame.width / frame.height, 1e-5)
    }

    @Test fun highlightShoulderAndExposureAreMonotonic() {
        val area = Area(0, 0, 90, 60)
        for (look in Look.entries) {
            val recipe = Recipe(look, Ratio.FILM)
            val frame = RenderFrame(area, recipe, true, false)
            val film = Film(frame, recipe, true, 123)
            val values = listOf(0f, .001f, .05f, .18f, .4f, .85f, 1f, 1.3f, 2f, 4f, 10f).map(film::tone)
            assertTrue(values.zipWithNext().all { it.first < it.second })
            assertTrue(values.last() < 1f)
            fun render(capture: Float, edit: Float, seed: Int = 123): IntArray {
                val out = IntArray(frame.width * frame.height)
                Film(frame, recipe.copy(ev = capture, editEv = edit), true, seed)
                    .process({ _, row -> row.fill(0.18f) }, { y, pixels -> pixels.copyInto(out, y * frame.width) })
                return out
            }
            val normal = render(0f, 0f)
            assertArrayEquals(normal, render(2f, 0f))
            assertTrue(normal[0] < render(0f, 1f)[0])
            if (look == Look.SNAP) assertFalse(normal.contentEquals(render(0f, 0f, 456)))
            else assertEquals(1, normal.distinct().size)
        }
    }
}
