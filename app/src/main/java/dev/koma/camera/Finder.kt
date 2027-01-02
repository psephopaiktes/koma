package dev.koma.camera

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal class FinderUi(val model: ShootModel) {
    private val prefs = model.prefs
    private val sessionRatios = mutableMapOf<Look, Ratio>()
    private fun readRatio(look: Look) = sessionRatios[look]
        ?: Ratio.entries.firstOrNull { it.name == prefs.getString(look.name, "") }
        ?: if (look == Look.CAMERA) Ratio.SENSOR else Ratio.FILM
    var expanded by mutableStateOf(prefs.getBoolean("expanded", true))
    var quick by mutableStateOf(false)
    var ratio by mutableStateOf(readRatio(model.look))
    var settings by mutableStateOf(false)
    var grid by mutableStateOf(prefs.getBoolean("grid", false))
    var level by mutableStateOf(prefs.getBoolean("level", true))
    var overhead by mutableStateOf(prefs.getBoolean("overhead", true))
    var timer by mutableIntStateOf(0)
    var remaining by mutableIntStateOf(0)
    var exposure by mutableFloatStateOf(0f)
    var ringStatus by mutableStateOf(RingStatus.UNKNOWN)
    var reverseRing by mutableStateOf(prefs.getBoolean("reverseRing", false))
    var preferred by mutableStateOf(prefs.getString("lens", null))
    var target by mutableStateOf<Offset?>(null)
    var touched by mutableLongStateOf(0L)
    var state by mutableStateOf(CameraState())
    var engine by mutableStateOf<KomaCamera?>(null)
    val snap get() = model.look == Look.SNAP
    // On resume the preview may attach before the pending tile request is consumed.
    val startingLens get() = if ((model.requestedLook ?: model.look) == Look.SNAP) null else preferred
    val frozen get() = model.busy || remaining > 0
    val showFlash get() = expanded || (snap && state.ready && state.flash)
    val canChangeFlash get() = !frozen && state.ready && state.flash
    // An unavailable lens must not overwrite the choice for the next capable lens.
    var flash: Flash
        get() = when {
            !state.ready || !state.flash -> Flash.OFF
            snap -> model.snapFlash
            else -> model.cameraFlash
        }
        set(value) {
            if (!canChangeFlash) return
            if (snap) model.snapFlash = value else model.cameraFlash = value
        }
    val crop get() = if (snap) snapCrop(state.lens?.snapBaseMm ?: 23f, state.maxZoom)
        else 1f
    val retainOriginal get() = model.keepRaw && state.ready && state.raw

    fun stepLens(steps: Int) {
        if (snap || frozen || settings || model.error != null || state.error != null) return
        val next = adjacentLens(state.lenses, state.lens, steps) ?: return
        switch(Look.CAMERA, next.id)
    }

    fun changeRaw(enabled: Boolean) {
        if (frozen || !state.ready || (enabled && !state.raw)) return
        // The toggle only affects cleanup after publication. Do not reopen the
        // camera, disturb focus or change exposure/flash on an archival preference.
        model.keepRaw = enabled
    }

    fun recipe() = Recipe(model.look, ratio, keepRaw = retainOriginal, crop = crop, ev = exposure)

    fun updateCamera(next: CameraState) {
        if (model.keepRaw && next.ready && !next.raw && (!state.ready || state.raw || next.lens != state.lens)) {
            model.notice = "このレンズではRAWを取得できません。JPEGのみ保存します"
        }
        state = next
    }

    fun toggle() {
        expanded = !expanded
        quick = false
        if (!model.captureOnly) prefs.edit { putBoolean("expanded", expanded) }
    }

    fun choose(value: Ratio) {
        ratio = value
        quick = false
        if (model.captureOnly) sessionRatios[model.look] = value
        else prefs.edit { putString(model.look.name, value.name) }
    }

    fun switch(look: Look, lens: String? = null, rememberChoice: Boolean = true) {
        if (frozen) return
        if (look == model.look && (lens == null || lens == state.lens?.id)) return
        val primary = state.lenses.minByOrNull { abs(it.mm - 23) }?.id
        val next = if (look == Look.SNAP) primary
            else state.lenses.firstOrNull { it.id == (lens ?: preferred) }?.id ?: primary
        if (lens != null) preferred = lens
        model.look = look
        ratio = readRatio(look)
        exposure = 0f
        target = null
        if (rememberChoice && !model.captureOnly) prefs.edit { putBoolean("snap", snap); putString("lens", preferred) }
        if (state.lenses.isEmpty()) {
            // Also handle a second tile tap while the list of lenses is still loading.
            engine?.start(startingLens)
        } else if (next != state.lens?.id) {
            // Select immediately so a quick tap back can supersede an in-flight switch.
            state = state.copy(lens = state.lenses.firstOrNull { it.id == next }, ready = false, locked = false)
            engine?.start(next)
        }
    }

    fun focus(at: Offset, double: Boolean) {
        if (!state.ready || model.busy) return
        if (state.locked && double) {
            engine?.unlock()
            target = null
            return
        }
        if (state.locked && target?.let { (it - at).getDistance() < 0.07f } == true) return
        if (state.locked) engine?.unlock()
        target = at
        touched++
        engine?.focus(at.x, at.y, double)
    }

    fun changeEv(delta: Float) {
        if (model.busy || state.evMin == state.evMax) return
        exposure = (exposure + delta).coerceIn(state.evMin, state.evMax)
        if (target == null) target = Offset(.5f, .5f)
        touched++
    }

    fun shoot() {
        if (!state.ready || model.busy) return
        if (remaining > 0) { remaining = 0; return }
        quick = false
        if (timer > 0) remaining = timer else expose()
    }

    fun expose() {
        val camera = engine ?: return
        if (state.ready) {
            timer = 0
            camera.configure(model.look, ratio, crop, exposure, flash)
            model.take(camera, recipe())
        }
    }
}

