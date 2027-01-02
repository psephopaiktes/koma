package dev.koma.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.*
import org.junit.Test

/** Only touches rows and files for the UUID allocated by this test. */
class LibraryDeviceTest {
    @Test fun rawSwitchChangesOnlyRetentionAfterPublishingOneDevelopedJpeg() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val original = TiledFixture.bytes()
        for (retain in listOf(false, true)) {
            val recipe = Recipe(Look.CAMERA, Ratio.SENSOR, keepRaw = retain)
            val dir = Library.prepare(context, recipe)
            val saved = File(context.noBackupFilesDir, "shots/${dir.name}")
            val dng = File(dir, "capture.dng")
            val jpeg = File(dir, "capture.jpg")
            try {
                val light = ShotLight(1.67, .01, 388, true, 0f)
                SaveRecord.recordLight(dir, light)
                // A solid, landscape JPEG cannot produce the rotated dark/light split of the DNG.
                val flat = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
                flat.eraseColor(0xff808080.toInt())
                jpeg.outputStream().use { assertTrue(flat.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                flat.recycle()
                dng.writeBytes(original)
                val source = Source(jpeg, dng)
                if (!retain) {
                    // Simulate an interrupted write before publication. Both inputs must survive it.
                    val blocked = File(dir, "developing.jpg")
                    assertTrue(blocked.mkdir())
                    File(blocked, "busy").writeText("occupied")
                    assertThrows(IllegalStateException::class.java) { Library.finish(context, dir, source, recipe) }
                    assertArrayEquals(original, dng.readBytes())
                    assertTrue(jpeg.isFile)
                    assertTrue(blocked.deleteRecursively())
                }
                Library.finish(context, dir, source, recipe)
                val shot = Library.shots(context).single { it.id == dir.name }
                assertTrue(Library.visible(context, shot))
                assertTrue(shot.record.usedRaw)
                assertNull(shot.record.warning)
                assertNull(shot.record.jpeg)
                assertEquals(retain, shot.record.recipe.keepRaw)
                assertEquals(light, shot.record.recipe.light)
                val draft = readDraft(context, null, shot, Look.CAMERA)
                try {
                    assertEquals(if (retain) light else null, draft.initial.light)
                } finally {
                    Library.cancel(draft.dir)
                }
                assertFalse(dir.exists())
                val expected = if (retain) setOf(SaveRecord.RECORD, dng.name) else setOf(SaveRecord.RECORD)
                assertEquals(expected, saved.list()?.toSet())
                if (retain) assertArrayEquals(original, checkNotNull(shot.raw).readBytes())
                else {
                    assertNull(shot.record.dng)
                    assertNull(shot.raw)
                }
                checkNotNull(resolver.query(images, arrayOf("_display_name", "mime_type"),
                    "_display_name LIKE ?", arrayOf("%${dir.name}%"), null)).use {
                    assertEquals(1, it.count)
                    assertTrue(it.moveToFirst())
                    assertEquals("KOMA_${dir.name}.jpg", it.getString(0))
                    assertEquals("image/jpeg", it.getString(1))
                }
                val bitmap = checkNotNull(resolver.openInputStream(checkNotNull(shot.uri))).use {
                    checkNotNull(BitmapFactory.decodeStream(it))
                }
                assertEquals(48, bitmap.width)
                assertEquals(64, bitmap.height)
                assertTrue((bitmap.getPixel(20, 56) and 255) - (bitmap.getPixel(20, 8) and 255) > 75)
                bitmap.recycle()
            } finally {
                val current = if (saved.isDirectory) saved else dir
                val uri = runCatching { SaveRecord.read(current).uri?.let(Uri::parse) }.getOrNull()
                if (uri != null) resolver.delete(uri, null, null)
                Library.cancel(dir)
                saved.deleteRecursively()
                dir.deleteRecursively()
            }
        }
    }

    @Test fun publishOneUprightJpegThenLoseRowDuringCrashRecovery() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val dir = Library.prepare(context)
        val saved = File(context.noBackupFilesDir, "shots/${dir.name}")
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val filename = "KOMA_${dir.name}.jpg"
        fun count(): Int = checkNotNull(resolver.query(
            images, arrayOf("_id"), "_display_name=?", arrayOf(filename), null
        )).use { it.count }
        try {
            val input = File(dir, "capture.jpg")
            val bitmap = Bitmap.createBitmap(480, 360, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xff559966.toInt())
            FileOutputStream(input).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            bitmap.recycle()
            ExifInterface(input).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, "6")
                setAttribute(ExifInterface.TAG_MODEL, "test camera")
                setLatLong(35.7, 139.8)
                saveAttributes()
            }
            assertEquals(0, count())
            Library.finish(context, dir, Source(input, null), Recipe(Look.CAMERA, Ratio.PRINT, imported = true))
            val shot = Library.shots(context).first { it.id == dir.name }
            assertTrue(Library.visible(context, shot))
            assertEquals(1, count())
            assertEquals(listOf(SaveRecord.RECORD), saved.list()?.toList())
            val uri = checkNotNull(shot.uri)
            val jpeg = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val meta = ExifInterface(jpeg.inputStream())
            assertEquals("test camera", meta.getAttribute(ExifInterface.TAG_MODEL))
            assertEquals(1, meta.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
            assertTrue(meta.latLong != null)
            val share = java.io.ByteArrayOutputStream()
            writePrivateJpeg(jpeg.inputStream(), share)
            assertNull(ExifInterface(share.toByteArray().inputStream()).latLong)
            val result = BitmapFactory.decodeStream(share.toByteArray().inputStream())
            assertEquals(360, result.width)
            assertEquals(450, result.height)
            result.recycle()

            // Restore the final pre-update checkpoint, as if the process died while
            // MediaStore committed the row and the user deleted it before restart.
            shot.record.copy(phase = SavePhase.PUBLISHING).persist(saved)
            assertTrue(saved.renameTo(dir))
            assertEquals(1, resolver.delete(uri, null, null))
            assertNotNull(Library.finish(context, dir, Source(input, null), shot.record.recipe))
            assertEquals(SavePhase.UNKNOWN, SaveRecord.read(saved).phase)
            assertEquals(0, count())
        } finally {
            val current = if (saved.isDirectory) saved else dir
            val uri = runCatching { SaveRecord.read(current).uri?.let(Uri::parse) }.getOrNull()
            if (uri != null) runCatching { resolver.delete(uri, null, null) }
            saved.deleteRecursively()
            dir.deleteRecursively()
        }
    }
}
