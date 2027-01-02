package dev.koma.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.os.Handler
import android.util.Log
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream

/** A shared flash may be reported by the logical device alone. Never infer firing from the AE mode. */
internal fun flashFired(physical: Int?, logical: Int?, available: Boolean?): Boolean? {
    val states = listOfNotNull(physical, logical)
    return when {
        states.any { it == CaptureResult.FLASH_STATE_FIRED || it == CaptureResult.FLASH_STATE_PARTIAL } -> true
        available == false || states.any { it == CaptureResult.FLASH_STATE_UNAVAILABLE ||
            it == CaptureResult.FLASH_STATE_CHARGING || it == CaptureResult.FLASH_STATE_READY } -> false
        else -> null
    }
}

/**
 * Single shot, serialized on the camera thread. A buffer may arrive before its result,
 * or after a previous shot timed out. Only pair by sensor timestamp, never FIFO.
 */
internal class CameraShot(
    private val worker: Handler,
    private val lens: CameraLens,
    private val dir: File,
    private val rotation: Int,
    private val jpegSurface: Surface,
    private val rawSurface: Surface?,
    private val finished: (Result<Source>) -> Unit
) : CameraCaptureSession.CaptureCallback() {
    private val pending = mutableListOf<Image>()
    private var started: Long? = null
    private var result: TotalCaptureResult? = null
    private var jpegLost = false
    private var rawLost = rawSurface == null
    private var closed = false
    private val timeout = Runnable { finish() }

    init {
        worker.postDelayed(timeout, 9_000L)
    }

    override fun onCaptureStarted(
        session: CameraCaptureSession, request: CaptureRequest, timestamp: Long, frameNumber: Long
    ) {
        started = timestamp
    }

    override fun onCaptureCompleted(
        session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
    ) {
        if (closed) return
        this.result = result
        completeIfReady()
    }

    override fun onCaptureBufferLost(
        session: CameraCaptureSession, request: CaptureRequest, target: Surface, frameNumber: Long
    ) {
        if (target == jpegSurface) jpegLost = true
        if (target == rawSurface) rawLost = true
        completeIfReady()
    }

    override fun onCaptureFailed(
        session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure
    ) {
        if (closed) return
        // A JPEG may still be in transit when only the secondary stream failed.
        worker.removeCallbacks(timeout)
        worker.postDelayed(timeout, if (failure.wasImageCaptured()) 1_000L else 0L)
    }

    override fun onCaptureSequenceAborted(session: CameraCaptureSession, sequenceId: Int) {
        finish()
    }

    fun jpegOnly() {
        rawLost = true
        completeIfReady()
    }

    fun image(image: Image) {
        if (closed || (image.format == ImageFormat.RAW_SENSOR && rawLost)) {
            image.close()
            return
        }
        // With maxImages=2, keep a slot free even if an obsolete frame arrives.
        pending.firstOrNull { it.format == image.format }?.let { previous ->
            if (matches(previous) || previous.timestamp > image.timestamp) {
                image.close()
                return
            }
            pending.remove(previous)
            previous.close()
        }
        pending.add(image)
        completeIfReady()
    }

    private fun metadata(): TotalCaptureResult? {
        val total = result ?: return null
        val id = lens.physicalId ?: return total
        return total.physicalCameraTotalResults[id]
    }

    private fun metering(total: TotalCaptureResult): ShotLight {
        val id = lens.physicalId ?: total[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]
        val sensor = id?.let { total.physicalCameraTotalResults[it] }
        fun <T : Any> measured(key: CaptureResult.Key<T>): T? = sensor?.get(key) ?: total[key]
        fun compensation(result: CaptureResult?, info: CameraCharacteristics): Float? {
            val index = result?.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION) ?: return null
            if (index == 0) return 0f
            val step = info[CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP]?.toFloat() ?: return null
            return (index * step).takeIf { step > 0 && it.isFinite() }
        }
        return ShotLight(
            aperture = measured(CaptureResult.LENS_APERTURE)?.takeIf { it.isFinite() && it > 0 }?.toDouble(),
            seconds = measured(CaptureResult.SENSOR_EXPOSURE_TIME)?.takeIf { it > 0 }?.div(1e9),
            iso = measured(CaptureResult.SENSOR_SENSITIVITY)?.takeIf { it > 0 },
            fired = flashFired(sensor?.get(CaptureResult.FLASH_STATE), total[CaptureResult.FLASH_STATE],
                lens.parent[CameraCharacteristics.FLASH_INFO_AVAILABLE]),
            compensation = compensation(sensor, lens.info) ?: compensation(total, lens.parent)
        )
    }

    private fun matches(image: Image): Boolean =
        image.timestamp == metadata()?.get(CaptureResult.SENSOR_TIMESTAMP) ||
            image.timestamp == result?.get(CaptureResult.SENSOR_TIMESTAMP) || image.timestamp == started

    private fun completeIfReady() {
        if (closed || result == null) return
        if ((jpegLost || pending.any { it.format == ImageFormat.JPEG && matches(it) }) &&
            (rawLost || pending.any { it.format == ImageFormat.RAW_SENSOR && matches(it) })) {
            finish()
        }
    }

    /** On disconnect or timeout, save whichever correctly identified inputs survived. */
    fun finish() {
        if (closed) return
        closed = true
        worker.removeCallbacks(timeout)
        val jpeg = pending.firstOrNull { it.format == ImageFormat.JPEG && matches(it) }
        val raw = pending.firstOrNull { it.format == ImageFormat.RAW_SENSOR && matches(it) }
        if (jpeg != null || raw != null) result?.let { total ->
            try {
                SaveRecord.recordLight(dir, metering(total))
            } catch (_: Exception) {
                Log.w("KOMA", "Capture metering unavailable")
            } catch (_: AssertionError) {
                Log.w("KOMA", "Invalid camera metering data")
            }
        }
        val jpgFile = jpeg?.let { write("capture.jpg") { file -> saveJpeg(file, it) } }
        val rawFile = if (raw != null && metadata() != null) write("capture.dng") { file ->
            try {
                DngCreator(lens.info, requireNotNull(metadata())).use { dng ->
                    dng.setOrientation(orientation())
                    FileOutputStream(file).use { dng.writeImage(it, raw) }
                }
            } catch (e: AssertionError) {
                // Native DngCreator reports some HAL metadata mismatches this way.
                throw java.io.IOException("RAWの撮影情報を読み取れません", e)
            }
        } else null
        if (rawSurface != null && rawFile == null) {
            val reason = when {
                rawLost -> "stream rejected or buffer lost"
                raw == null -> "missing matching sensor buffer"
                metadata() == null -> "missing sensor metadata"
                else -> "DNG write failed"
            }
            Log.w("KOMA", "RAW: $reason")
        }
        pending.forEach { it.close() }
        pending.clear()
        val outcome = if (jpgFile == null && rawFile == null) {
            Result.failure(IllegalStateException("撮影データを取得できませんでした。もう一度撮影してください"))
        } else Result.success(Source(jpgFile, rawFile))
        finished(outcome)
    }

    private fun orientation() = when (rotation) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    private fun saveJpeg(file: File, image: Image) {
        val bytes = image.planes[0].buffer
        FileOutputStream(file).use { out ->
            while (bytes.hasRemaining()) check(out.channel.write(bytes) > 0)
        }
        // Some HALs rotate JPEG pixels instead of setting the requested EXIF tag.
        // Only repair unambiguous quarter-turn errors, never rotate twice.
        if (rotation == 90 || rotation == 270) {
            val exif = ExifInterface(file)
            val w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
            val h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
            if (w != h && w > 0 && h > 0) {
                val rotated = (h > w) != (lens.jpeg.height > lens.jpeg.width)
                val desired = if (rotated) ExifInterface.ORIENTATION_NORMAL else orientation()
                if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) != desired) {
                    exif.setAttribute(ExifInterface.TAG_ORIENTATION, desired.toString())
                    exif.saveAttributes()
                }
            }
        }
    }

    private fun write(name: String, block: (File) -> Unit): File? {
        // Startup recovery must never treat an interrupted write as a complete
        // capture. The final name is visible only after metadata edits and sync.
        val part = File(dir, "$name.part")
        val file = File(dir, name)
        return try {
            block(part)
            check(part.length() in 1..MAX_INPUT)
            // Sync once, after any EXIF rewrite and before publishing the file.
            java.io.RandomAccessFile(part, "rw").use { it.fd.sync() }
            check(part.renameTo(file))
            file
        } catch (_: Exception) {
            part.delete()
            null
        }
    }
}