@Composable
internal fun Finder(activity: FinderActivity, model: ShootModel) {
    val ui = remember { FinderUi(model) }
    LaunchedEffect(model.requestedLook, model.busy) {
        val target = model.requestedLook ?: return@LaunchedEffect
        ui.settings = false
        ui.quick = false
        ui.remaining = 0
        if (!model.busy) {
            ui.switch(target, rememberChoice = false)
            model.requestedLook = null
        }
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        activity.permitted = it
    }
    LaunchedEffect(active) {
        if (!active) {
            ui.remaining = 0
            ui.target = null
            ui.exposure = 0f
        } else if (!model.captureOnly && !activity.permitted && !model.asked) {
            model.asked = true
            permission.launch(Manifest.permission.CAMERA)
        }
    }
    LaunchedEffect(ui.touched, ui.state.locked) {
        if (!ui.state.locked) {
            delay(4000)
            ui.target = null
        }
    }
    LaunchedEffect(model.notice) {
        if (model.notice != null) { delay(5500); model.notice = null }
    }
    LaunchedEffect(ui.remaining) {
        if (ui.remaining > 0) {
            delay(1000)
            if (ui.remaining == 1) {
                ui.remaining = 0
                ui.expose()
            } else if (ui.remaining > 1) ui.remaining--
        }
    }
    val thumb by produceState<android.graphics.Bitmap?>(null, model.revision, active) {
        if (active && !model.captureOnly) {
            value = withContext(Dispatchers.IO) { runCatching { latestThumb(activity) }.getOrNull() }
        }
    }
    DisposableEffect(active, ui.settings, ui.state.ready) {
        activity.shutter = if (active && !ui.settings && ui.state.ready) ui::shoot else null
        onDispose { activity.shutter = null }
    }
    CameraRing(activity, ui, active && activity.permitted && ui.state.lens != null &&
        ui.state.error == null && !ui.snap &&
        !ui.frozen && !ui.settings && model.error == null)
    val horizontal = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    var retry by remember { mutableIntStateOf(0) }
    val preparing = active && !ui.state.ready && ui.state.error == null && activity.permitted
    val showProgress by produceState(false, preparing) {
        value = false
        if (preparing) {
            delay(220)
            value = true
        }
    }
    Box(Modifier.fillMaxSize().background(Color(0xff0b1110))) {
        if (activity.permitted && active) {
            key(horizontal, retry) { Preview(ui, activity) }
        }
        if (ui.state.ready) FinderOverlay(ui, active)
        if (!activity.permitted || ui.state.error != null) {
            val denied = !activity.permitted
            Column(Modifier.align(Alignment.Center).safeDrawingPadding()
                .verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text("KOMA", letterSpacing = 5.sp, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(16.dp))
                Text(when {
                    model.captureOnly && denied -> "ロックを解除して、KOMAでカメラの使用を許可してください"
                    model.captureOnly -> "カメラに接続できません"
                    denied -> "撮影にはカメラの許可が必要です"
                    else -> ui.state.error.orEmpty()
                })
                Spacer(Modifier.height(18.dp))
                if (!denied) {
                    Button(onClick = { ui.preferred = null; retry++ }) { Text("再接続") }
                } else if (!model.captureOnly) {
                    Button(onClick = {
                        if (activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA))
                            permission.launch(Manifest.permission.CAMERA)
                        else activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + activity.packageName)))
                    }) { Text("カメラを許可する") }
                }
                if (model.captureOnly) {
                    TextButton(onClick = { activity.finish() }) { Text("閉じる") }
                } else {
                    TextButton(onClick = { model.gallery = true }) { Text("写真を選ぶ") }
                    AboutKomaEntry(model, compact = true)
                }
            }
        } else {
            if (preparing && showProgress) CircularProgressIndicator(Modifier.align(Alignment.Center))
            Deck(ui, horizontal, thumb)
        }
        val notice = model.notice
        if (notice != null) {
            Text(notice, Modifier.align(Alignment.Center).padding(28.dp).clip(CircleShape)
                .background(Color(0xe8181c1a)).padding(horizontal = 24.dp, vertical = 12.dp),
                fontSize = 14.sp, color = Color.White)
        }
    }
    BackHandler(ui.quick || ui.remaining > 0) {
        ui.quick = false
        ui.remaining = 0
    }
    if (model.captureOnly) return
    if (ui.settings) SettingsSheet(ui)
    model.error?.let { error ->
        AlertDialog(
            onDismissRequest = { model.error = null },
            title = { Text("保存を確認できません") },
            text = { Text(error) },
            confirmButton = { TextButton(onClick = model::recover) { Text("保存を再試行") } },
            dismissButton = { TextButton(onClick = { model.error = null }) { Text("閉じる") } }
        )
    }
}

@Composable
private fun Preview(ui: FinderUi, context: Context) {
    val view = remember { TextureView(context) }
    AndroidView(factory = { PreviewPane(view) }, modifier = Modifier.fillMaxSize())
    DisposableEffect(view) {
        var alive = true
        val camera = KomaCamera(context, view) { state ->
            if (alive) ui.updateCamera(state)
        }
        ui.engine = camera
        camera.start(ui.startingLens)
        onDispose {
            alive = false
            ui.engine = null
            ui.state = CameraState()
            camera.close()
        }
    }
    LaunchedEffect(ui.engine, ui.state.ready, ui.model.look, ui.ratio, ui.crop, ui.exposure, ui.flash) {
        ui.engine?.configure(ui.model.look, ui.ratio, ui.crop, ui.exposure, ui.flash)
    }
}
