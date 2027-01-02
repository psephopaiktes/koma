package dev.koma.camera

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val model by viewModels<ShootModel>()
    internal var shutter: (() -> Unit)? = null
    internal var permitted by mutableStateOf(false)

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) receive(intent)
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
                    val gallery = model.gallery
                    val controller = remember { WindowCompat.getInsetsController(window, window.decorView) }
                    LaunchedEffect(gallery) {
                        controller.systemBarsBehavior =
                            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        if (gallery) controller.show(WindowInsetsCompat.Type.systemBars())
                        else controller.hide(WindowInsetsCompat.Type.systemBars())
                    }
                    Box(Modifier.fillMaxSize()) {
                        if (gallery) {
                            Gallery(
                                onBack = { model.incoming = emptyList(); model.gallery = false },
                                incoming = model.incoming, onConsumed = { model.incoming = emptyList() },
                                defaultLook = model.look
                            )
                        } else {
                            Finder(this@MainActivity, model)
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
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

internal class ShootModel(private val app: Application) : AndroidViewModel(app) {
    val prefs = app.getSharedPreferences("finder", 0)
    var look by mutableStateOf(if (prefs.getBoolean("snap", false)) Look.SNAP else Look.CAMERA)
    var gallery by mutableStateOf(false)
    var incoming by mutableStateOf<List<Uri>>(emptyList())
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    var revision by mutableIntStateOf(0)
    // Keep RAW for this session only. Never save this flag to preferences or saved state.
    var raw by mutableStateOf(false)
    var asked = false
    private var shownFallback = false

    // Each photo keeps its own development warning in the gallery. Never suppress a missing original.
    internal fun captureNotice(warning: String?): String? {
        if (warning != Render.JPEG_FALLBACK) return warning
        if (shownFallback) return null
        shownFallback = true
        return warning
    }

    init { recover() }

    fun recover() {
        if (busy) return
        busy = true
        error = null
        viewModelScope.launch {
            try {
                notice = withContext(Dispatchers.IO) { Library.recover(app) }
            } catch (e: Exception) {
                error = e.message ?: "保存を再試行してください"
            } finally {
                busy = false
                revision++
            }
        }
    }

    fun take(camera: KomaCamera, recipe: Recipe) {
        if (busy) return
        busy = true
        notice = null
        viewModelScope.launch {
            val dir = try {
                withContext(Dispatchers.IO) { Library.prepare(app, recipe) }
            } catch (e: Exception) {
                notice = e.message ?: "空き容量を確認してください"
                busy = false
                return@launch
            }
            val completed: (Result<Source>) -> Unit = { result ->
                viewModelScope.launch {
                    val source = result.getOrNull()
                    if (source == null) {
                        notice = result.exceptionOrNull()?.message ?: "撮影できませんでした"
                        withContext(Dispatchers.IO) { Library.cancel(dir) }
                    } else {
                        try {
                            val warning = withContext(Dispatchers.IO) {
                                Library.finish(app, dir, source, recipe)
                            }
                            notice = if (recipe.keepRaw && source.dng == null)
                                "RAWを取得できなかったためJPEGのみ保存しました" else captureNotice(warning)
                        } catch (e: Exception) {
                            error = e.message ?: "写真を保存できませんでした"
                        }
                        revision++
                    }
                    busy = false
                }
            }
            try { camera.capture(dir, recipe, completed) }
            catch (e: Exception) { completed(Result.failure(e)) }
        }
    }
}
