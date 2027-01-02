package dev.koma.camera

import org.junit.Assert.*
import org.junit.Test

class FramingTest {
    @Test fun frameStaysCenteredAndFitsBothOrientations() {
        for (ratio in Ratio.entries) for ((w,h) in listOf(1220f to 2700f, 2700f to 1220f)) {
            val f = frameFor(w, h, ratio)
            assertEquals(ratio.aspect(w > h), f.width/f.height, .0001f)
            assertEquals(w, f.left * 2 + f.width, .001f)
            assertEquals(h, f.top * 2 + f.height, .001f)
            assertTrue(f.contains(w/2,h/2))
            assertFalse(f.contains(0f,0f))
        }
    }

    @Test fun framingAndRenderingAgreeForBothModes() {
        for (ratio in Ratio.entries) for (look in Look.entries) for (zoom in listOf(1f,32f/23,2.6f)) {
            val frame = frameFor(1080f, 2340f, ratio)
            val jpeg = RenderFrame(Area(0,0,4096,3072), Recipe(look,ratio,crop=zoom),false,false)
            assertEquals(frame.width/frame.height, jpeg.height.toFloat()/jpeg.width, .001f)
            assertTrue(jpeg.area.x >= 0 && jpeg.area.y >= 0)
            assertTrue(jpeg.area.width + 2 * jpeg.area.x in 4095..4096)
            assertTrue(jpeg.area.height + 2 * jpeg.area.y in 3071..3072)
        }
    }

    @Test fun snapMatches32mmAcrossBothOrientationsOfAFourThirdsSensor() {
        for ((w, h) in listOf(4096 to 3072, 3072 to 4096)) {
            val base = requireNotNull(snapBaseMm(23f, w, h, w, h, w.toFloat() / h))
            val crop = snapCrop(base, 4f)
            assertEquals(1.33771f, crop, .00001f)
            assertEquals(32f, base * crop, .0001f)
            for (ratio in Ratio.entries) {
                val recipe = Recipe(Look.SNAP, ratio, crop = crop)
                val frame = RenderFrame(Area(0, 0, w, h), recipe, true, false)
                // Before the scan-size limit and the user's aspect ratio crop.
                assertEquals(3061.95, maxOf(frame.gateWidth, frame.gateHeight), .01)
                assertEquals(2041.30, minOf(frame.gateWidth, frame.gateHeight), .01)
                if (ratio == Ratio.FILM) {
                    assertEquals(3062, maxOf(frame.area.width, frame.area.height))
                    assertEquals(3000, maxOf(frame.width, frame.height))
                }
            }
        }
    }

    @Test fun snapAccountsForActiveMarginsAndStillAspectBeforeTheFilmGate() {
        // A 36 × 24 mm sensor already has a 3:2 gate. No rounding of focal length.
        assertEquals(23.42f, requireNotNull(snapBaseMm(23.42f, 6000, 4000, 6000, 4000, 1.5f)), .0001f)
        // A 16:9 still in a 5400 × 3600 active area leaves 4556.25 px of gate width.
        val limited = requireNotNull(snapBaseMm(23.42f, 6000, 4000, 5400, 3600, 16f / 9))
        assertEquals(23.42f * 6000 / 4556.25f, limited, .0001f)
        assertEquals(limited, requireNotNull(snapBaseMm(23.42f, 4000, 6000, 3600, 5400, 9f / 16)), .0001f)
        assertNull(snapBaseMm(23f, 4000, 3000, 4096, 3072, 4f / 3))
        assertNull(snapBaseMm(23f, 4000, 3000, 4000, 3000, Float.NaN))
    }

    @Test fun snapFallsBackToTheLensLabelAndRespectsAvailableCrop() {
        assertEquals(1f, snapCrop(85f, 4f), 0f)
        assertEquals(32f / 23f, snapCrop(Lens("primary", 23).snapBaseMm, 4f), .0001f)
        assertEquals(1.1f, snapCrop(23f, 1.1f), 0f)
    }

    @Test fun levelHysteresisSuppressesFlicker() {
        assertTrue(levelVisible(-5f,false))
        assertFalse(levelVisible(6f,false))
        assertTrue(levelVisible(-6f,true))
        assertFalse(levelVisible(7.1f,true))
    }

    @Test fun slideAndRotate() {
        assertEquals(Ratio.SQUARE, ratioAt(Ratio.SENSOR,-6))
        assertEquals(Ratio.WIDE,ratioAt(Ratio.SENSOR,6))
        assertEquals("2:3",ratioAt(Ratio.SENSOR,1).label(false))
        assertEquals("3:2",ratioAt(Ratio.SENSOR,1).label(true))
    }
}
