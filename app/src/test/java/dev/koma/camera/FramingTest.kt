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

    @Test fun snapDoesNotZoomOutPastPhysicalLens() {
        assertEquals(1f, snapCrop(85,4f),0f)
        assertEquals(32f/23f, snapCrop(23,4f),.0001f)
        assertEquals(1.1f, snapCrop(23,1.1f),0f)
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
