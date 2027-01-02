package dev.koma.camera

import org.junit.Assert.*
import org.junit.Test

class CameraRouteTest {
    private val zoom = LogicalZoom("0", setOf("wide", "tele"), 24f, .5f, 4f)

    @Test fun logicalZoomMatchesHiddenAndIndependentlyOpenableMembers() {
        assertEquals(.5f, zoom.ratioFor("0", "wide", 12f))
        assertEquals(3f, zoom.ratioFor("tele", null, 72f))
        assertEquals(4f, zoom.ratioFor("0", "tele", 96f))
    }

    @Test fun unsupportedAnglesStayOnTheirDedicatedCamera() {
        assertNull(zoom.ratioFor("other", "wide", 12f))
        assertNull(zoom.ratioFor("0", "other", 72f))
        assertNull(zoom.ratioFor("other", null, 72f))
        assertNull(zoom.ratioFor("tele", null, null))
        assertNull(zoom.ratioFor("tele", null, Float.NaN))
        assertNull(zoom.ratioFor("0", "wide", 11f))
        assertNull(zoom.ratioFor("tele", null, 97f))
    }

    @Test fun waitForTheSelectedFieldOfViewIncludingTheReturnToOneX() {
        assertFalse(zoomApplied(3f, 1f))
        assertFalse(zoomApplied(1f, 3f))
        assertFalse(zoomApplied(.5f, null))
        assertFalse(zoomApplied(.5f, Float.NaN))
        assertTrue(zoomApplied(.5f, .501f))
        assertTrue(zoomApplied(1f, 1f))
    }

    @Test fun onlyExplicitRawShotsWithoutFlashRequestADng() {
        for (look in Look.entries) {
            val jpeg = Recipe(look, Ratio.SENSOR, keepRaw = false)
            val raw = jpeg.copy(keepRaw = true)
            for (flash in Flash.entries) {
                assertFalse(jpeg.captureRaw(flash, true))
                assertFalse(raw.captureRaw(flash, false))
                assertEquals(flash == Flash.OFF, raw.captureRaw(flash, true))
            }
        }
    }
}
