package dev.koma.camera

import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Test

class SnapExposureTest {
    private val light = ShotLight(1.67, 0.01, 388, false, 0f)
    private val recipe = Recipe(Look.SNAP, Ratio.SQUARE, light = light)
    private fun stops(sample: ShotLight): Double =
        checkNotNull(SnapExposure.forShot(recipe.copy(light = sample), true)).stops

    @Test fun mapsToFixedExposureBeforePrinting() {
        assertEquals(0.0, stops(ShotLight(10.0, 1.0 / 140, 400, false, 0f)), 1e-8)
        assertEquals(-5.606, stops(light), .003)
        for (ev in listOf(6, 8, 10, 12, 14, 15, 16)) {
            val input = ShotLight(2.0, 4.0 / 2.0.pow(ev), 100, false, 0f)
            assertEquals(ev - 11.77314, stops(input), .0001)
        }
    }

    @Test fun changingSensorExposurePreservesTheSceneAndManualOffsetOnce() {
        // Twice the integration time doubles the linear signal. The same scene
        // must print identically, except when the photographer requested +1 EV.
        val longer = light.copy(seconds = 0.02)
        val base = 0.12 * 2.0.pow(stops(light))
        assertEquals(base, 0.24 * 2.0.pow(stops(longer)), 1e-8)
        assertEquals(base, 0.24 * 2.0.pow(stops(light.copy(iso = 776))), 1e-8)
        assertEquals(2 * base, 0.24 * 2.0.pow(stops(longer.copy(compensation = 1f))), 1e-8)
    }

    @Test fun unknownOrUnreliableMeasurementsNeverBlackOutAnImage() {
        for (bad in listOf(null, light.copy(fired = null), light.copy(seconds = null),
            light.copy(seconds = 0.0), light.copy(aperture = Double.NaN), light.copy(iso = -1))) {
            assertNull(SnapExposure.forShot(recipe.copy(light = bad), true))
        }
        assertNull(SnapExposure.forShot(recipe.copy(look = Look.CAMERA), true))
        assertNull(SnapExposure.forShot(recipe.copy(imported = true), false))
        assertEquals(stops(light), SnapExposure.forShot(recipe.copy(keepRaw = true), true)!!.stops, 0.0)
        assertEquals(stops(light), SnapExposure.forShot(recipe.copy(imported = true), true)!!.stops, 0.0)
        assertEquals(stops(light) / 2, SnapExposure.forShot(recipe, false)!!.stops, 1e-6)
    }

    @Test fun flashKeepsTheLitSubjectAndDoesNotUseAmbientTime() {
        val flash = SnapExposure.forShot(recipe.copy(light = light.copy(fired = true)), true)!!
        assertEquals(0.0, flash.stops, 0.0)
        assertEquals(0.0, stops(light.copy(fired = true, seconds = 0.25)), 0.0)
        assertTrue(flash.printLight(.03f) < .03f)
        assertEquals(.42f, flash.printLight(.42f), 0f)
        for (exposure in listOf(flash, SnapExposure.forShot(recipe, true)!!)) {
            val luma = listOf(0f, .001f, .03f, .09f, .17f, .18f, .19f, .35f, .9f, 1.4f, 4f)
            assertTrue(luma.map(exposure::printLight).zipWithNext().all { it.first < it.second })
            assertEquals(.18f, exposure.printLight(.18f), 1e-6f)
        }
    }
}
