package dev.koma.camera

import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class GalleryOverwriteDeviceTest {
    @Test fun overwriteOnlyTheOriginalPublishedJpegAndKeepItsRaw() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = c.contentResolver
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val saved = mutableListOf<File>()
        val uris = mutableListOf<Uri>()
        val bytes = TiledFixture.bytes()
        fun current(id: String) = Library.shots(c).single { it.id == id }
        fun jpeg(uri: Uri) = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        fun published() = checkNotNull(resolver.query(images, arrayOf("_id"),
            "owner_package_name=? AND relative_path=? AND is_pending=0",
            arrayOf(c.packageName, "Pictures/KOMA/"), null)).use { it.count }
        fun capture(): Shot {
            val recipe = Recipe(Look.CAMERA, Ratio.SENSOR, keepRaw = true)
            val dir = Library.prepare(c, recipe)
            saved += dir
            saved += File(c.noBackupFilesDir, "shots/${dir.name}")
            val raw = File(dir, "capture.dng").apply { writeBytes(bytes) }
            Library.finish(c, dir, Source(null, raw), recipe)
            return current(dir.name).also { uris += checkNotNull(it.uri) }
        }
        fun draft(shot: Shot?, uri: Uri? = null) =
            readDraft(c, uri, shot, Look.CAMERA).also { saved += it.dir }
        fun reject(item: Draft) {
            assertTrue(runCatching {
                Library.overwrite(c, item, item.initial.copy(ratio = Ratio.SQUARE))
            }.isFailure)
            Library.cancel(item.dir)
        }
        try {
            val first = capture()
            val other = capture()
            val uri = checkNotNull(first.uri)
            val otherUri = checkNotNull(other.uri)
            val untouched = jpeg(otherUri)
            val count = published()
            fun edit(ratio: Ratio, w: Int, h: Int, raw: Boolean) {
                val item = draft(current(first.id))
                assertTrue(item.canOverwrite)
                assertEquals(raw, item.source.dng != null)
                Library.overwrite(c, item, item.initial.copy(ratio = ratio))
                assertFalse(item.dir.exists())
                val shot = current(first.id)
                assertEquals(uri, shot.uri)
                assertTrue(Library.visible(c, shot))
                assertEquals(ratio, shot.record.recipe.ratio)
                assertEquals(raw, shot.record.usedRaw)
                if (raw) assertArrayEquals(bytes, checkNotNull(shot.raw).readBytes())
                else assertNull(shot.raw)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val data = jpeg(uri)
                BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                assertEquals(w, bounds.outWidth)
                assertEquals(h, bounds.outHeight)
                assertEquals(count, published())
            }
            val before = jpeg(uri)
            edit(Ratio.SQUARE, 48, 48, raw = true)
            // Recover pixels outside the previous crop from the retained DNG.
            edit(Ratio.SENSOR, 48, 64, raw = true)
            // A killed editor left the old record armed after replacing the JPEG.
            val undo = File(c.noBackupFilesDir, "edits/${first.id}")
            saved += undo
            assertTrue(undo.mkdirs())
            File(undo, "before.jpg").writeBytes(before)
            first.record.persist(undo)
            checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(before.copyOf(32)) }
            Library.recover(c)
            assertFalse(undo.exists())
            assertArrayEquals(before, jpeg(uri))
            assertEquals(first.record, current(first.id).record)
            Library.delete(c, current(first.id), jpeg = false, raw = true)
            edit(Ratio.SQUARE, 48, 48, raw = false)

            // An imported URI is never an overwrite target, even if we own it.
            val imported = draft(null, otherUri)
            assertFalse(imported.canOverwrite)
            reject(imported)
            assertArrayEquals(untouched, jpeg(otherUri))
            // A real concurrent change, even to another JPEG in the same row,
            // must not be mistaken for a metadata-only MediaStore rescan.
            val competing = draft(other)
            val changed = jpeg(uri)
            assertFalse(untouched.contentEquals(changed))
            checkNotNull(resolver.openOutputStream(otherUri, "wt")).use { it.write(changed) }
            reject(competing)
            assertArrayEquals(changed, jpeg(otherUri))
            val stale = draft(other)
            assertTrue(stale.canOverwrite)
            Library.delete(c, other, jpeg = true, raw = false)
            reject(stale)
            val rawOnly = draft(current(other.id))
            assertFalse(rawOnly.canOverwrite)
            reject(rawOnly)
            assertEquals(count - 1, published())
            assertArrayEquals(bytes, checkNotNull(current(other.id).raw).readBytes())
        } finally {
            uris.forEach { uri ->
                resolver.query(uri, arrayOf("_id"), null, null, null)?.use {
                    if (it.moveToFirst()) resolver.delete(uri, null, null)
                }
            }
            saved.forEach { it.deleteRecursively() }
        }
    }
}
