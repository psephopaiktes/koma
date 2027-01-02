package dev.koma.camera

import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest as R
import android.hardware.camera2.CaptureResult as T
import android.util.Size
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

internal data class Controls(
    val look: Look = Look.CAMERA,
    val ratio: Ratio = Ratio.SENSOR,
    val crop: Float = 1f,
    val ev: Float = 0f,
    val flash: Flash = Flash.OFF
)

internal fun dngSize(
    sizes: List<Pair<Int, Int>>, preCorrection: Pair<Int, Int>?, pixelArray: Pair<Int, Int>?
): Pair<Int, Int>? = listOfNotNull(preCorrection, pixelArray).firstOrNull { size ->
    val (w, h) = size
    size in sizes && w in 8..16384 && h in 8..16384 && w.toLong() * h <= 100_000_000
}

/** The selected angle and the camera supplying the buffers need not be the same. */
internal data class CameraRoute(
    val target: CameraLens,
    val stream: CameraLens = target,
    val zoom: Float? = null,
    val withRaw: Boolean = false
)

// Allow small HAL rounding but keep the shutter disabled during a zoom transition.
internal fun zoomApplied(requested: Float, applied: Float?) =
    applied != null && abs(applied - requested) <= requested * .02f

/** Match only members of a real logical multi-camera, including public child IDs. */
internal class LogicalZoom(
    private val deviceId: String,
    private val members: Set<String>,
    private val baseMm: Float,
    private val minRatio: Float,
    private val maxRatio: Float
) {
    fun ratioFor(device: String, physical: String?, mm: Float?): Float? {
        if (physical != null && device != deviceId) return null
        if ((physical ?: device) !in members || mm == null || mm <= 0f || baseMm <= 0f) return null
        val ratio = mm / baseMm
        return ratio.takeIf { it.isFinite() && it in minRatio..maxRatio }
    }
}

