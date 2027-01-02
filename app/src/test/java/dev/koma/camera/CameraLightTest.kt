package dev.koma.camera

import org.junit.Assert.*
import org.junit.Test

class CameraLightTest {
    private val dim = FloatArray(3) { .03f }
    private val cast = floatArrayOf(.41f, .50f, .48f)
    private val sky = floatArrayOf(.42f, .50f, .62f)

    private fun sample(scale: Float = 1f, pixel: (Int, Int) -> FloatArray) =
        CameraLight.sample(80, 48, scale) { y, line ->
            for (x in 0 until 80) pixel(x, y).copyInto(line, x * 3)
        }

    private fun scene(bright: FloatArray = cast) =
        sample { x, _ -> if (x % 8 == 0) bright else dim }

    private fun neutral(light: CameraLight) {
        assertEquals(1f, light.red, 1e-6f)
        assertEquals(1f, light.green, 1e-6f)
        assertEquals(1f, light.blue, 1e-6f)
    }

    @Test fun distributedBrightFurCorrectsRedDeficitAndProtectsHighlights() {
        val light = scene()
        assertTrue(light.red / light.green in 1.15f..1.221f)
        assertTrue(light.blue / light.green in 1f..1.06f)
        assertEquals(1f, .2126f * light.red + .7152f * light.green + .0722f * light.blue, 1e-5f)
        assertTrue(light.map(.03f) in .09f.. .15f)
        assertEquals(0f, light.map(0f), 0f)
        assertTrue(light.map(.0001f) < .00015f)
        assertTrue(light.map(1f) < 2f)
        for (i in 1..4096) {
            assertTrue(light.map((i - 1) / 256f) < light.map(i / 256f))
        }
    }

    @Test fun skiesWarmLightColorAndClippedChannelsCannotSetWhiteBalance() {
        neutral(scene(sky))
        neutral(scene(floatArrayOf(.54f, .50f, .45f)))
        neutral(scene(floatArrayOf(.10f, .50f, .25f)))
        neutral(scene(floatArrayOf(.80f, .98f, .92f)))
        neutral(scene(FloatArray(3) { .50f }))
        neutral(sample { _, _ -> cast })
    }

    @Test fun rejectsSinglePatchAndInconsistentWhitePoints() {
        // More than enough eligible samples, but all from one region.
        neutral(sample { x, y -> when {
            x < 10 && y < 6 -> cast
            x % 8 == 0 -> sky
            else -> dim
        } })
        val blueDeficit = floatArrayOf(.41f, .50f, .405f)
        val blueExcess = floatArrayOf(.41f, .50f, .535f)
        neutral(sample { x, _ -> when (x % 16) {
            0 -> blueDeficit
            8 -> blueExcess
            else -> dim
        } })
    }

    @Test fun noGainOnBlackFramesTinyReflectionsOrWellExposedScenes() {
        val black = FloatArray(3)
        for (light in listOf(
            sample { _, _ -> black },
            sample { x, y -> if (x < 5 && y < 3) cast else black },
            sample { _, _ -> FloatArray(3) { .25f } },
            sample { _, _ -> floatArrayOf(Float.NaN, 0f, 0f) }
        )) {
            neutral(light)
            assertEquals(1f, light.lift, 0f)
        }
    }

    @Test fun captureBiasAffectsTheSignalOnceAndEditsRemainEffective() {
        val reference = scene()
        val halfDim = FloatArray(3) { dim[it] / 2 }
        val halfCast = FloatArray(3) { cast[it] / 2 }
        val darker = sample(scale = 2f) { x, _ -> if (x % 8 == 0) halfCast else halfDim }
        assertEquals(reference.lift, darker.lift, 1e-6f)
        assertEquals(reference.red, darker.red, 1e-6f)
        assertTrue(darker.map(halfDim[0]) < reference.map(dim[0]))
        val base = Recipe(Look.CAMERA, Ratio.FILM)
        assertEquals(render(base, reference), render(base.copy(ev = -1f), reference))
        assertTrue(render(base.copy(editEv = 1f), reference).first() > render(base, reference).first())
        for ((recipe, raw) in listOf(base.copy(look = Look.SNAP) to true, base to false)) {
            assertEquals(render(recipe, CameraLight.identity, raw), render(recipe, reference, raw))
        }
    }

    private fun render(recipe: Recipe, light: CameraLight, raw: Boolean = true): List<Int> {
        val frame = RenderFrame(Area(0, 0, 12, 8), recipe, raw, false)
        val out = mutableListOf<Int>()
        Film(frame, recipe, raw, 123, camera = light).process(
            { _, row -> row.fill(.03f) }, { _, row -> out.addAll(row.toList()) }
        )
        return out
    }
}
