package dev.koma.camera

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** One request, held only in memory while the system picker is open. */
internal class FieldBundle private constructor(private val entries: List<Entry>) {
    private class Entry(val shot: Shot, val raw: ByteArray, val jpeg: ByteArray?)

    companion object {
        const val MAX_SHOTS = 32
        // Preserve the former worst-case input size (four DNG/JPEG pairs,
        // each file up to 256 MiB), independently of the capture queue.
        private const val MAX_BYTES = 2L * 1024 * 1024 * 1024

        fun eligible(shots: List<Shot>) = shots.size in 1..MAX_SHOTS &&
            shots.distinctBy { it.id }.size == shots.size &&
            shots.all {
                it.record.phase == SavePhase.DONE && it.record.recipe.keepRaw && it.rawBytes in 1..MAX_INPUT
            } && shots.sumOf { it.rawBytes } <= MAX_BYTES

        /** Take the byte snapshot on the I/O dispatcher before choosing a destination.
         * Retain only digests. A previously absent JPEG never joins an export after restore. */
        fun prepare(c: Context, shots: List<Shot>, checkActive: () -> Unit = {}): FieldBundle {
            require(eligible(shots))
            var remaining = MAX_BYTES - shots.sumOf { it.rawBytes }
            return FieldBundle(shots.map { shot ->
                checkActive()
                val raw = rawDigest(c, shot, checkActive)
                // Count the actual, unsanitized JPEG stream during the existing
                // digest pass. Reject oversized selections before creating a ZIP.
                val jpeg = if (shot.hasJpeg) checkNotNull(Library.editDigest(c, shot) { bytes ->
                    checkActive()
                    remaining -= bytes
                    require(remaining >= 0) { "DNGとJPEGの合計が2 GiBを超えています。枚数を減らしてください" }
                }) else null
                Entry(shot, raw, jpeg)
            })
        }

        private fun rawDigest(c: Context, shot: Shot, checkActive: () -> Unit): ByteArray {
            val raw = Library.bundleOriginal(c, shot)
            return raw.inputStream().use { source ->
                val input = HashedInput(source, checkActive)
                input.finish(shot.rawBytes)
            }
        }
    }

    /** Hash input bytes before removing EXIF and any bytes following JPEG's EOI. */
    private class HashedInput(private val source: InputStream, private val checkActive: () -> Unit) : InputStream() {
        private val digest = MessageDigest.getInstance("SHA-256")
        private var count = 0L
        private val one = ByteArray(1)

        override fun read(): Int = if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 255

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            checkActive()
            val n = source.read(buffer, offset, length)
            if (n == -1) return -1
            count += n
            check(n > 0 && count <= MAX_INPUT)
            digest.update(buffer, offset, n)
            return n
        }

        fun finish(expected: Long? = null): ByteArray {
            val buffer = ByteArray(64 * 1024)
            while (read(buffer) != -1) { /* Include the entire original, even a trailer. */ }
            check(count > 0 && (expected == null || count == expected))
            return digest.digest()
        }
    }

    fun save(c: Context, destination: Uri, checkActive: () -> Unit = {}) {
        val authority = destination.authority?.substringAfterLast('@')
        require(destination.scheme == "content" && !authority.isNullOrEmpty() &&
            authority != "${c.packageName}.files" && authority != MediaStore.AUTHORITY &&
            authority != "com.android.providers.media.documents")
        checkActive()
        checkNotNull(c.contentResolver.openOutputStream(destination, "wt")).use {
            write(c, it, checkActive)
        }
    }

    /** Only a closed ZIP with the last manifest can represent a completed field check.
     * No staging copy of the DNG or JPEG is retained on the device. */
    internal fun write(c: Context, output: OutputStream, checkActive: () -> Unit = {}) {
        ZipOutputStream(output.buffered(64 * 1024)).use { zip ->
            zip.setLevel(Deflater.NO_COMPRESSION)
            val shots = JSONArray()
            for ((index, item) in entries.withIndex()) {
                checkActive()
                val shot = item.shot
                val folder = (index + 1).toString().padStart(2, '0')
                val raw = Library.bundleOriginal(c, shot)
                zip.putNextEntry(ZipEntry("$folder/original.dng"))
                raw.inputStream().use { source ->
                    val input = HashedInput(source, checkActive)
                    check(copyBounded(input, zip) == shot.rawBytes)
                    check(input.finish(shot.rawBytes).contentEquals(item.raw))
                }
                zip.closeEntry()
                if (item.jpeg != null) {
                    checkActive()
                    check(Library.visible(c, shot))
                    zip.putNextEntry(ZipEntry("$folder/result.jpg"))
                    checkNotNull(c.contentResolver.openInputStream(checkNotNull(shot.uri))).use { source ->
                        val input = HashedInput(source, checkActive)
                        writePrivateJpeg(input, zip)
                        check(input.finish().contentEquals(item.jpeg))
                    }
                    zip.closeEntry()
                }
                shots.put(metadata(item, folder))
            }
            // Check the first entry again after later entries, without blocking the camera.
            for (item in entries) {
                checkActive()
                check(rawDigest(c, item.shot, checkActive).contentEquals(item.raw))
                if (item.jpeg != null) check(item.jpeg.contentEquals(Library.editDigest(c, item.shot) { checkActive() }))
            }
            checkActive()
            @Suppress("DEPRECATION")
            val version = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode
            val manifest = JSONObject().put("schema", 1).put("exporter", version)
                .put("complete", true).put("shots", shots)
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }

    private fun metadata(item: Entry, folder: String): JSONObject {
        val record = item.shot.record
        val recipe = record.recipe
        val light = recipe.light
        return JSONObject().apply {
            put("folder", folder)
            put("hasJpeg", item.jpeg != null)
            put("lastKomaRenderer", record.rendererRevision ?: JSONObject.NULL)
            put("usedRaw", record.usedRaw)
            put("imported", recipe.imported)
            put("look", recipe.look.name)
            put("ratio", recipe.ratio.name)
            put("crop", recipe.crop.toDouble())
            put("ev", recipe.ev.toDouble())
            put("editEv", recipe.editEv.toDouble())
            put("aperture", light?.aperture ?: JSONObject.NULL)
            put("seconds", light?.seconds ?: JSONObject.NULL)
            put("iso", light?.iso ?: JSONObject.NULL)
            put("fired", light?.fired ?: JSONObject.NULL)
            put("compensation", light?.compensation?.toDouble() ?: JSONObject.NULL)
        }
    }
}
