package dev.koma.camera

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FieldBundleDeviceTest {
    private val c: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = c.contentResolver
    private val raw = TiledFixture.bytes(flash = 1)

    private fun capture(test: (Shot) -> Unit) {
        val recipe = Recipe(Look.SNAP, Ratio.FILM, keepRaw = true)
        val dir = Library.prepare(c, recipe)
        val recordDir = File(c.noBackupFilesDir, "shots/${dir.name}")
        try {
            val input = File(dir, "capture.dng").apply { writeBytes(raw) }
            Library.finish(c, dir, Source(null, input), recipe)
            test(Library.shots(c).single { it.id == dir.name })
        } finally {
            Library.shots(c).singleOrNull { it.id == dir.name }?.let {
                Library.delete(c, it, jpeg = it.hasJpeg, raw = it.raw != null)
            }
            Library.cancel(dir)
            recordDir.deleteRecursively()
        }
    }

    private fun entries(out: ByteArrayOutputStream): Map<String, ByteArray> {
        val all = linkedMapOf<String, ByteArray>()
        ZipInputStream(out.toByteArray().inputStream()).use { input ->
            while (true) {
                val name = input.nextEntry?.name ?: break
                all[name] = input.readBytes()
            }
        }
        return all
    }

    @Test fun originalAndSanitizedResultOrRawAloneAndManifestLast() {
        capture { first ->
            capture { second ->
                val uri = checkNotNull(first.uri)
                // A trailer is included when checking the source but absent from the exported JPEG.
                val trailer = "trailing-private-data".toByteArray()
                val full = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() } + trailer
                checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(full) }
                Library.delete(c, second, jpeg = true, raw = false)
                val retained = Library.shots(c).single { it.id == second.id }
                val out = ByteArrayOutputStream()
                val request = FieldBundle.prepare(c, listOf(first, retained))
                request.write(c, out)
                val zip = entries(out)
                assertEquals(listOf("01/original.dng", "01/result.jpg", "02/original.dng", "manifest.json"),
                    zip.keys.toList())
                assertArrayEquals(raw, zip["01/original.dng"])
                assertArrayEquals(raw, zip["02/original.dng"])
                val result = zip.getValue("01/result.jpg")
                assertNotNull(BitmapFactory.decodeByteArray(result, 0, result.size))
                assertFalse(result.toString(Charsets.ISO_8859_1).contains("Exif\u0000"))
                assertFalse(result.toString(Charsets.ISO_8859_1).contains("trailing-private-data"))
                val text = zip.getValue("manifest.json").toString(Charsets.UTF_8)
                assertFalse(text.contains(first.id) || text.contains("content://"))
                val manifest = JSONObject(text)
                assertEquals(1, manifest.getInt("schema"))
                assertTrue(manifest.getBoolean("complete"))
                val shots = manifest.getJSONArray("shots")
                val a = shots.getJSONObject(0)
                assertTrue(a.getBoolean("fired"))
                assertTrue(a.getBoolean("usedRaw"))
                assertTrue(a.getBoolean("hasJpeg"))
                assertEquals("SNAP", a.getString("look"))
                assertTrue(a.has("compensation") && a.isNull("compensation"))
                assertEquals(RENDERER_REVISION, a.getInt("lastKomaRenderer"))
                @Suppress("DEPRECATION")
                val appVersion = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode
                assertEquals(appVersion, manifest.getLong("exporter"))
                assertFalse(shots.getJSONObject(1).getBoolean("hasJpeg"))
                assertArrayEquals(full, checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            }
        }
    }

    @Test fun rejectsStalePicksAndFailedOutputsWithoutChangingOriginals() {
        capture { shot ->
            val file = checkNotNull(shot.raw)
            val uri = checkNotNull(shot.uri)
            assertFalse(FieldBundle.eligible(listOf(shot, shot)))
            assertFalse(FieldBundle.eligible(emptyList()))
            val batch = (1..33).map { shot.copy(dir = File("test$it")) }
            assertTrue(FieldBundle.eligible(batch.take(32)))
            assertFalse(FieldBundle.eligible(batch))
            val request = FieldBundle.prepare(c, listOf(shot))
            assertTrue(runCatching { request.save(c, uri) }.isFailure)
            val broken = object : OutputStream() {
                override fun write(b: Int) = throw IOException("Insufficient space")
            }
            assertTrue(runCatching { request.write(c, broken) }.isFailure)
            val cancel = ByteArrayOutputStream()
            assertTrue(runCatching { request.write(c, cancel) { throw CancellationException() } }.isFailure)
            assertFalse(entries(cancel).containsKey("manifest.json"))
            val stale = ByteArrayOutputStream()
            var step = 0
            try {
                assertTrue(runCatching {
                    request.write(c, stale) {
                        if (++step == 2) file.writeBytes(raw.copyOf().apply { this[0] = 0 })
                    }
                }.isFailure)
                assertFalse(entries(stale).containsKey("manifest.json"))
            } finally {
                file.writeBytes(raw)
            }
            val deleted = ByteArrayOutputStream()
            Library.delete(c, shot, jpeg = true, raw = false)
            assertTrue(runCatching { request.write(c, deleted) }.isFailure)
            assertFalse(entries(deleted).containsKey("manifest.json"))
            assertArrayEquals(raw, file.readBytes())
        }
    }
}
