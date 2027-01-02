package dev.koma.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest as R
import android.hardware.camera2.CaptureResult as T
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.Face
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.TextureView
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

/**
 * UI calls and TextureView mutations are on main. Camera/device state, result metadata
 * and Image ownership are confined to one HandlerThread, including cleanup.
 */
class KomaCamera(
    context: Context,
    private val view: TextureView,
    private val onState: (CameraState) -> Unit
) : TextureView.SurfaceTextureListener {
    private val manager = context.applicationContext.getSystemService(CameraManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("KomaCamera").apply { start() }
    private val worker = Handler(thread.looper)
    private var closed = false
    // Rotation lock affects layout, but a hand-held camera must still save
    // upright photographs. Fall back to the display when flat on a table.
    private var captureDegrees: Int? = null
    private val orientationListener = object : OrientationEventListener(context.applicationContext) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) return
            captureDegrees = (360 - ((orientation + 45) / 90) * 90) % 360
        }
    }
    private class Selection(val id: String?)
    private var selected = Selection(null)
    private var lastRotation = -1

    private var texture: SurfaceTexture? = null
    private var display = 0
    private var controls = Controls()
    private var lenses = emptyList<CameraLens>()
    private val choices get() = lenses.distinctBy { it.lens.mm }
    private var current: Session? = null
    private var state = CameraState()
    private var stopping = false
    private var switching = false
    private var requested = selected
    private val rejectedZoom = mutableSetOf<CameraLens>()
    private var opening = 0

    fun start(lensId: String?) {
        if (closed) return
        if (orientationListener.canDetectOrientation()) orientationListener.enable()
        selected = Selection(lensId)
        view.isOpaque = false
        view.surfaceTextureListener = this
        if (view.isAvailable) view.surfaceTexture?.let { attach(it, selected) }
    }

    private fun rotation() = (view.display?.rotation ?: Surface.ROTATION_0) * 90

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        attach(surface, selected)
    }

    private fun attach(surface: SurfaceTexture, selection: Selection) {
        val degrees = rotation()
        lastRotation = degrees
        worker.post {
            display = degrees
            texture = surface
            requested = selection
            switch()
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        val degrees = rotation()
        lastRotation = degrees
        worker.post {
            display = degrees
            current?.transform()
        }
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        // A 180° turn need not change the view size or restart the Activity.
        if (!closed && lastRotation != rotation()) {
            onSurfaceTextureSizeChanged(surface, view.width, view.height)
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        worker.post {
            if (texture === surface) {
                texture = null
                switch()
            }
        }
        return true
    }

    fun close() {
        if (closed) return
        closed = true
        orientationListener.disable()
        if (view.surfaceTextureListener === this) view.surfaceTextureListener = null
        worker.post {
            stopping = true
            texture = null
            switch()
        }
    }

    fun configure(look: Look, ratio: Ratio, crop: Float, ev: Float, flash: Flash) {
        if (closed) return
        val next = Controls(look, ratio, crop, ev, flash)
        val degrees = rotation()
        worker.post {
            val prev = controls
            val changed = display != degrees
            controls = next
            display = degrees
            current?.run {
                if (prev != next || changed) transform()
                if (shot != null || session == null) return@run
                when {
                    prev.look != look -> resetFocus()
                    lens.evIndex(prev.ev) != lens.evIndex(ev) || prev.flash != flash -> {
                        if (wantLock) {
                            aeLock = false
                            update(state.copy(locked = false))
                            scheduleReset()
                        } else if (manual != null) scheduleReset()
                        repeatPreview()
                    }
                }
            }
        }
    }

    fun focus(x: Float, y: Float, lock: Boolean) {
        if (!closed) worker.post {
            current?.focus(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f), lock)
        }
    }

    fun unlock() {
        if (!closed) worker.post { current?.resetFocus() }
    }

    // The camera never receives the storage preference. Every eligible exposure
    // supplies sensor pixels and a matching JPEG, even for temporary RAW.
    fun capture(dir: File, exposure: Float, done: (Result<Source>) -> Unit) {
        val degrees = captureDegrees ?: rotation()
        val failure = { done(Result.failure(IllegalStateException("カメラの準備ができていません"))) }
        if (closed || !worker.post {
            val active = current
            if (!state.ready || active == null || active.shot != null || switching) {
                main.post { failure() }
            } else active.capture(dir, exposure, degrees, done)
        }) failure()
    }

    private fun update(next: CameraState, force: Boolean = false) {
        if (!force && next == state) return
        state = next
        // An earlier selection may already have a ready notification queued on main.
        val selection = requested
        main.post { if (!closed && selected === selection) onState(next) }
    }

    private fun switch() {
        // Preserve accepted shots through a lens switch, rotation or onStop; the timeout
        // also completes the shot if the view disappears before buffers arrive.
        switching = true
        if (current?.shot != null) return
        switching = false
        if (texture == null) {
            current?.dispose()
            update(CameraState())
            quitWhenIdle()
            return
        }
        if (lenses.isEmpty()) {
            lenses = runCatching { CameraLens.enumerate(manager) }.getOrDefault(emptyList())
        }
        val target = choices.firstOrNull { it.lens.id == requested.id }
            ?: choices.minByOrNull { abs(it.lens.mm - 23) }
        if (target == null) {
            current?.dispose()
            update(CameraState(error = "背面カメラを利用できません。写真を選んで取り込めます"))
            return
        }
        // Select the actual sensor for development, regardless of archival preferences.
        val route = if (target.raw != null) CameraRoute(target, withRaw = true) else jpegRoute(target)
        if (current?.select(route) == true) return
        current?.dispose()
        attempt(route)
    }

    private fun jpegRoute(target: CameraLens) =
        if (target in rejectedZoom) CameraRoute(target) else target.jpegRoute(lenses)

    private fun quitWhenIdle() {
        if (stopping && opening == 0 && current == null) thread.quitSafely()
    }

    private fun attempt(route: CameraRoute, retry: Int = 0) {
        update(CameraState(lenses = choices.map { it.lens }, lens = route.target.lens))
        val next = Session(route, retry)
        current = next
        if (retry > 0) worker.postDelayed({ if (current === next) next.open() }, 350L * retry)
        else next.open()
    }

    private data class Subject(val bounds: Rect, val id: Int)

    private inner class Session(
        private var route: CameraRoute,
        private val retry: Int
    ) {
        val lens = route.stream
        private val surfaceTexture = requireNotNull(texture)
        private var camera: CameraDevice? = null
        var session: CameraCaptureSession? = null
        private var preview: Surface? = null
        private var jpeg: ImageReader? = null
        private var raw: ImageReader? = null
        private var frame = Framing(lens, controls, display)
        private val openTimeout = Runnable { fail() }
        private var zoomRatio = route.zoom
        var shot: CameraShot? = null
        var manual: Rect? = null
        var wantLock = false
        var aeLock = false
        private var epoch = 0
        private val reset = Runnable { resetFocus() }
        private var face: Subject? = null
        private var faceSeen = 0L
        private var checked = 0L
        private var lastTag = -1
        private var precapture: Runnable? = null
        private var waiting = 0

        /** Keep the device, preview and readers when only the requested field of view changes. */
        fun select(next: CameraRoute): Boolean {
            if (surfaceTexture !== texture || next.stream !== lens) return false
            // An existing reader may sit idle at a JPEG-only angle. The reverse
            // transition needs a reader already connected to this same sensor.
            if (next.withRaw && !route.withRaw && raw == null) return false
            if (next == route) {
                transform()
                update(state, force = true)
                return true
            }
            route = next
            zoomRatio = next.zoom ?: 1f
            update(CameraState(lenses = state.lenses, lens = next.target.lens))
            if (session != null) {
                worker.removeCallbacks(openTimeout)
                worker.postDelayed(openTimeout, 2_000L)
            }
            transform()
            // A new request epoch excludes late preview frames from the old angle.
            resetFocus()
            return true
        }

        private fun fail(busy: Boolean = false) {
            if (current !== this) return
            shot?.finish()
            if (current !== this) return
            dispose()
            when {
                busy && retry < 2 -> attempt(route, retry + 1)
                route.withRaw && !busy -> attempt(jpegRoute(route.target))
                zoomRatio != null && !busy -> {
                    rejectedZoom.add(route.target)
                    attempt(CameraRoute(route.target))
                }
                else -> {
                    lenses = lenses.filterNot { it === route.target }
                    if (lenses.isEmpty() || busy) {
                        update(CameraState(error = if (busy) "ほかのアプリがカメラを使用中です"
                            else "カメラを開けません。写真を選んで取り込めます"))
                    } else switch()
                }
            }
        }

        fun dispose() {
            if (current === this) current = null
            worker.removeCallbacks(openTimeout)
            worker.removeCallbacks(reset)
            precapture?.let(worker::removeCallbacks)
            runCatching { session?.close() }
            runCatching { camera?.close() }
            preview?.release()
            jpeg?.close()
            raw?.close()
        }

        @SuppressLint("MissingPermission")
        fun open() {
            opening++
            worker.postDelayed(openTimeout, 7_000L)
            try {
                manager.openCamera(lens.deviceId, object : CameraDevice.StateCallback() {
                    private var pending = true

                    private fun arrived() {
                        if (pending) opening--
                        pending = false
                        quitWhenIdle()
                    }

                    override fun onOpened(device: CameraDevice) {
                        arrived()
                        if (current !== this@Session) return device.close()
                        camera = device
                        try { setup(device) } catch (_: Exception) { fail() }
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        arrived()
                        device.close()
                        fail()
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        arrived()
                        device.close()
                        fail(error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE)
                    }
                }, worker)
            } catch (e: Exception) {
                opening--
                fail(e is CameraAccessException && (e.reason == CameraAccessException.CAMERA_IN_USE ||
                    e.reason == CameraAccessException.MAX_CAMERAS_IN_USE))
            }
        }

        private fun reader(size: Size, format: Int) =
            ImageReader.newInstance(size.width, size.height, format, 2).also {
                it.setOnImageAvailableListener({ source ->
                    val image = runCatching { source.acquireNextImage() }.getOrNull()
                    if (image != null) shot?.image(image) ?: image.close()
                }, worker)
            }

        private fun setup(device: CameraDevice) {
            surfaceTexture.setDefaultBufferSize(lens.preview.width, lens.preview.height)
            preview = Surface(surfaceTexture)
            jpeg = reader(lens.jpeg, ImageFormat.JPEG)
            if (route.withRaw) raw = reader(requireNotNull(lens.raw), ImageFormat.RAW_SENSOR)
            transform()
            val outputs = listOfNotNull(preview, jpeg?.surface, raw?.surface).map {
                OutputConfiguration(it).apply { lens.physicalId?.let { id -> setPhysicalCameraId(id) } }
            }
            device.createCaptureSession(SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR, outputs, { worker.post(it) },
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(value: CameraCaptureSession) {
                        if (current !== this@Session) return value.close()
                        session = value
                        repeatPreview()
                    }
                    override fun onConfigureFailed(value: CameraCaptureSession) {
                        value.close()
                        fail()
                    }
                }
            ))
        }

        fun transform() {
            frame = Framing(lens, controls, display)
            lastTag = -1
            val snapshot = frame
            main.post {
                if (!closed && view.width > 0 && view.height > 0) {
                    view.setTransform(snapshot.transform(view.width, view.height))
                    (view.parent as? PreviewPane)?.invalidate()
                }
            }
        }

        /** Physical streams use physical controls only for explicitly advertised keys. */
        private fun R.Builder.options(
            exposure: Float, flash: Flash,
            afTrigger: Int = R.CONTROL_AF_TRIGGER_IDLE,
            aeTrigger: Int = R.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE
        ) {
            fun <V : Any> put(key: R.Key<V>, value: V) {
                if (key in lens.keys) set(key, value)
                val id = lens.physicalId
                if (id != null && key in lens.physicalKeys) setPhysicalCameraKey(key, value, id)
            }
            put(R.CONTROL_MODE, R.CONTROL_MODE_AUTO)
            // Camera2 defines AF/AE regions and faces in post-zoom coordinates.
            // Use the stream's full active array and apply the ratio exactly once.
            zoomRatio?.let { set(R.CONTROL_ZOOM_RATIO, it) }
            put(R.SCALER_ROTATE_AND_CROP, R.SCALER_ROTATE_AND_CROP_NONE)
            put(R.CONTROL_VIDEO_STABILIZATION_MODE, R.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            put(R.CONTROL_AE_MODE, when (if (lens.flash) flash else Flash.OFF) {
                Flash.OFF -> R.CONTROL_AE_MODE_ON
                Flash.ON -> R.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                Flash.AUTO -> R.CONTROL_AE_MODE_ON_AUTO_FLASH
            })
            put(R.CONTROL_AE_EXPOSURE_COMPENSATION, lens.evIndex(exposure))
            if (lens.canLock) put(R.CONTROL_AE_LOCK, aeLock)
            put(R.CONTROL_AE_PRECAPTURE_TRIGGER, aeTrigger)
            if (lens.canFocus || lens.continuous) {
                val mode = if (lens.continuous && (manual == null || !lens.canFocus))
                    R.CONTROL_AF_MODE_CONTINUOUS_PICTURE else R.CONTROL_AF_MODE_AUTO
                put(R.CONTROL_AF_MODE, mode)
                put(R.CONTROL_AF_TRIGGER, afTrigger)
            }
            put(R.STATISTICS_FACE_DETECT_MODE, lens.detection)
            val target = manual ?: face?.bounds
            if (target != null) {
                val rect = Rect(target)
                if (rect.intersect(lens.active)) {
                    fun area(bounds: Rect) = arrayOf(
                        MeteringRectangle(bounds, MeteringRectangle.METERING_WEIGHT_MAX)
                    )
                    fun meter(key: R.Key<Array<MeteringRectangle>>) {
                        set(key, area(lens.toLogical(rect)))
                        val id = lens.physicalId
                        if (id != null && key in lens.physicalKeys) {
                            setPhysicalCameraKey(key, area(rect), id)
                        }
                    }
                    if (lens.afRegions) meter(R.CONTROL_AF_REGIONS)
                    if (lens.aeRegions) meter(R.CONTROL_AE_REGIONS)
                }
            }
        }

        private fun builder(template: Int): R.Builder {
            val device = requireNotNull(camera)
            val id = lens.physicalId
            return if (id != null && lens.physicalKeys.isNotEmpty()) {
                device.createCaptureRequest(template, setOf(id))
            } else device.createCaptureRequest(template)
        }

        private fun previewRequest(
            afTrigger: Int = R.CONTROL_AF_TRIGGER_IDLE,
            aeTrigger: Int = R.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE
        ) = builder(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(requireNotNull(preview))
            options(controls.ev, controls.flash, afTrigger, aeTrigger)
            setTag(epoch)
        }.build()

        fun repeatPreview(trigger: Boolean = false, cancel: Boolean = false) {
            val active = session ?: return
            if (current !== this || switching) return
            try {
                ++epoch
                if (cancel && lens.canFocus) {
                    active.capture(previewRequest(R.CONTROL_AF_TRIGGER_CANCEL), null, worker)
                }
                if (trigger && lens.canFocus) {
                    active.capture(previewRequest(R.CONTROL_AF_TRIGGER_START), callback, worker)
                }
                active.setRepeatingRequest(previewRequest(), callback, worker)
            } catch (_: Exception) {
                fail()
            }
        }

        fun focus(x: Float, y: Float, lock: Boolean) {
            if (!state.ready || shot != null) return
            val tapped = frame.metering(x, y)
            // Tapping an already tracked subject keeps it in continuous AF.
            if (!lock && manual == null && face?.bounds?.contains(tapped.centerX(), tapped.centerY()) == true) return
            face = null
            manual = tapped
            wantLock = lock && lens.canLock
            aeLock = false
            update(state.copy(locked = false, faceX = null, faceY = null))
            scheduleReset()
            repeatPreview(trigger = true, cancel = true)
        }

        fun scheduleReset() {
            worker.removeCallbacks(reset)
            worker.postDelayed(reset, 4_000L)
        }

        fun resetFocus() {
            if (shot != null) {
                scheduleReset()
                return
            }
            worker.removeCallbacks(reset)
            val cancel = manual != null
            manual = null
            face = null
            wantLock = false
            aeLock = false
            update(state.copy(locked = false, faceX = null, faceY = null))
            repeatPreview(cancel = cancel)
        }

        private val callback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession, request: R, result: TotalCaptureResult
            ) {
                if (current !== this@Session || request.tag != epoch) return
                if (!state.ready) {
                    zoomRatio?.let { if (!zoomApplied(it, result[T.CONTROL_ZOOM_RATIO])) return }
                    worker.removeCallbacks(openTimeout)
                    update(state.copy(ready = true, raw = route.withRaw && raw != null, flash = lens.flash,
                        evMin = lens.evMin, evMax = lens.evMax))
                }
                val physical = lens.physicalId?.let { result.physicalCameraTotalResults[it] }
                val ae = physical?.get(T.CONTROL_AE_STATE) ?: result[T.CONTROL_AE_STATE]
                val af = physical?.get(T.CONTROL_AF_STATE) ?: result[T.CONTROL_AF_STATE]
                val idle = ae == T.CONTROL_AE_STATE_CONVERGED || ae == T.CONTROL_AE_STATE_FLASH_REQUIRED
                val now = SystemClock.elapsedRealtime()
                if (shot != null) {
                    val fire = precapture ?: return
                    // Require a result for the trigger request before consuming the
                    // repeating results. HALs may skip PRECAPTURE on a bright scene.
                    if (request[R.CONTROL_AE_PRECAPTURE_TRIGGER] == R.CONTROL_AE_PRECAPTURE_TRIGGER_START) waiting = 1
                    if (waiting > 0 && ++waiting >= 3 && (idle || ae == T.CONTROL_AE_STATE_LOCKED)) fire.run()
                    return
                }
                if (wantLock) {
                    val focused = af == T.CONTROL_AF_STATE_FOCUSED_LOCKED
                    if (!aeLock && focused && idle) {
                        aeLock = true
                        repeatPreview()
                        return
                    }
                    val confirmed = aeLock && focused && ae == T.CONTROL_AE_STATE_LOCKED
                    if (confirmed) worker.removeCallbacks(reset)
                    else if (state.locked) scheduleReset()
                    update(state.copy(locked = confirmed))
                }
                if (now - checked < 140L) return
                checked = now
                val dark = ae == T.CONTROL_AE_STATE_FLASH_REQUIRED ||
                    ((result[T.SENSOR_SENSITIVITY] ?: 0) >= 500 &&
                        (result[T.SENSOR_EXPOSURE_TIME] ?: 0L) >= 20_000_000L)
                update(state.copy(dark = dark))
                if (manual == null && lens.detection != R.STATISTICS_FACE_DETECT_MODE_OFF) {
                    val faces = physical?.get(T.STATISTICS_FACES)
                    val candidates = (faces ?: result[T.STATISTICS_FACES]).orEmpty()
                        .filter { it.score >= 40 }.map {
                            Subject(if (faces == null) lens.toPhysical(it.bounds) else it.bounds, it.id)
                        }
                    track(candidates, now)
                }
            }
        }

        private fun track(faces: List<Subject>, now: Long) {
            val previous = face
            val candidates = faces.filter { frame.location(it.bounds) != null }
            val tracked = if (previous == null) null else candidates.firstOrNull {
                if (it.id != Face.ID_UNSUPPORTED) it.id == previous.id
                else Rect.intersects(previous.bounds, it.bounds)
            }
            if (tracked == null && previous != null && now - faceSeen < 500L &&
                frame.location(previous.bounds) != null) return
            val next = tracked ?: candidates.maxByOrNull {
                val (x, y) = requireNotNull(frame.location(it.bounds))
                it.bounds.width() / (0.4f + hypot(x - 0.5f, y - 0.5f))
            }
            if (next != null) faceSeen = now
            if (next == null && previous == null) return
            if (next != null && previous != null &&
                abs(previous.bounds.centerX() - next.bounds.centerX()) < lens.active.width() / 60 &&
                abs(previous.bounds.centerY() - next.bounds.centerY()) < lens.active.height() / 60 &&
                abs(previous.bounds.width() - next.bounds.width()) < lens.active.width() / 40 &&
                lastTag == epoch) return
            face = next
            val point = next?.let { frame.location(it.bounds) }
            update(state.copy(faceX = point?.first, faceY = point?.second))
            if (lens.afRegions || lens.aeRegions) {
                repeatPreview(trigger = !lens.continuous && lens.afRegions)
            }
            lastTag = epoch
        }

        fun capture(dir: File, exposure: Float, degrees: Int, done: (Result<Source>) -> Unit) {
            val active = requireNotNull(session)
            val flash = if (lens.flash) controls.flash else Flash.OFF
            val rotation = (lens.orientation - degrees + 360) % 360
            val output = requireNotNull(jpeg).surface
            // Never pair a logical zoom JPEG with RAW from a different field of view.
            val dng = if (route.withRaw) requireNotNull(raw).surface else null
            val pending = CameraShot(worker, lens, dir, rotation, output, dng) { outcome ->
                shot = null
                precapture?.let(worker::removeCallbacks)
                precapture = null
                main.post { done(outcome) }
                // Buffer loss is local to this exposure. Try RAW again on the next one.
                if (switching) switch() else repeatPreview()
            }
            shot = pending
            fun submit(rawTarget: Surface?) {
                val request = builder(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(output)
                    rawTarget?.let { addTarget(it) }
                    options(exposure, flash)
                    if (R.CONTROL_ENABLE_ZSL in lens.keys) set(R.CONTROL_ENABLE_ZSL, false)
                    set(R.JPEG_ORIENTATION, rotation)
                    set(R.JPEG_QUALITY, 97.toByte())
                }.build()
                active.capture(request, pending, worker)
            }
            val fire = Runnable {
                if (shot !== pending) return@Runnable
                precapture?.let(worker::removeCallbacks)
                precapture = null
                try {
                    submit(dng)
                } catch (_: Exception) {
                    // Retry only if Camera2 synchronously rejected the request. A later
                    // failure callback must never trigger an unsolicited second exposure.
                    if (dng == null) pending.finish()
                    else try {
                        pending.jpegOnly()
                        submit(null)
                    } catch (_: Exception) { pending.finish() }
                }
            }
            if (flash == Flash.OFF || state.locked) fire.run()
            else {
                waiting = 0
                precapture = fire
                worker.postDelayed(fire, 1_800L)
                try {
                    active.capture(previewRequest(aeTrigger = R.CONTROL_AE_PRECAPTURE_TRIGGER_START),
                        callback, worker)
                } catch (_: Exception) {
                    fire.run()
                }
            }
        }
    }
}
