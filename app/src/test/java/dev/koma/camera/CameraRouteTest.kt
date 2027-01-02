package dev.koma.camera

import org.junit.Assert.*
import org.junit.Test

class CameraRouteTest {
    private class Sensor(
        override val lens: Lens,
        override val supportsRaw: Boolean,
        override val physicalId: String? = null
    ) : NativeLens

    private val wide = Sensor(Lens("0/wide", 14), false, "wide")
    private val main = Sensor(Lens("0", 23), true)
    private val tele = Sensor(Lens("0/tele", 75), true, "tele")

    @Test fun sortNativeAnglesAndPreferRawThenPublicIdForDuplicates() {
        val jpegTele = Sensor(Lens("2", 75), false)
        val otherMain = Sensor(Lens("0/main", 23), true, "main")
        val sorted = listOf(jpegTele, otherMain, tele, main, wide).nativeLensOrder()
        assertEquals(listOf(wide, main, otherMain, tele, jpegTele), sorted)
        assertEquals(listOf(wide, main, tele), sorted.distinctBy { it.lens.mm })
    }

    @Test fun selectJpegOnlyAndRawChildrenByTheirExactIds() {
        val available = listOf(wide, main, tele)
        val jpeg = requireNotNull(available.nativeRoute("0/wide"))
        assertSame(wide, jpeg.target)
        assertFalse(jpeg.withRaw)
        assertNull(jpeg.jpegFallback())
        val raw = requireNotNull(available.nativeRoute("0/tele"))
        assertSame(tele, raw.target)
        assertTrue(raw.withRaw)
        val fallback = requireNotNull(raw.jpegFallback())
        assertSame(tele, fallback.target)
        assertFalse(fallback.withRaw)
        assertNull(fallback.jpegFallback())
    }

    @Test fun missingSelectionDefaultsToNearestAvailableNormalLens() {
        assertSame(main, listOf(wide, main, tele).nativeRoute(null)?.target)
        assertSame(wide, listOf(wide, tele).nativeRoute("unavailable")?.target)
        assertNull(emptyList<Sensor>().nativeRoute(null))
    }

    @Test fun useADngCreatorCompatibleSizeEvenWhenABinnedSizeIsAlsoAdvertised() {
        val binned = 4096 to 3072
        val active = 8192 to 6144
        val full = 8224 to 6176
        assertEquals(active, dngSize(listOf(binned, full, active), active, full))
        assertEquals(full, dngSize(listOf(binned, full), active, full))
        assertNull(dngSize(listOf(binned), active, full))
        assertNull(dngSize(listOf(16000 to 12000), null, 16000 to 12000))
    }
}
