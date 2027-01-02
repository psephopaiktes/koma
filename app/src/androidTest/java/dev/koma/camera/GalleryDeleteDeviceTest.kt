package dev.koma.camera

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class GalleryDeleteDeviceTest {
    @Test fun deleteOnlyConfirmedOutputsWithIndependentRawRetention() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = c.contentResolver
        val dirs = mutableListOf<File>()
        val uris = mutableListOf<Uri>()
        val bytes = TiledFixture.bytes()
        fun current(id: String) = Library.shots(c).singleOrNull { it.id == id }
        fun capture(): Shot {
            val recipe = Recipe(Look.CAMERA, Ratio.SENSOR, keepRaw = true)
            val work = Library.prepare(c, recipe)
            dirs += work
            dirs += File(c.noBackupFilesDir, "shots/${work.name}")
            val input = File(work, "capture.dng").apply { writeBytes(bytes) }
            Library.finish(c, work, Source(null, input), recipe)
            val shot = checkNotNull(current(work.name))
            uris += checkNotNull(shot.uri)
            return shot
        }
        fun missing(uri: Uri): Boolean =
            checkNotNull(resolver.query(uri, arrayOf("_id"), null, null, null)).use { !it.moveToFirst() }

        try {
            val first = capture()
            val second = capture()
            val duplicate = first.copy(record = first.record.copy(uri = second.record.uri))
            // Both a stale confirmation and a mismatched persisted pointer must fail closed.
            assertTrue(runCatching { Library.delete(c, duplicate, jpeg = true, raw = true) }.isFailure)
            duplicate.record.persist(first.dir)
            assertTrue(runCatching { Library.delete(c, duplicate, jpeg = true, raw = true) }.isFailure)
            first.record.persist(first.dir)
            assertTrue(Library.visible(c, second))
            assertTrue(Library.visible(c, first))
            assertArrayEquals(bytes, checkNotNull(first.raw).readBytes())

            Library.delete(c, first, jpeg = true, raw = false)
            assertTrue(missing(checkNotNull(first.uri)))
            val raw = checkNotNull(current(first.id))
            assertTrue(raw.rawAlone)
            assertArrayEquals(bytes, checkNotNull(raw.raw).readBytes())
            val draft = readDraft(c, null, raw, Look.CAMERA)
            try {
                assertArrayEquals(bytes, checkNotNull(draft.source.dng).readBytes())
            } finally {
                Library.cancel(draft.dir)
            }
            Library.delete(c, raw, jpeg = false, raw = true)
            assertNull(current(first.id))

            Library.delete(c, second, jpeg = false, raw = true)
            val jpg = checkNotNull(current(second.id))
            assertTrue(Library.visible(c, jpg))
            assertNull(jpg.raw)
            assertFalse(checkNotNull(second.raw).exists())
            resolver.delete(checkNotNull(jpg.uri), null, null)
            Library.delete(c, jpg, jpeg = true, raw = false)
            assertNull(current(second.id))

            val both = capture()
            Library.delete(c, both, jpeg = true, raw = true)
            assertNull(current(both.id))
            assertTrue(missing(checkNotNull(both.uri)))
            assertFalse(checkNotNull(both.raw).exists())
        } finally {
            uris.forEach { uri ->
                resolver.query(uri, arrayOf("_id"), null, null, null)?.use {
                    if (it.moveToFirst()) resolver.delete(uri, null, null)
                }
            }
            dirs.forEach { it.deleteRecursively() }
        }
    }
}
