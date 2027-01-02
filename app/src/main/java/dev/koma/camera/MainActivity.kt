package dev.koma.camera

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

class MainActivity : FinderActivity() {
    private val model by viewModels<ShootModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receive(intent, coldStart = true)
        showFinder(model)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent, coldStart = false)
    }

    private fun receive(intent: Intent, coldStart: Boolean) {
        if (intent.action == OPEN_GALLERY) {
            if (canOpenGallery(this)) {
                model.requestedLook = null
                model.gallery = true
            }
            return
        }
        val look = tileLook(intent.action)
        if (look != null || intent.action == MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA) {
            model.openFinder(look ?: model.look, coldStart)
            return
        }
        if (intent.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return
        val incoming = runCatching {
            buildList {
                if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
                    IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                        ?.take(32)?.let(::addAll)
                } else {
                    IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(::add)
                }
                intent.clipData?.let { data ->
                    repeat(minOf(32, data.itemCount)) { data.getItemAt(it).uri?.let(::add) }
                }
            }.filter { it.scheme == "content" && !it.authority.isNullOrBlank() &&
                it.authority?.substringAfterLast('@') != "$packageName.files" }.distinct().take(32)
        }.getOrDefault(emptyList())
        if (incoming.isNotEmpty()) {
            model.incoming = incoming
            model.gallery = true
        }
    }
}

// The isolated task never shows gallery data. Unlocking hands off to a normal activity.
class LockedCameraActivity : FinderActivity() {
    internal val model by viewModels<ShootModel> {
        viewModelFactory { initializer { ShootModel(application, captureOnly = true) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (savedInstanceState == null) tileLook(intent.action)?.let { model.openFinder(it, cold = true) }
        showFinder(model)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        tileLook(intent.action)?.let { model.openFinder(it, cold = false) }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isFinishing) finish()
    }
}

abstract class FinderActivity : ComponentActivity() {
    internal var shutter: (() -> Unit)? = null
    internal var rotaryZoom: ((Float) -> Unit)? = null
    internal var permitted by mutableStateOf(false)

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    internal fun showFinder(model: ShootModel) {
        enableEdgeToEdge()
        setContent {
            val accent = if (model.look == Look.SNAP) Peach else Mint
            val colors = darkColorScheme(
                primary = accent, onPrimary = Color(0xff122520),
                secondary = Peach, onSecondary = Color(0xff332116),
                surface = Color(0xff131716), background = Color(0xff0c0f0e),
                primaryContainer = Color(0xff285042), onPrimaryContainer = Mint
            )
            MaterialExpressiveTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) {
                    val gallery = !model.captureOnly && model.gallery
                    val controller = remember { WindowCompat.getInsetsController(window, window.decorView) }
                    LaunchedEffect(gallery) {
                        controller.systemBarsBehavior =
                            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        if (gallery) controller.show(WindowInsetsCompat.Type.systemBars())
                        else controller.hide(WindowInsetsCompat.Type.systemBars())
                    }
                    Box(Modifier.fillMaxSize()) {
                        if (gallery) {
                            Gallery(model) { model.incoming = emptyList(); model.gallery = false }
                        } else {
                            Finder(this@FinderActivity, model)
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        permitted = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val zoom = rotaryZoom
        if (zoom != null && event.actionMasked == MotionEvent.ACTION_SCROLL &&
            event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            val steps = event.getAxisValue(MotionEvent.AXIS_SCROLL)
            if (steps.isFinite() && steps != 0f) {
                zoom(steps)
                return true
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun shutterKey(code: Int) = code == KeyEvent.KEYCODE_VOLUME_DOWN ||
        code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_CAMERA

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val take = shutter
        if (take != null && shutterKey(keyCode)) {
            if (event.repeatCount == 0) take()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        if (shutter != null && shutterKey(keyCode)) true else super.onKeyUp(keyCode, event)
}

val Mint = Color(0xffb5ebd5)
val Peach = Color(0xffffb58e)

internal class ShootModel @JvmOverloads constructor(
    private val app: Application,
    val captureOnly: Boolean = false
) : AndroidViewModel(app) {
    val prefs = app.getSharedPreferences("finder", 0)
    var developerMode by mutableStateOf(prefs.getBoolean("developerMode", false))
        private set

    fun updateDeveloperMode(enabled: Boolean) {
        prefs.edit { putBoolean("developerMode", enabled) }
        developerMode = enabled
    }

    var look by mutableStateOf(if (prefs.getBoolean("snap", false)) Look.SNAP else Look.CAMERA)
    var gallery by mutableStateOf(false)
    var requestedLook by mutableStateOf<Look?>(null)

    fun openFinder(target: Look, cold: Boolean) {
        // A fresh finder must know the mode before it chooses a lens and aspect ratio.
        // An existing gallery can reject a request when leaving would discard an edit.
        if (cold) look = target else requestedLook = target
    }

    var incoming by mutableStateOf<List<Uri>>(emptyList())
    val busy get() = CaptureQueue.acquiring
    val developing get() = CaptureQueue.developing
    var error by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    val revision get() = CaptureQueue.revision
    // Session choices survive a trip to the gallery, but never a fresh launch.
    var keepRaw by mutableStateOf(false)
    var cameraFlash by mutableStateOf(Flash.OFF)
    var snapFlash by mutableStateOf(Flash.ON)
    var asked = false
    private var shownFallback = false

    // Each photo keeps its own development warning in the gallery. Never suppress a missing original.
    internal fun captureNotice(warning: String?): String? {
        if (warning?.startsWith(Render.JPEG_FALLBACK) != true) return warning
        if (shownFallback) return null
        shownFallback = true
        return Render.JPEG_FALLBACK
    }

    init { recover() }

    private fun report(warning: String?, failure: String?) {
        if (failure != null && captureOnly) {
            notice = "撮影・保存できませんでした。ロック解除後にKOMAで確認してください"
            return
        }
        if (failure != null) error = failure
        captureNotice(warning)?.let { notice = it }
    }

    fun recover() {
        // Recovery can publish previous imports and edits. Leave them to the normal task.
        if (captureOnly) return
        error = null
        CaptureQueue.recover(app, ::report)
    }

    fun take(camera: KomaCamera, recipe: Recipe) {
        if (busy) return
        notice = null
        CaptureQueue.take(app, camera, recipe, ::report)
    }
}
