package dev.koma.camera

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Looper
import androidx.exifinterface.media.ExifInterface
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "ja-rJP-w360dp-h760dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LaunchTest {
    @Test fun opensWithCameraPermissionDenied() {
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().use {
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(it.get().isFinishing)
            assertFalse(it.get().permitted)
        }
    }

    @Test fun rendersBothLooksAndPreservesCameraMetadataAfterRotation() {
        val root = RuntimeEnvironment.getApplication().cacheDir
        val input = File(root, "source.jpg")
        val bitmap = Bitmap.createBitmap(640,480,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xff456790.toInt())
        input.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,95,it)) }
        bitmap.recycle()
        ExifInterface(input).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, "6")
            setAttribute(ExifInterface.TAG_MODEL, "test camera")
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:12:24 04:05:06")
            saveAttributes()
        }
        val inputBytes = input.readBytes()
        val colors = Look.entries.map { look ->
            val file = File(root, "${look.name}.jpg")
            Render.develop(Source(input,null), file, Recipe(look,Ratio.PRINT, imported=true))
            val exif = ExifInterface(file)
            assertEquals("test camera", exif.getAttribute(ExifInterface.TAG_MODEL))
            assertEquals("2026:12:24 04:05:06",exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
            assertEquals(1,exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,0))
            val photo = BitmapFactory.decodeFile(file.absolutePath)
            assertEquals(0.8,photo.width.toDouble()/photo.height,0.003)
            val pixel = photo.getPixel(photo.width/2,photo.height/2)
            photo.recycle()
            pixel
        }
        assertNotEquals(colors.first(),colors.last())
        assertArrayEquals(inputBytes,input.readBytes())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RawHostTest : RawContract()
