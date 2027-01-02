package dev.koma.camera

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.text.format.Formatter
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal const val DNG_MIME = "image/x-adobe-dng"

internal data class Draft(
    val dir: File,
    val source: Source,
    val original: Shot?,
    val format: String,
    val initial: Recipe,
    val jpegDigest: ByteArray? = null
) {
    val canOverwrite get() = original?.uri != null && jpegDigest != null
}

internal fun readDraft(c: Context, uri: Uri?, shot: Shot?, look: Look): Draft {
    require(uri == null || uri.scheme == "content" && !uri.authority.isNullOrBlank() &&
        uri.authority?.substringAfterLast('@') != "${c.packageName}.files") { "この写真は受け取れません" }
    val dir = Library.prepare(c)
    try {
        val jpegDigest = shot?.let { runCatching { Library.editDigest(c, it) }.getOrNull() }
        val file = File(dir, "input")
        val limit = minOf(MAX_INPUT, dir.usableSpace - 96L * 1024 * 1024)
        val input = shot?.raw?.inputStream() ?: c.contentResolver.openInputStream(
            checkNotNull(uri ?: shot?.uri) { "元の写真を選択してください" }
        )
        checkNotNull(input) { "写真を開けません" }.use { src ->
            FileOutputStream(file).use {
                copyBounded(src, it, limit)
                it.fd.sync()
            }
        }
        // Detect the actual bytes, irrespective of the provider's MIME or filename.
        val signature = file.inputStream().use { (it.read() shl 8) or it.read() }
        val raw = signature == 0x4949 || signature == 0x4d4d
        val format = if (raw) {
            try {
                Render.checkDng(file)
            } catch (_: Exception) {
                error("このDNGは現像できません。対応するJPEGを選んでください")
            }
            "DNG"
        } else {
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, info)
            checkImageSize(info.outWidth, info.outHeight)
            when (info.outMimeType) {
                "image/jpeg" -> "JPEG"
                "image/heif", "image/heic" -> "HEIF"
                else -> error("JPEG、HEIF、対応するDNGを選んでください")
            }
        }
        val src = if (raw) Source(null, file) else Source(file, null)
        val recipe = shot?.record?.recipe?.copy(
            keepRaw = false, imported = true, crop = if (raw) shot.record.recipe.crop else 1f,
            editEv = if (raw) shot.record.recipe.editEv else 0f,
            light = if (raw) shot.record.recipe.light else null
        ) ?: Recipe(look, if (look == Look.CAMERA) Ratio.SENSOR else Ratio.FILM, imported = true)
        return Draft(dir, src, shot, format, recipe, jpegDigest)
    } catch (e: Throwable) {
        Library.cancel(dir)
        throw e
    }
}

internal fun shotInformation(c: Context, shot: Shot): String {
    // The published JPEG combines the camera JPEG and TIFF/EP metadata. Some
    // DNGs have no separate ExifIFD so reading only the archived RAW loses ISO, etc.
    val input = shot.uri?.let { runCatching { c.contentResolver.openInputStream(it) }.getOrNull() }
        ?: shot.raw?.inputStream()
    val exif = input?.use { ExifInterface(it) } ?: return ""
    fun attr(tag: String) = exif.getAttribute(tag)?.take(64)
    val fired = shot.record.recipe.light?.fired ?: exif.getAttributeInt(ExifInterface.TAG_FLASH, -1)
        .takeIf { it in 0..127 }?.let { it and 1 != 0 }
    return listOfNotNull(
        attr(ExifInterface.TAG_DATETIME_ORIGINAL),
        attr(ExifInterface.TAG_MODEL),
        attr(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { "ISO $it" },
        attr(ExifInterface.TAG_F_NUMBER)?.let { "F$it" },
        exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 && it.isFinite() }?.let {
            val reciprocal = kotlin.math.round(1.0 / it)
            if (reciprocal in 2.0..1000000.0 && kotlin.math.abs(it * reciprocal - 1) < .005)
                "1/${reciprocal.toInt()} s"
            else "${it.toBigDecimal().round(java.math.MathContext(4)).stripTrailingZeros().toPlainString()} s"
        },
        attr(ExifInterface.TAG_FOCAL_LENGTH)?.let {
            exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
                .takeIf { it > 0 }?.let { mm -> "$mm mm" }
        },
        fired?.let { if (it) "発光あり" else "発光なし" }
    ).joinToString("   ")
}

internal fun rawSize(c: Context, shots: List<Shot>) =
    Formatter.formatShortFileSize(c, shots.sumOf { it.rawBytes })

internal fun exportDng(c: Context, shot: Shot, uri: Uri) {
    require(uri.scheme == "content" && uri.authority?.substringAfterLast('@') != "${c.packageName}.files")
    val raw = checkNotNull(shot.raw)
    raw.inputStream().use { input ->
        checkNotNull(c.contentResolver.openOutputStream(uri, "wt")).use { dest ->
            check(copyBounded(input, dest) == raw.length())
        }
    }
}

internal fun shareIntent(c: Context, shots: List<Shot>, raw: Boolean): Intent {
    require(shots.isNotEmpty())
    val cache = File(c.cacheDir, "export/${UUID.randomUUID()}")
    check(cache.mkdirs()) { "共有用コピーを作成できません" }
    val type = if (raw) DNG_MIME else "image/jpeg"
    val uris = ArrayList<Uri>()
    try {
        for (shot in shots) {
            val target = File(cache, if (raw) shot.rawName else "KOMA_${shot.id}.jpg")
            if (raw) {
                val source = checkNotNull(shot.raw)
                check(cache.usableSpace > source.length() + 16 * 1024 * 1024) { "空き容量が不足しています" }
                source.inputStream().use { input ->
                    target.outputStream().use { dest -> check(copyBounded(input, dest) == source.length()) }
                }
            } else {
                check(Library.visible(c, shot)) { "端末のJPEGを開けません" }
                checkNotNull(c.contentResolver.openInputStream(checkNotNull(shot.uri))).use { input ->
                    target.outputStream().use { writePrivateJpeg(input, it) }
                }
            }
            uris += FileProvider.getUriForFile(c, "${c.packageName}.files", target)
        }
    } catch (e: Throwable) {
        cache.deleteRecursively()
        throw e
    }
    val send = Intent(if (uris.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND)
    send.type = type
    if (uris.size == 1) send.putExtra(Intent.EXTRA_STREAM, uris.first())
    else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    send.clipData = ClipData("KOMA", arrayOf(type), ClipData.Item(uris.first())).apply {
        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
    }
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return Intent.createChooser(send, if (raw) "RAWを共有" else "JPEGを共有")
}
