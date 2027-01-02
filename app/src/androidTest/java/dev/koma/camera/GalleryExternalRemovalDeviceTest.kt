package dev.koma.camera

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns as M
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Change the MediaStore row without going through KOMA's deletion code. */
class GalleryExternalRemovalDeviceTest {
    private fun withCapture(keepRaw: Boolean, test: (Context, Shot, Uri, ByteArray) -> Unit) {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val recipe = Recipe(Look.CAMERA, Ratio.SENSOR, keepRaw = keepRaw)
        val bytes = TiledFixture.bytes()
        val work = Library.prepare(c, recipe)
        val archive = File(c.noBackupFilesDir, "shots/${work.name}")
        var published: Uri? = null
        try {
            val input = File(work, "capture.dng").apply { writeBytes(bytes) }
            Library.finish(c, work, Source(null, input), recipe)
            val uri = Uri.parse(checkNotNull(SaveRecord.read(archive).uri))
            published = uri
            val shot = Library.shots(c).single { it.id == work.name }
            assertEquals(uri, shot.uri)
            assertTrue(Library.visible(c, shot))
            test(c, shot, uri, bytes)
        } finally {
            // Restore failures can leave a system trash prefix on this test's JPEG.
            published?.let { uri ->
                val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
                val cols = arrayOf(M.OWNER_PACKAGE_NAME, M.DISPLAY_NAME)
                val ours = c.contentResolver.query(uri, cols, args, null)?.use {
                    it.moveToFirst() && it.getString(0) == c.packageName && it.getString(1).contains(work.name)
                }
                if (ours == true) c.contentResolver.delete(uri, args)
            }
            Library.cancel(work)
            work.deleteRecursively()
            archive.deleteRecursively()
        }
    }

    @Test fun jpegOnlyDisappearsInTrashReturnsOnRestoreAndDisappearsOnRemoval() {
        withCapture(keepRaw = false) { c, shot, uri, _ ->
            fun current() = Library.shots(c).singleOrNull { it.id == shot.id }
            fun setTrashed(value: Boolean) {
                val values = ContentValues().apply { put(M.IS_TRASHED, if (value) 1 else 0) }
                val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
                assertEquals(1, c.contentResolver.update(uri, values, args))
            }
            assertNull(shot.raw)
            setTrashed(true)
            assertNull(current())
            setTrashed(false)
            val restored = checkNotNull(current())
            assertEquals(uri, restored.uri)
            assertTrue(Library.visible(c, restored))
            assertEquals(1, c.contentResolver.delete(uri, null, null))
            assertNull(current())
        }
    }

    @Test fun externalJpegRemovalPreservesAnEditableRawOnlyOriginal() {
        withCapture(keepRaw = true) { c, shot, uri, bytes ->
            assertEquals(1, c.contentResolver.delete(uri, null, null))
            val shots = Library.shots(c).toList()
            val remaining = shots.single { it.id == shot.id }
            assertTrue(remaining.rawAlone)
            assertNull(remaining.uri)
            assertNull(GalleryPhotos(shots, rawOnly = false).pageOf(shot.id))
            assertNotNull(GalleryPhotos(shots, rawOnly = true).pageOf(shot.id))
            assertTrue(Deletion(listOf(remaining)).rawOnly)
            val draft = readDraft(c, null, remaining, Look.CAMERA)
            try {
                assertFalse(draft.canOverwrite)
                assertArrayEquals(bytes, checkNotNull(draft.source.dng).readBytes())
            } finally {
                Library.cancel(draft.dir)
            }
            val raw = checkNotNull(remaining.raw)
            assertArrayEquals(bytes, raw.readBytes())
            Library.delete(c, remaining, jpeg = false, raw = true)
            assertFalse(raw.exists())
            assertTrue(Library.shots(c).none { it.id == shot.id })
        }
    }
}
