package dev.koma.camera

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FieldBundleTest {
    private val record = SaveRecord(Recipe(Look.CAMERA, Ratio.SENSOR, keepRaw = true),
        jpeg = null, dng = "capture.dng", phase = SavePhase.DONE)

    @Test fun countsActualInputBytesIndependentlyOfTheNumberOfShots() {
        // Exercise the 2 GiB boundary without allocating large files.
        fun shot(id: Int, bytes: Long) = Shot(File("$id-test"), record, object : File("capture.dng") {
            override fun length() = bytes
        })
        val full = (1..8).map { shot(it, MAX_INPUT) }
        assertTrue(FieldBundle.eligible(full))
        assertFalse(FieldBundle.eligible(full + shot(9, 1)))
        assertFalse(FieldBundle.eligible(listOf(shot(1, MAX_INPUT + 1))))
        assertFalse(FieldBundle.eligible(listOf(shot(1, 0))))
    }

    @Test fun writesThirtyTwoOriginalsWithMatchingTwoDigitManifestFolders() {
        val c = RuntimeEnvironment.getApplication()
        val shots = (1..32).map { id ->
            val dir = File(c.noBackupFilesDir, "shots/$id-test").apply { mkdirs() }
            record.persist(dir)
            Shot(dir, record, File(dir, "capture.dng").apply { writeBytes(byteArrayOf(id.toByte())) })
        }
        assertFalse(FieldBundle.eligible(shots + shots.first().copy(dir = File("33-test"))))
        assertThrows(CancellationException::class.java) {
            FieldBundle.prepare(c, shots) { throw CancellationException() }
        }
        val output = ByteArrayOutputStream()
        FieldBundle.prepare(c, shots).write(c, output)
        ZipInputStream(output.toByteArray().inputStream()).use { zip ->
            val folders = (1..32).map { it.toString().padStart(2, '0') }
            folders.forEachIndexed { i, folder ->
                assertEquals("$folder/original.dng", zip.nextEntry.name)
                assertArrayEquals(byteArrayOf((i + 1).toByte()), zip.readBytes())
            }
            assertEquals("manifest.json", zip.nextEntry.name)
            val manifest = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
            assertTrue(manifest.getBoolean("complete"))
            val items = manifest.getJSONArray("shots")
            assertEquals(folders, List(items.length()) { items.getJSONObject(it).getString("folder") })
            assertNull(zip.nextEntry)
        }
    }
}
