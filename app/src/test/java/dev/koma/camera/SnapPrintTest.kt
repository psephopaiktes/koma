package dev.koma.camera

import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Test

class SnapPrintTest {
    // At F10 and ISO 400, 1/140 s corresponds to zero stops of conversion.
    private fun recipe(ev: Int, fired: Boolean? = false, edit: Float = 0f) =
        Recipe(Look.SNAP, Ratio.FILM, editEv = edit,
            light = ShotLight(10.0, 2.0.pow(-ev) / 140.0, 400, fired, 0f))

    private fun print(recipe: Recipe, value: Float, raw: Boolean = true): IntArray {
        val frame = RenderFrame(Area(0, 0, 60, 40), recipe, raw, false)
        val out = IntArray(frame.width * frame.height)
        Film(frame, recipe, raw, 42).process({ _, line -> line.fill(value) },
            { y, row -> row.copyInto(out, frame.width * y) })
        return out
    }

    private fun green(recipe: Recipe, value: Float) =
        print(recipe, value).map { it ushr 8 and 255 }.average()

    @Test fun exposureSweepProtectsDaylightAndDoesNotReverseMiddleGray() {
        val stops = listOf(0, -2, -4, -6, -8)
        val floors = stops.map { green(recipe(it), 0f) }
        val mids = stops.map { green(recipe(it), .18f) }
        assertEquals(floors[0], floors[1], 0.0)
        assertTrue(floors.drop(1).zipWithNext().all { it.second > it.first })
        assertTrue(mids.zipWithNext().all { it.first > it.second })
        assertTrue(mids.zip(floors).all { it.first > it.second + 2 })
        assertTrue(green(recipe(0, true), 0f) < floors[3])
        assertTrue(SnapPrint.paperVeil(-12.0) <= .01801f)
        assertEquals(.0f, SnapPrint.paperVeil(2.0), .0f)
    }

    @Test fun editingAndRetentionDoNotRemeterThePaperFloor() {
        val ambient = recipe(-5)
        for (r in listOf(ambient, recipe(-5, true), recipe(-5, null))) {
            assertArrayEquals(print(r, .18f), print(r.copy(keepRaw = true), .18f))
            assertArrayEquals(print(r, 0f), print(r.copy(editEv = 2f), 0f))
            assertTrue(green(r.copy(editEv = 1f), .18f) > green(r, .18f))
        }
        assertArrayEquals(print(recipe(-5, null), .18f), print(ambient.copy(light = null), .18f))
        assertArrayEquals(print(recipe(-5, true), .18f), print(recipe(0, true), .18f))
        assertArrayEquals(print(ambient.copy(imported = true), .18f, false),
            print(ambient.copy(imported = true, light = null), .18f, false))
    }

    @Test fun lossFollowsTheGateAndRedReturnPreservesFlatFields() {
        assertEquals(1f, SnapPrint.transmission(0f), 0f)
        assertTrue(SnapPrint.transmission(.5f) in .82f.. .84f)
        assertTrue(SnapPrint.transmission(1f) in .73f.. .74f)
        for (value in listOf(-.01f, .18f, .65f, 1.5f, 4f)) {
            for (n in listOf(1, 2, 3, 9)) {
                val output = scatter(n) { _, _ -> value }
                assertTrue(output.all { kotlin.math.abs(it - SnapPrint.donor(value)) < 1e-5f })
            }
        }
        assertEquals(0f, SnapPrint.donor(.65f), 0f)
    }

    @Test fun brightReturnPreservesEnergyInCornersAndDuringRowReuse() {
        val n = 15
        for (p in listOf(0, 1, n / 2, n - 2, n - 1)) {
            val out = scatter(n) { x, y -> if (x == p && y == p) 2f else 0f }
            val energy = SnapPrint.donor(2f)
            assertEquals(energy, out.sum(), 1e-6f)
            assertTrue(out.all { it in 0f..energy })
            assertTrue(out[n * p + p] < energy)
            assertTrue(out.count { it > 0 } >= 9)
        }
    }

    private fun scatter(n: Int, red: (Int, Int) -> Float): FloatArray {
        val stage = RedScatter(n, n)
        val out = FloatArray(n * n)
        var next = 0
        for (y in 0 until n) {
            while (next <= minOf(y + 2, n - 1)) {
                stage.load(next, FloatArray(n * 3) { red(it / 3, next) }, 1f)
                next++
            }
            val line = FloatArray(n)
            stage.fill(y, line)
            line.copyInto(out, n * y)
        }
        return out
    }
}
