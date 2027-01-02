package dev.koma.camera

import android.hardware.camera2.CaptureResult
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun onlyDefinitelyUnpublishedJobsCanAllocateARow() {
        for (phase in SavePhase.entries) for (state in RowState.entries) {
            val shouldInsert = phase in setOf(SavePhase.QUEUED, SavePhase.WRITING) && state == RowState.MISSING
            assertEquals("$phase $state", shouldInsert, nextStep(phase, state) == SaveStep.INSERT)
        }
        assertEquals(SaveStep.COMMIT, nextStep(SavePhase.PUBLISHING, RowState.PENDING))
        assertEquals(SaveStep.FINISH, nextStep(SavePhase.PUBLISHING, RowState.PUBLISHED))
        assertEquals(SaveStep.FREEZE, nextStep(SavePhase.PUBLISHING, RowState.MISSING))
        assertEquals(SaveStep.WRITE, nextStep(SavePhase.QUEUED, RowState.PENDING))
        assertEquals(SaveStep.FINISH, nextStep(SavePhase.DONE, RowState.MISSING))
    }

    @Test fun recordSurvivesInterruptedCheckpointAndKeepsRecipe() {
        val dir = tmp.newFolder()
        val initial = SaveRecord(
            Recipe(Look.SNAP, Ratio.PRINT, true, 1.37f, -.3f, false, 1.2f),
            "original.jpg", "original.dng"
        )
        initial.persist(dir)
        assertEquals(initial, SaveRecord.read(dir))
        assertNull(SaveRecord.read(dir).rendererRevision)
        val armed = initial.copy(rendererRevision = RENDERER_REVISION, phase = SavePhase.PUBLISHING, uri = "content://media/test/91",
            usedRaw = true, warning = "撮影情報を確認してください")
        armed.persist(dir)
        File(dir, "record.tmp").writeText("partial")
        val stored = SaveRecord.read(dir)
        assertEquals(armed, stored)
        assertEquals(File(dir, "original.dng"), stored.source(dir).dng)
    }

    @Test fun restoreOnlyFinalizedCameraInputsAndNeverAnUnconfirmedImport() {
        val dir = tmp.newFolder()
        val recipe = Recipe(Look.SNAP, Ratio.FILM, keepRaw = true)
        File(dir, "input").writeText("draft")
        assertFalse(SaveRecord.restoreCapture(dir))
        SaveRecord(recipe, null, null).persist(dir, SaveRecord.REQUEST)
        val part = File(dir, "capture.jpg.part").apply { writeText("jpeg") }
        File(dir, "capture.dng.part").writeText("partial")
        assertFalse(SaveRecord.restoreCapture(dir))
        assertTrue(part.renameTo(File(dir, "capture.jpg")))
        assertTrue(SaveRecord.restoreCapture(dir))
        assertEquals(SaveRecord(recipe, "capture.jpg", null), SaveRecord.read(dir))
        val armed = SaveRecord.read(dir).copy(phase = SavePhase.PUBLISHING, uri = "content://media/31")
        armed.persist(dir)
        assertTrue(SaveRecord.restoreCapture(dir))
        assertEquals(armed, SaveRecord.read(dir))
    }

    @Test fun flashRequiresActualCaptureEvidenceAndAllowsSharedHardware() {
        assertEquals(true, flashFired(CaptureResult.FLASH_STATE_PARTIAL, null, true))
        assertEquals(true, flashFired(CaptureResult.FLASH_STATE_UNAVAILABLE, CaptureResult.FLASH_STATE_FIRED, true))
        assertEquals(false, flashFired(null, CaptureResult.FLASH_STATE_READY, true))
        assertEquals(false, flashFired(null, null, false))
        assertNull(flashFired(null, null, true))
        assertNull(flashFired(null, null, null))
    }

    @Test fun liveSaveAndCrashRecoveryUseTheSameActualMetering() {
        val dir = tmp.newFolder()
        val recipe = Recipe(Look.SNAP, Ratio.FILM, keepRaw = true, ev = -.3f)
        val light = ShotLight(1.67, .01, 388, false, -1f / 3)
        SaveRecord.recordLight(dir, light)
        assertFalse(File(dir, SaveRecord.REQUEST).exists())
        SaveRecord(recipe, null, null).persist(dir, SaveRecord.REQUEST)
        SaveRecord.recordLight(dir, light)
        val measured = recipe.copy(light = light)
        assertEquals(measured, SaveRecord.captureRecipe(dir, recipe))
        val imported = recipe.copy(imported = true)
        assertEquals(imported, SaveRecord.captureRecipe(dir, imported))
        File(dir, "capture.dng").writeText("dng")
        assertTrue(SaveRecord.restoreCapture(dir))
        val restored = SaveRecord.read(dir)
        assertEquals(measured, restored.recipe)
        restored.copy(phase = SavePhase.DONE, usedRaw = true).persist(dir)
        assertEquals(measured, SaveRecord.read(dir).recipe)
    }

    @Test fun malformedOptionalMeteringCannotBlockSavingOrInventAFlash() {
        val dir = tmp.newFolder()
        val recipe = Recipe(Look.SNAP, Ratio.FILM)
        SaveRecord(recipe, null, null).persist(dir, SaveRecord.REQUEST)
        val request = File(dir, SaveRecord.REQUEST)
        request.appendText("light.aperture=NaN\nlight.seconds=-1\nlight.iso=400\nlight.fired=invalid\n")
        val partial = ShotLight(null, null, 400, null, null)
        assertEquals(partial, SaveRecord.captureRecipe(dir, recipe).light)
        File(dir, "capture.jpg").writeText("jpeg")
        assertTrue(SaveRecord.restoreCapture(dir))
        assertEquals(partial, SaveRecord.read(dir).recipe.light)
        request.writeText("broken")
        assertEquals(recipe, SaveRecord.captureRecipe(dir, recipe))
    }

    @Test fun recoveryKeepsBothInputsForDevelopmentEvenWhenRetentionIsOff() {
        val dir = tmp.newFolder()
        val recipe = Recipe(Look.SNAP, Ratio.FILM, keepRaw = false)
        SaveRecord(recipe, null, null).persist(dir, SaveRecord.REQUEST)
        val jpeg = File(dir, "capture.jpg").apply { writeText("jpeg") }
        val dng = File(dir, "capture.dng").apply { writeText("dng") }
        assertTrue(SaveRecord.restoreCapture(dir))
        val restored = SaveRecord.read(dir)
        assertFalse(restored.recipe.keepRaw)
        assertEquals(Source(jpeg, dng), restored.developmentSource(dir))
        assertTrue(jpeg.delete())
        assertEquals(Source(null, dng), restored.developmentSource(dir))
        jpeg.writeText("jpeg")
        dng.writeBytes(byteArrayOf())
        assertEquals(Source(jpeg, null), restored.developmentSource(dir))
        assertTrue(jpeg.delete())
        assertThrows(IllegalArgumentException::class.java) { restored.developmentSource(dir) }
    }

    @Test fun unknownProviderSizeCannotOverrunLimit() {
        val original = ByteArray(200_010) { it.toByte() }
        val exact = ByteArrayOutputStream()
        assertEquals(original.size.toLong(), copyBounded(original.inputStream(), exact, original.size.toLong()))
        assertArrayEquals(original, exact.toByteArray())
        val short = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) {
            copyBounded(original.inputStream(), short, 200_000L)
        }
        assertTrue(short.size() <= 200_000)
        assertThrows(IllegalArgumentException::class.java) {
            copyBounded(ByteArray(0).inputStream(), short)
        }
    }

    private fun jpeg(withMetadata: Boolean, secondScan: Boolean = false): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun segment(marker: Int, text: String) {
                out.writeShort(0xff00 or marker)
                out.writeShort(text.length + 2)
                out.writeBytes(text)
            }
            out.writeShort(0xffd8)
            if (withMetadata) {
                segment(0xe1, "Exif GPS")
                segment(0xe1, "XMP")
                segment(0xed, "IPTC")
                segment(0xfe, "secret")
            }
            segment(0xe2, "ICC_PROFILE\u0000AB")
            segment(0xc0, "frame")
            segment(0xda, "scan")
            out.write(ByteArray(65535))
            out.writeShort(0xff00)
            out.writeShort(0xffd1)
            if (secondScan) segment(0xe1, "GPS")
            out.writeShort(0xffd9)
            if (withMetadata) out.writeBytes("trailing motion photo")
        }
        return bytes.toByteArray()
    }

    @Test fun jpegShareStripsMetadataPreservesScansAndRejectsUnexpectedSegments() {
        val out = ByteArrayOutputStream()
        writePrivateJpeg(jpeg(true).inputStream(), out)
        assertArrayEquals(jpeg(false), out.toByteArray())
        assertThrows(IllegalArgumentException::class.java) {
            writePrivateJpeg(jpeg(true, true).inputStream(), out)
        }
    }
}
