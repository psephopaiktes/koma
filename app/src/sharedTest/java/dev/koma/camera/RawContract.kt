package dev.koma.camera

import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface as Exif
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

internal object BayerFixture {
    // A DngCreator-style 16-bit Bayer strip. JPEG previews cannot
    // substitute for the mosaic: the only image in this fixture is the raw strip.
    fun bytes(badOptionalProfile: Boolean = false): ByteArray {
        val pixelStart = 2048
        val bytes = ByteArray(pixelStart + 64 * 48 * 2)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0x4949).putShort(42).putInt(8)
        var payload = 512
        var count = 0
        b.position(10)
        fun tag(id: Int, type: Int, vararg values: Int) {
            val length = when (type) { 1, 2 -> 1; 3 -> 2; else -> 4 } * values.size
            b.putShort(id.toShort()).putShort(type.toShort())
                .putInt(if (type == 5 || type == 10) values.size / 2 else values.size)
            val end = b.position() + 4
            if (length > 4) {
                b.putInt(payload)
                b.position(payload)
                payload += (length + 3) and -4
            }
            for (v in values) when (type) {
                1, 2 -> b.put(v.toByte())
                3 -> b.putShort(v.toShort())
                else -> b.putInt(v)
            }
            b.position(end)
            count++
        }
        fun text(id: Int, value: String) = tag(id, 2, *IntArray(value.length + 1) {
            value.getOrNull(it)?.code ?: 0
        })
        tag(254, 4, 0)
        tag(256, 4, 64)
        tag(257, 4, 48)
        tag(258, 3, 16)
        tag(259, 3, 1)
        tag(262, 3, 32803)
        text(271, "KOMA test")
        text(272, "DNG fixture")
        tag(273, 4, pixelStart)
        tag(274, 3, 6)
        tag(277, 3, 1)
        tag(278, 4, 48)
        tag(279, 4, 64 * 48 * 2)
        tag(33421, 3, 2, 2)
        tag(33422, 1, 0, 1, 1, 2)
        tag(34665, 4, 1024)
        tag(50706, 1, 1, 4, 0, 0)
        tag(50707, 1, 1, 1, 0, 0)
        text(50708, "KOMA synthetic DNG")
        tag(50713, 3, 2, 2)
        tag(50714, 5, 64,1, 64,1, 64,1, 64,1)
        tag(50717, 4, 4095)
        tag(50719, 4, 0, 0)
        tag(50720, 4, 64, 48)
        tag(50721, 10, 1,1, 0,1, 0,1, 0,1, 1,1, 0,1, 0,1, 0,1, 1,1)
        if (badOptionalProfile) tag(50723, 10, *IntArray(18) { it % 2 }) // Singular calibration
        tag(50728, 5, 1,1, 1,1, 1,1)
        tag(50778, 3, 21)
        tag(50829, 4, 0, 0, 48, 64)
        if (badOptionalProfile) tag(50964, 10, *IntArray(18)) // Undefined 0/0 rationals
        b.putShort(8, count.toShort())
        b.position(1026)
        count = 0
        tag(33434, 5, 1, 400)
        tag(34855, 3, 200)
        text(36867, "2026:07:03 19:15:07")
        tag(37386, 5, 722, 100)
        b.putShort(1024, count.toShort())
        b.position(pixelStart)
        repeat(48) {
            for (x in 0 until 64) b.putShort(if (x < 32) 240 else 3000)
        }
        return bytes
    }
}

