package dev.koma.camera

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.util.Log
import androidx.exifinterface.media.ExifInterface as Exif
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.roundToInt

object Render {
    internal const val JPEG_FALLBACK = "RAWを現像できず、JPEGから仕上げました"

    fun checkDng(file: File) {
        RandomAccessFile(file, "r").use { Dng(it) }
    }

    private class Result(
        val image: Bitmap, val raw: Boolean, val light: ShotLight?,
        val diagnostic: String? = null, val tags: DngExposure? = null
    )

    fun preview(source: Source, recipe: Recipe): Bitmap = render(source, recipe, true).image

    fun develop(source: Source, output: File, recipe: Recipe, exifSource: File? = null): Development {
        val rendered = render(source, recipe, false)
        val bitmap = rendered.image
        val width = bitmap.width
        val height = bitmap.height
        try {
            output.outputStream().buffered(65536).use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it)) { "JPEGに変換できません" }
            }
        } finally {
            bitmap.recycle()
        }
        val original = checkNotNull(exifSource ?: source.jpeg ?: source.dng)
        copyExif(original, output, width, height, recipe, rendered.tags)
        // The archive, not the renderer, determines whether the original is retained.
        val warning = rendered.diagnostic?.let { "$JPEG_FALLBACK（$it）" }
        return Development(rendered.raw, warning, rendered.light)
    }

    private fun render(source: Source, recipe: Recipe, preview: Boolean): Result {
        var diagnostic: String? = null
        if (source.dng != null) {
            try {
                RandomAccessFile(source.dng, "r").use { file ->
                    val dng = Dng(file)
                    val frame = RenderFrame(dng.crop, recipe, true, preview)
                    val tags = dng.exposureTags()
                    val measured = meteredRecipe(recipe, source, tags)
                    val proxy = preview && frame.area.width / 2 >= frame.width &&
                        frame.area.height / 2 >= frame.height
                    val bayer = DngBayer(dng, frame.area, denoise = measured.look == Look.CAMERA && !proxy)
                    val camera = CameraLight.measure(bayer, frame.area, measured, dng.exposure)
                    val film = Film(frame, measured, true, seed(source.dng), dng.exposure, camera)
                    val resize = ResizeRows(frame, proxy, if (proxy) bayer::preview else bayer::read)
                    return Result(draw(frame, dng.orientation, film, resize::row), true, measured.light, tags = tags)
                }
            } catch (e: Exception) {
                // No file paths, capture metadata or exception messages in diagnostics.
                val site = e.stackTrace.firstOrNull { it.className.startsWith("dev.koma.camera.") }
                val stage = when (site?.fileName) {
                    "DngColor.kt" -> "色変換"
                    "Dng.kt", "DngRaster.kt" -> "DNG読込"
                    "DngPacked.kt" -> "RAW展開"
                    "DngLossless.kt" -> "可逆圧縮の復号"
                    "DngBayer.kt" -> "デモザイク"
                    "Film.kt" -> "階調処理"
                    else -> "現像"
                }
                diagnostic = "$stage・${site?.lineNumber ?: 0}"
                Log.w("KOMA", "RAW: ${e.javaClass.simpleName} at $site")
                if (source.jpeg == null) throw IllegalArgumentException(
                    "このDNGは現像できません。対応するJPEGを選んでください", e
                )
            }
        }
        val file = requireNotNull(source.jpeg) { "元の写真がありません" }
        require(file.length() in 1..MAX_INPUT) { "写真のサイズが対応範囲外です" }
        // ImageDecoder applies all EXIF orientations (including HEIF transforms).
        // Specify SDR sRGB explicitly. Re-encoding the new bitmap drops gain maps and XMP.
        lateinit var frame: RenderFrame
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            checkImageSize(w, h)
            frame = RenderFrame(Area(0, 0, w, h), recipe, false, preview)
            val targetW = maxOf(frame.width, (w * frame.sampleScale).roundToInt())
            val targetH = maxOf(frame.height, (h * frame.sampleScale).roundToInt())
            val left = (targetW - frame.width) / 2
            val top = (targetH - frame.height) / 2
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setTargetSize(targetW, targetH)
            decoder.crop = Rect(left, top, left + frame.width, top + frame.height)
        }
        try {
            check(bitmap.width == frame.width && bitmap.height == frame.height) { "写真の向きを確認できません" }
            val measured = meteredRecipe(recipe, source, null)
            val film = Film(frame, measured, false, seed(file))
            val pixels = IntArray(frame.width)
            val result = draw(frame, 1, film) { y, line ->
                bitmap.getPixels(pixels, 0, frame.width, 0, y, frame.width, 1)
                var p = 0
                for (argb in pixels) {
                    line[p++] = decodeSrgb[argb ushr 16 and 255]
                    line[p++] = decodeSrgb[argb ushr 8 and 255]
                    line[p++] = decodeSrgb[argb and 255]
                }
            }
            // A vendor JPEG can carry a different ISO than the RAW sensor.
            // Its tone compensation is local to this rendering. Do not let it
            // replace the capture readings used by a later RAW edit.
            return Result(result, false, recipe.light, diagnostic)
        } finally {
            bitmap.recycle()
        }
    }

    // Camera2 reports sensor ISO, which may differ from the companion JPEG's ISO.
    // Older captures and imported DNGs can carry metadata in IFD0 or in ExifIFD.
    private fun meteredRecipe(recipe: Recipe, source: Source, tags: DngExposure?): Recipe {
        // Preserve the resolved still readings for later edits and field checks.
        // Camera uses only the actual compensation, even if EXIF supplied other fields.
        if (tags == null && (recipe.imported || recipe.look != Look.SNAP)) return recipe
        val shot = recipe.light
        if (shot?.fired != null && shot.iso != null && shot.seconds != null && shot.aperture != null &&
            tags != null) return recipe
        fun read(file: File?): Exif? = file?.let { runCatching { Exif(it) }.getOrNull() }
        return runCatching {
            val raw = tags != null
            val dng by lazy { if (raw) read(source.dng) else null }
            val jpeg by lazy { read(source.jpeg) }
            fun Exif.number(tag: String) = getAttributeDouble(tag, 0.0).takeIf { it.isFinite() && it > 0 }
            fun Exif.flash() = getAttributeInt(Exif.TAG_FLASH, -1).takeIf { it in 0..127 }
            val fired = shot?.fired ?: (tags?.flash ?: dng?.flash() ?: jpeg?.flash())?.let { it and 1 != 0 }
            val isoTag = Exif.TAG_PHOTOGRAPHIC_SENSITIVITY
            fun readNumber(value: Double?, tag: String) = value ?: dng?.number(tag) ?: jpeg?.number(tag)
            val light = ShotLight(
                readNumber(shot?.aperture ?: tags?.aperture, Exif.TAG_F_NUMBER),
                readNumber(shot?.seconds ?: tags?.seconds, Exif.TAG_EXPOSURE_TIME),
                if (raw) shot?.iso ?: tags?.iso ?: dng?.number(isoTag)?.toInt() ?: jpeg?.number(isoTag)?.toInt()
                else jpeg?.number(isoTag)?.toInt() ?: shot?.iso,
                fired, shot?.compensation
            )
            recipe.copy(light = light)
        }.getOrDefault(recipe)
    }

    private fun seed(file: File): Int = RandomAccessFile(file, "r").use {
        var value = it.length().toInt()
        it.seek(it.length() / 2)
        repeat(minOf(512L, it.length() - it.filePointer).toInt()) { _ ->
            value = value * 31 + it.readUnsignedByte()
        }
        value
    }

    private fun draw(
        frame: RenderFrame, orientation: Int, film: Film, read: (Int, FloatArray) -> Unit
    ): Bitmap {
        val writer = Upright(frame.width, frame.height, orientation)
        val output = Bitmap.createBitmap(writer.width, writer.height, Bitmap.Config.ARGB_8888)
        try {
            film.process(read) { y, row ->
                writer.accept(y, row) { pixels, x, top, w, h ->
                    output.setPixels(pixels, 0, w, x, top, w, h)
                }
            }
            return output
        } catch (t: Throwable) {
            output.recycle()
            throw t
        }
    }

    private val captureTags = listOf(
        Exif.TAG_MAKE, Exif.TAG_MODEL, Exif.TAG_LENS_MAKE, Exif.TAG_LENS_MODEL, Exif.TAG_LENS_SPECIFICATION,
        Exif.TAG_FOCAL_LENGTH, Exif.TAG_F_NUMBER, Exif.TAG_PHOTOGRAPHIC_SENSITIVITY, Exif.TAG_ISO_SPEED,
        Exif.TAG_EXPOSURE_TIME, Exif.TAG_EXPOSURE_BIAS_VALUE, Exif.TAG_EXPOSURE_MODE, Exif.TAG_EXPOSURE_PROGRAM,
        Exif.TAG_FLASH, Exif.TAG_WHITE_BALANCE, Exif.TAG_METERING_MODE, Exif.TAG_LIGHT_SOURCE,
        Exif.TAG_DATETIME, Exif.TAG_SUBSEC_TIME, Exif.TAG_OFFSET_TIME,
        Exif.TAG_DATETIME_ORIGINAL, Exif.TAG_SUBSEC_TIME_ORIGINAL, Exif.TAG_OFFSET_TIME_ORIGINAL,
        Exif.TAG_DATETIME_DIGITIZED, Exif.TAG_SUBSEC_TIME_DIGITIZED, Exif.TAG_OFFSET_TIME_DIGITIZED,
        Exif.TAG_ARTIST, Exif.TAG_COPYRIGHT
    )
    private val locationTags = listOf(
        Exif.TAG_GPS_LATITUDE, Exif.TAG_GPS_LATITUDE_REF, Exif.TAG_GPS_LONGITUDE, Exif.TAG_GPS_LONGITUDE_REF,
        Exif.TAG_GPS_ALTITUDE, Exif.TAG_GPS_ALTITUDE_REF, Exif.TAG_GPS_DATESTAMP, Exif.TAG_GPS_TIMESTAMP,
        Exif.TAG_GPS_IMG_DIRECTION, Exif.TAG_GPS_IMG_DIRECTION_REF, Exif.TAG_GPS_H_POSITIONING_ERROR
    )

    private fun copyExif(
        file: File, output: File, width: Int, height: Int, recipe: Recipe, tags: DngExposure?
    ) {
        val source = Exif(file)
        val target = Exif(output)
        fun copy(tag: String) {
            source.getAttribute(tag)?.takeIf { it.length in 1..1024 }?.let { target.setAttribute(tag, it) }
        }
        captureTags.forEach(::copy)
        if (recipe.imported && source.latLong != null) locationTags.forEach(::copy)
        // Do not assign a fictitious equivalent focal length to a cropped result.
        val keepEquivalent = recipe.crop == 1f && recipe.look == Look.CAMERA
        if (keepEquivalent) copy(Exif.TAG_FOCAL_LENGTH_IN_35MM_FILM)
        if (tags != null) {
            fun fill(name: String, value: Any?) {
                if (value != null && target.getAttribute(name) == null) target.setAttribute(name, value.toString())
            }
            fill(Exif.TAG_DATETIME_ORIGINAL, tags.taken)
            fill(Exif.TAG_PHOTOGRAPHIC_SENSITIVITY, tags.iso)
            fill(Exif.TAG_EXPOSURE_TIME, tags.seconds)
            fill(Exif.TAG_F_NUMBER, tags.aperture)
            fill(Exif.TAG_FLASH, tags.flash)
            fill(Exif.TAG_FOCAL_LENGTH, tags.focalLength)
            if (keepEquivalent) fill(Exif.TAG_FOCAL_LENGTH_IN_35MM_FILM, tags.equivalent)
        }
        target.setAttribute(Exif.TAG_SOFTWARE, "KOMA")
        target.setAttribute(Exif.TAG_ORIENTATION, Exif.ORIENTATION_NORMAL.toString())
        target.setAttribute(Exif.TAG_IMAGE_WIDTH, width.toString())
        target.setAttribute(Exif.TAG_IMAGE_LENGTH, height.toString())
        target.setAttribute(Exif.TAG_PIXEL_X_DIMENSION, width.toString())
        target.setAttribute(Exif.TAG_PIXEL_Y_DIMENSION, height.toString())
        target.setAttribute(Exif.TAG_COLOR_SPACE, "1")
        target.saveAttributes()
    }
}

/** Rotate a band directly into the final bitmap without holding two full-size RAW renders. */
internal class Upright(private val w: Int, private val h: Int, orientation: Int) {
    private val swap = orientation >= 5
    private val mirrorX = orientation in intArrayOf(2, 3, 7, 8)
    private val mirrorY = orientation in intArrayOf(3, 4, 6, 7)
    val width = if (swap) h else w
    val height = if (swap) w else h
    private val band = 32
    private val strip = IntArray(w * band)

    inline fun accept(y: Int, pixels: IntArray, write: (IntArray, Int, Int, Int, Int) -> Unit) {
        val start = y / band * band
        val count = minOf(band, h - start)
        val row = if (mirrorY) count - 1 - (y - start) else y - start
        if (!mirrorX && !swap) {
            pixels.copyInto(strip, row * w)
        } else {
            for (x in 0 until w) {
                val col = if (mirrorX) w - 1 - x else x
                strip[if (swap) col * count + row else row * w + col] = pixels[x]
            }
        }
        if (y + 1 == start + count) {
            val target = if (mirrorY) h - start - count else start
            if (swap) write(strip, target, 0, count, w)
            else write(strip, 0, target, w, count)
        }
    }
}
