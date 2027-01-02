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