abstract class RawContract {
    @Test fun snapHonorsActualFlashAndMeteringAcrossPreviewAndFinalRaw() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "snap").toFile()
        try {
            val dng = File(dir, "capture.dng")
            val out = File(dir, "result.jpg")
            val source = Source(null, dng)
            val snap = Recipe(Look.SNAP, Ratio.SQUARE)
            val measurement = ShotLight(1.67, 0.01, 388, false, 0f)
            fun green(bitmap: android.graphics.Bitmap): Double {
                var sum = 0L
                for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                    sum += (bitmap.getPixel(x, y) ushr 8) and 255
                }
                val mean = sum.toDouble() / (bitmap.width * bitmap.height)
                bitmap.recycle()
                return mean
            }
            fun render(recipe: Recipe, flag: Int): Double {
                val before = TiledFixture.bytes(flash = flag)
                dng.writeBytes(before)
                val sample = green(Render.preview(source, recipe))
                assertTrue(Render.develop(source, out, recipe).usedRaw)
                val saved = green(checkNotNull(BitmapFactory.decodeFile(out.path)))
                assertEquals(sample, saved, 6.0)
                assertEquals(flag, Exif(out).getAttributeInt(Exif.TAG_FLASH, -1))
                assertArrayEquals(before, dng.readBytes())
                return saved
            }
            // EXIF bit 0 is the flash return, regardless of the requested mode bits.
            val daylight = render(snap.copy(imported = true), 24)
            val flash = render(snap.copy(imported = true), 25)
            assertTrue(flash > daylight + 10)
            val dark = render(snap.copy(light = measurement), 24)
            assertTrue(daylight > dark + 10)
            assertEquals(dark, render(snap.copy(light = measurement, keepRaw = true), 24), 0.0)
            assertEquals(flash, render(snap.copy(light = measurement.copy(fired = true)), 25), 0.0)
            val camera = snap.copy(look = Look.CAMERA)
            assertEquals(render(camera, 24), render(camera.copy(light = measurement), 24), 0.0)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun tiledLosslessBayerDevelopsWithoutUsingTheCaptureJpeg() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "tiled").toFile()
        try {
            val bytes = TiledFixture.bytes()
            val dng = File(dir, "capture.dng").apply { writeBytes(bytes) }
            val expected = File(dir, "uncompressed.dng").apply { writeBytes(BayerFixture.bytes()) }
            val file = File(dir, "developed.jpg")
            Render.checkDng(dng)
            java.io.RandomAccessFile(dng, "r").use { a ->
                java.io.RandomAccessFile(expected, "r").use { b ->
                    val actual = Dng(a)
                    val reference = Dng(b)
                    for (y in (0 until 48) + listOf(31, 47, 1, 0, 32, 15)) {
                        // Cross a column boundary and exercise non-sequential re-seeks.
                        val left = y % 8
                        val line = actual.line(y, left, ByteArray((64 - left) * 2))
                        val ref = reference.line(y, left, ByteArray((64 - left) * 2))
                        while (ref.hasRemaining()) assertEquals(ref.short, line.short)
                    }
                }
            }
            for (look in Look.entries) {
                val results = listOf(false, true).map { retain ->
                    val recipe = Recipe(look, Ratio.SENSOR, keepRaw = retain)
                    val result = Render.develop(Source(null, dng), file, recipe)
                    assertTrue(result.usedRaw)
                    assertNull(result.warning)
                    val details = Exif(file)
                    assertEquals("DNG fixture", details.getAttribute(Exif.TAG_MODEL))
                    assertEquals("2026:07:03 19:15:07", details.getAttribute(Exif.TAG_DATETIME_ORIGINAL))
                    assertEquals(200, details.getAttributeInt(Exif.TAG_PHOTOGRAPHIC_SENSITIVITY, 0))
                    assertEquals(0.0025, details.getAttributeDouble(Exif.TAG_EXPOSURE_TIME, 0.0), 0.00001)
                    assertEquals(1.8, details.getAttributeDouble(Exif.TAG_F_NUMBER, 0.0), 0.00001)
                    assertEquals(7.22, details.getAttributeDouble(Exif.TAG_FOCAL_LENGTH, 0.0), 0.00001)
                    assertEquals(if (look == Look.CAMERA) 24 else 0,
                        details.getAttributeInt(Exif.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0))
                    checkNotNull(BitmapFactory.decodeFile(file.path))
                }
                assertTrue(results[0].sameAs(results[1]))
                results.forEach { it.recycle() }
            }
            assertArrayEquals(bytes, dng.readBytes())
            dng.writeBytes(bytes.copyOf(bytes.size - 1))
            assertThrows(IllegalArgumentException::class.java) { Render.checkDng(dng) }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun retentionCannotChangeRawDevelopmentInEitherLook() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "retention").toFile()
        try {
            val original = BayerFixture.bytes(badOptionalProfile = true)
            val file = File(dir, "capture.dng").apply { writeBytes(original) }
            val jpeg = File(dir, "capture.jpg")
            // A completely different image would be produced if either path used the JPEG.
            val blank = android.graphics.Bitmap.createBitmap(64, 48, android.graphics.Bitmap.Config.ARGB_8888)
            jpeg.outputStream().use { assertTrue(blank.compress(android.graphics.Bitmap.CompressFormat.JPEG, 96, it)) }
            blank.recycle()
            for (look in Look.entries) {
                val rendered = listOf(false, true).map { retain ->
                    val output = File(dir, "out-$retain.jpg")
                    val result = Render.develop(Source(jpeg, file), output,
                        Recipe(look, Ratio.FILM, keepRaw = retain))
                    assertTrue(result.warning, result.usedRaw)
                    assertNull(result.warning)
                    checkNotNull(BitmapFactory.decodeFile(output.path))
                }
                assertTrue("Retention changed the $look pixels", rendered[0].sameAs(rendered[1]))
                rendered.forEach { it.recycle() }
                assertArrayEquals(original, file.readBytes())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun onlyRawPixelsAreDevelopedUprightAndMissingRawFallsBack() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "render").toFile()
        try {
            val file = File(dir, "capture.dng")
            val bytes = BayerFixture.bytes()
            file.writeBytes(bytes)
            val output = File(dir, "developed.jpg")
            val recipe = Recipe(Look.CAMERA, Ratio.SENSOR, imported = true)
            val result = Render.develop(Source(null, file), output, recipe)
            assertTrue(result.usedRaw)
            assertNull(result.warning)
            assertArrayEquals(bytes, file.readBytes())
            val bitmap = checkNotNull(BitmapFactory.decodeFile(output.path))
            assertEquals(48, bitmap.width)
            assertEquals(64, bitmap.height)
            assertTrue((bitmap.getPixel(20, 56) and 255) - (bitmap.getPixel(20, 8) and 255) > 75)
            bitmap.recycle()
            val exif = Exif(output)
            assertEquals(1, exif.getAttributeInt(Exif.TAG_ORIENTATION, 0))
            assertEquals("DNG fixture", exif.getAttribute(Exif.TAG_MODEL))
            assertEquals("2026:07:03 19:15:07", exif.getAttribute(Exif.TAG_DATETIME_ORIGINAL))
            assertEquals(200, exif.getAttributeInt(Exif.TAG_PHOTOGRAPHIC_SENSITIVITY, 0))
            assertEquals(0.0025, exif.getAttributeDouble(Exif.TAG_EXPOSURE_TIME, 0.0), 0.00001)
            assertEquals(7.22, exif.getAttributeDouble(Exif.TAG_FOCAL_LENGTH, 0.0), 0.00001)

            val withJpeg = recipe.copy(imported = false, keepRaw = true)
            val optional = BayerFixture.bytes(badOptionalProfile = true)
            file.writeBytes(optional)
            val raw = Render.develop(Source(output, file), File(dir, "raw.jpg"), withJpeg)
            assertTrue(raw.usedRaw)
            assertNull(raw.warning)
            assertArrayEquals(optional, file.readBytes())

            val broken = File(dir, "truncated.dng").apply { writeBytes(bytes.copyOf(2050)) }
            val fallback = Render.develop(Source(output, broken), File(dir, "fallback.jpg"), withJpeg)
            assertFalse(fallback.usedRaw)
            val captured = ShotLight(1.67, .01, 641, false, -.3f)
            val snapFallback = Render.develop(Source(output, broken), File(dir, "snap-fallback.jpg"),
                withJpeg.copy(look = Look.SNAP, light = captured))
            assertFalse(snapFallback.usedRaw)
            assertEquals(captured, snapFallback.light)
            assertTrue(fallback.warning, fallback.warning?.startsWith("${Render.JPEG_FALLBACK}（DNG読込・") == true)
            assertArrayEquals(bytes.copyOf(2050), broken.readBytes())
            assertThrows(IllegalArgumentException::class.java) {
                Render.develop(Source(null, broken), File(dir, "unsupported.jpg"), recipe)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