/** A physical-only ID is usable as an output of its parent, never via openCamera. */
internal class CameraLens(
    val deviceId: String,
    val physicalId: String?,
    val parent: C,
    val info: C
) {
    private val map = requireNotNull(info[C.SCALER_STREAM_CONFIGURATION_MAP])
    private fun Size.area() = width.toLong() * height
    private fun Size.aspect() = width.toFloat() / height
    private val focalLengths = info[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS] ?: floatArrayOf()
    private val physicalSize = info[C.SENSOR_INFO_PHYSICAL_SIZE]
    private val diagonal = physicalSize?.let { hypot(it.width, it.height) } ?: 0f
    // 35 mm equivalent inferred from the diagonal, not a claim about a particular handset.
    private val equivalent = focalLengths.filter { it > 0 && diagonal > 0 }
        .map { 43.2666f * it / diagonal }.filter { it.isFinite() }.minByOrNull { abs(23 - it) }
    val lens = Lens(if (physicalId == null) deviceId else "$deviceId/$physicalId", equivalent?.roundToInt() ?: 23)

    // Prefer a binned, full-angle frame for single-shot capture. Some phones
    // advertise a 200 MP stream that exceeds both the renderer and session budget.
    private fun chooseSize(format: Int, budget: Long): Size? {
        val sizes = map.getOutputSizes(format).orEmpty()
            .filter { it.area() in 1..100_000_000 && it.width <= 16384 && it.height <= 16384 }
        val full = sizes.filter { abs(it.aspect() - activeAspect) < .04f }.ifEmpty { sizes }
        return full.filter { it.area() <= budget }.maxByOrNull { it.area() }
            ?: full.minByOrNull { it.area() }
    }
    private val activeAspect = info[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE]?.let {
        it.width().toFloat() / it.height()
    } ?: 4f / 3
    val jpeg = requireNotNull(chooseSize(ImageFormat.JPEG, 16_500_000))
    val preview: Size = map.getOutputSizes(SurfaceTexture::class.java).orEmpty()
        .sortedByDescending { it.area() }
        .let { sizes ->
            sizes.filter { it.width <= 1920 && it.height <= 1080 }.ifEmpty { sizes }
        }
        .minBy { abs(it.aspect() - jpeg.aspect()) }
    val raw: Size? = runCatching {
        if (C.REQUEST_AVAILABLE_CAPABILITIES_RAW !in
            (info[C.REQUEST_AVAILABLE_CAPABILITIES] ?: intArrayOf())) return@runCatching null
        // DngCreator checks these dimensions in native code. An arbitrary
        // binned RAW_SENSOR size may be advertised but unusable as a DNG.
        val active = info[C.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE]
        val pixel = info[C.SENSOR_INFO_PIXEL_ARRAY_SIZE]
        val candidates = map.getOutputSizes(ImageFormat.RAW_SENSOR).orEmpty()
        val exact = dngSize(
            candidates.map { it.width to it.height },
            active?.let { it.width() to it.height() },
            pixel?.let { it.width to it.height }
        )
        candidates.firstOrNull { (it.width to it.height) == exact }
    }.getOrNull()

    val active = info[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: Rect(0, 0, jpeg.width, jpeg.height)
    private val parentArea = parent[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE] ?: active
    private fun remap(area: Rect, from: Rect, to: Rect): Rect {
        if (from == to) return area
        val result = RectF(area)
        Matrix().apply {
            setRectToRect(RectF(from), RectF(to), Matrix.ScaleToFit.FILL)
            mapRect(result)
        }
        return Rect().also { result.roundOut(it) }
    }
    fun toLogical(area: Rect) = remap(area, active, parentArea)
    fun toPhysical(area: Rect) = remap(area, parentArea, active)

    val orientation = info[C.SENSOR_ORIENTATION] ?: 90
    val keys = parent.availableCaptureRequestKeys.toSet()
    // Broken optional zoom metadata must not hide an otherwise usable lens.
    private val zoom = runCatching {
        if (physicalId != null || equivalent == null || R.CONTROL_ZOOM_RATIO !in keys ||
            C.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA !in
            (parent[C.REQUEST_AVAILABLE_CAPABILITIES] ?: intArrayOf()) ||
            T.CONTROL_ZOOM_RATIO !in parent.availableCaptureResultKeys) return@runCatching null
        parent[C.CONTROL_ZOOM_RATIO_RANGE]?.let {
            LogicalZoom(deviceId, parent.physicalCameraIds, equivalent, it.lower, it.upper)
        }
    }.getOrNull()

    fun jpegRoute(lenses: List<CameraLens>): CameraRoute {
        for (camera in lenses) {
            val ratio = camera.zoom?.ratioFor(deviceId, physicalId, equivalent) ?: continue
            return CameraRoute(this, camera, ratio)
        }
        return CameraRoute(this)
    }

    val physicalKeys = if (physicalId != null) parent.availablePhysicalCameraRequestKeys.orEmpty()
        .toSet() else emptySet()
    val afRegions = (parent[C.CONTROL_MAX_REGIONS_AF] ?: 0) > 0 && R.CONTROL_AF_REGIONS in keys
    val aeRegions = (parent[C.CONTROL_MAX_REGIONS_AE] ?: 0) > 0 && R.CONTROL_AE_REGIONS in keys
    private val af = parent[C.CONTROL_AF_AVAILABLE_MODES] ?: intArrayOf()
    val canFocus = R.CONTROL_AF_MODE_AUTO in af
    val continuous = R.CONTROL_AF_MODE_CONTINUOUS_PICTURE in af
    val canLock = canFocus && parent[C.CONTROL_AE_LOCK_AVAILABLE] == true &&
        R.CONTROL_AE_LOCK in keys && R.CONTROL_AF_TRIGGER in keys
    private val face = parent[C.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES] ?: intArrayOf()
    val detection = when {
        R.STATISTICS_FACE_DETECT_MODE_FULL in face -> R.STATISTICS_FACE_DETECT_MODE_FULL
        R.STATISTICS_FACE_DETECT_MODE_SIMPLE in face -> R.STATISTICS_FACE_DETECT_MODE_SIMPLE
        else -> R.STATISTICS_FACE_DETECT_MODE_OFF
    }
    private val ae = parent[C.CONTROL_AE_AVAILABLE_MODES] ?: intArrayOf()
    val flash = parent[C.FLASH_INFO_AVAILABLE] == true && info[C.FLASH_INFO_AVAILABLE] == true &&
        R.CONTROL_AE_MODE_ON_AUTO_FLASH in ae && R.CONTROL_AE_MODE_ON_ALWAYS_FLASH in ae
    private val range = parent[C.CONTROL_AE_COMPENSATION_RANGE]
    private val step = parent[C.CONTROL_AE_COMPENSATION_STEP]?.toFloat()
        ?.takeIf { it.isFinite() && it > 0 } ?: 0f
    val evMin = (range?.lower ?: 0) * step
    val evMax = (range?.upper ?: 0) * step
    fun evIndex(ev: Float) = if (step > 0) (ev.coerceIn(evMin, evMax) / step).roundToInt() else 0

    companion object {
        fun enumerate(manager: CameraManager): List<CameraLens> {
            val ids = manager.cameraIdList
            val found = mutableListOf<CameraLens>()
            for (id in ids) {
                val camera = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
                if (camera[C.LENS_FACING] != C.LENS_FACING_BACK) continue
                runCatching { CameraLens(id, null, camera, camera) }.getOrNull()?.let(found::add)
                for (child in camera.physicalCameraIds) {
                    if (child in ids) continue
                    runCatching { CameraLens(id, child, camera, manager.getCameraCharacteristics(child)) }
                        .getOrNull()?.let(found::add)
                }
            }
            // Prefer a RAW-capable sensor for each button. Keep its logical parent
            // available for JPEG fallback even if both report the same focal length.
            return found.sortedWith(compareBy<CameraLens> { it.lens.mm }
                .thenBy { it.raw == null }.thenBy { it.physicalId != null }.thenBy { it.zoom == null })
        }
    }
}

/** Coordinates shared by TextureView, metering, and face overlays. */
internal class Framing(lens: CameraLens, controls: Controls, private val display: Int) {
    val rotation = (lens.orientation - display + 360) % 360
    private val active = RectF(lens.active)
    private val toUpright = Matrix().apply {
        setRotate(rotation.toFloat(), active.centerX(), active.centerY())
    }
    private val toSensor = Matrix().also { toUpright.invert(it) }

    private fun RectF.fit(aspect: Float): RectF {
        val w = min(width(), height() * aspect)
        val h = min(height(), width() / aspect)
        return RectF(centerX() - w/2, centerY() - h/2, centerX() + w/2, centerY() + h/2)
    }
    private fun upright(size: Size) = active.fit(size.width.toFloat() / size.height)
        .also { toUpright.mapRect(it) }

    private val preview = upright(lens.preview)
    private val visible = upright(lens.jpeg).run {
        val horizontal = width() > height()
        val margin = (1f - 1f / controls.crop.coerceAtLeast(1f)) / 2
        inset(width() * margin, height() * margin)
        val base = if (controls.look == Look.SNAP) fit(Ratio.FILM.aspect(horizontal)) else this
        base.fit(controls.ratio.aspect(horizontal))
    }

    // TextureView applies sensor orientation and stretches the buffer to the view by
    // default. Undo the stretch, rotate by display rotation and fit just the saved frame.
    fun transform(width: Int, height: Int): Matrix {
        val scale = min(width / visible.width(), height / visible.height())
        val swap = display % 180 != 0
        val cx = width / 2f
        val cy = height / 2f
        return Matrix().apply {
            setRotate(-display.toFloat(), cx, cy)
            postScale(
                preview.width() * scale / (if (swap) height else width),
                preview.height() * scale / (if (swap) width else height),
                cx, cy
            )
        }
    }

    fun metering(x: Float, y: Float): Rect {
        val p = floatArrayOf(visible.left + x * visible.width(), visible.top + y * visible.height())
        toSensor.mapPoints(p)
        val r = (min(visible.width(), visible.height()) * 0.075f).roundToInt().coerceAtLeast(1)
        return Rect(p[0].roundToInt() - r, p[1].roundToInt() - r,
            p[0].roundToInt() + r, p[1].roundToInt() + r).apply {
            if (!intersect(active.left.toInt(), active.top.toInt(), active.right.toInt(), active.bottom.toInt())) {
                set(active.left.toInt(), active.top.toInt(), active.right.toInt(), active.bottom.toInt())
            }
        }
    }

    fun location(face: Rect): Pair<Float, Float>? {
        val p = floatArrayOf(face.exactCenterX(), face.exactCenterY())
        toUpright.mapPoints(p)
        if (!visible.contains(p[0], p[1])) return null
        return (p[0] - visible.left) / visible.width() to (p[1] - visible.top) / visible.height()
    }
}
