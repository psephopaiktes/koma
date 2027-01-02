package dev.koma.camera

import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.view.Surface
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

// Lay out only the controls in portrait coordinates. Rotating the layout layer
// also rotates pointer coordinates, keeping ratio scrubbing and lens scrolling
// parallel to the physical rails. The viewfinder and its gestures stay untouched.
private val LocalUpright = staticCompositionLocalOf { 0f }

private fun Modifier.quarterTurn(degrees: Float): Modifier {
    if (degrees == 0f) return this
    return layout { measurable, bounds ->
        val child = measurable.measure(Constraints(
            bounds.minHeight, bounds.maxHeight, bounds.minWidth, bounds.maxWidth
        ))
        layout(child.height, child.width) {
            child.placeWithLayer((child.height - child.width) / 2, (child.width - child.height) / 2) {
                rotationZ = degrees
            }
        }
    }
}

// Switching between the two landscape poses need not change configuration.
@Composable
private fun landscapeTurn(): Float {
    val view = LocalView.current
    fun angle() = if (view.display?.rotation == Surface.ROTATION_270) -90f else 90f
    var turn by remember(view) { mutableFloatStateOf(angle()) }
    DisposableEffect(view) {
        val service = view.context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(id: Int) { if (id == view.display?.displayId) turn = angle() }
            override fun onDisplayAdded(id: Int) = Unit
            override fun onDisplayRemoved(id: Int) = Unit
        }
        service?.registerDisplayListener(listener, null)
        turn = angle()
        onDispose { service?.unregisterDisplayListener(listener) }
    }
    return turn
}

private val Panel = Color(0xc0121717)

private fun Modifier.panel() = clip(CircleShape).background(Panel)

@Composable
private fun Option(label: String, selected: Boolean, modifier: Modifier = Modifier,
                   enabled: Boolean = true, frame: Ratio? = null, click: () -> Unit) {
    val color by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
    Box(modifier.height(48.dp).clip(CircleShape).selectable(selected, enabled, role = Role.RadioButton, onClick = click)
        .padding(3.dp).background(color, CircleShape),
        contentAlignment = Alignment.Center) {
        val turn = LocalUpright.current
        val size = if (turn != 0f && label.length >= 4)
            (12f / LocalDensity.current.fontScale.coerceAtLeast(1f)).sp else 14.sp
        val ink = if (selected) Color(0xff0f1916) else if (enabled) Color.White else Color.LightGray
        if (frame != null) RatioLabel(label, frame, ink)
        else Text(label, Modifier.quarterTurn(turn), fontSize = size, maxLines = 1,
            letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold, color = ink)
    }
}

@Composable
private fun RatioLabel(label: String, ratio: Ratio, ink: Color) {
    // Keep the long edge horizontal around the upright type in both orientations.
    val width = when (ratio) {
        Ratio.SQUARE -> 29.dp
        Ratio.WIDE -> 38.dp
        else -> 36.dp
    }
    Box(Modifier.quarterTurn(LocalUpright.current).size(width, width / ratio.aspect(true))
        .drawBehind {
            val stroke = 1.25.dp.toPx()
            val arm = 4.5.dp.toPx()
            for (x in -1..1 step 2) for (y in -1..1 step 2) {
                val corner = Offset(center.x + x * (center.x - stroke / 2),
                    center.y + y * (center.y - stroke / 2))
                drawLine(ink, corner, corner - Offset(x * arm, 0f), stroke, StrokeCap.Square)
                drawLine(ink, corner, corner - Offset(0f, y * arm), stroke, StrokeCap.Square)
            }
        }, contentAlignment = Alignment.Center) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        Text(label, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1,
            fontSize = (12.5f / scale).sp, lineHeight = (16f / scale).sp, letterSpacing = 0.sp)
    }
}

@Composable
private fun RatioBar(ui: FinderUi, horizontal: Boolean) {
    Row(Modifier.fillMaxWidth().panel()) {
        Ratio.entries.forEach { ratio ->
            Option(ratio.label(horizontal), ui.ratio == ratio, Modifier.weight(1f), !ui.frozen, ratio) {
                ui.choose(ratio)
            }
        }
    }
}

@Composable
private fun QuickRatio(ui: FinderUi, horizontal: Boolean, modifier: Modifier) {
    Box(modifier.panel().pointerInput(ui.frozen) {
        if (ui.frozen) return@pointerInput
        var origin = ui.ratio
        var distance = 0f
        detectHorizontalDragGestures(
            onDragStart = { origin = ui.ratio; distance = 0f; ui.quick = true },
            onDragCancel = { ui.ratio = origin; ui.quick = false },
            onDragEnd = { ui.choose(ui.ratio) }
        ) { change, dx ->
            change.consume()
            distance += dx
            ui.ratio = ratioAt(origin, (distance / 30.dp.toPx()).roundToInt())
        }
    }.clickable(enabled = !ui.frozen, role = Role.Button, onClickLabel = "比率を選ぶ") {
        ui.quick = !ui.quick
    }.height(48.dp).widthIn(min = 74.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        RatioLabel(ui.ratio.label(horizontal), ui.ratio, Color.White)
    }
}

@Composable
private fun ModeBar(ui: FinderUi) {
    val enabled = !ui.frozen
    val turn = LocalUpright.current
    val thickness = if (turn == 0f) 48.dp else 60.dp
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f).height(thickness).panel()) {
            Option("一眼", !ui.snap, Modifier.weight(.9f).fillMaxHeight(), enabled) { ui.switch(Look.CAMERA) }
            Option("スナップ", ui.snap, Modifier.weight(1.3f).fillMaxHeight(), enabled) { ui.switch(Look.SNAP) }
        }
        val lens = ui.state.lens
        if (ui.snap) {
            val mm = (ui.crop * (lens?.snapBaseMm ?: 23f)).roundToInt()
            Box(Modifier.weight(1f).height(thickness).panel(), contentAlignment = Alignment.Center) {
                Text(if (turn == 0f) "$mm mm 相当" else "$mm mm\n相当",
                    Modifier.quarterTurn(turn), textAlign = TextAlign.Center,
                    fontWeight = FontWeight.Medium, fontSize = 14.sp, color = Color.White)
            }
        } else {
            val scroll = rememberScrollState()
            val lenses = ui.state.lenses
            BoxWithConstraints(Modifier.weight(1f).height(thickness).panel(), contentAlignment = Alignment.Center) {
                val width = maxOf(48.dp, maxWidth / lenses.size.coerceAtLeast(1))
                val current = lenses.indexOfFirst { it.id == lens?.id }
                val offset = with(androidx.compose.ui.platform.LocalDensity.current) {
                    (width * current - (maxWidth - width) / 2).roundToPx()
                }
                LaunchedEffect(offset) {
                    if (current >= 0) scroll.animateScrollTo(offset.coerceAtLeast(0))
                }
                if (lenses.isEmpty()) {
                    Text("レンズ", Modifier.quarterTurn(turn), color = Color.White, fontSize = 13.sp)
                }
                Row(Modifier.horizontalScroll(scroll)) {
                    lenses.forEach {
                        Option(if (lenses.size == 1) "${it.mm} mm" else it.mm.toString(), lens?.id == it.id,
                            Modifier.width(width).height(thickness), enabled) { ui.switch(Look.CAMERA, it.id) }
                    }
                }
            }
        }
    }
}

@Composable
private fun RawSwitch(ui: FinderUi) {
    val turn = LocalUpright.current
    val checked = ui.model.keepRaw
    val enabled = !ui.frozen && ui.state.ready && (ui.state.raw || checked)
    val unavailable = checked && ui.state.ready && !ui.state.raw
    Row(Modifier.panel().toggleable(checked, enabled, role = Role.Switch, onValueChange = ui::changeRaw)
        .semantics {
            contentDescription = "RAW原本を保管"
            if (unavailable) stateDescription = "このレンズはRAW非対応、JPEGのみ"
        }
        .padding(start = 16.dp, end = 8.dp).height(if (turn == 0f) 48.dp else 60.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("RAW", Modifier.quarterTurn(turn), color = if (enabled && !unavailable) Color.White else Color.LightGray,
            textDecoration = if (unavailable) TextDecoration.LineThrough else TextDecoration.None,
            fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Switch(checked, onCheckedChange = ui::changeRaw, enabled = enabled,
            modifier = Modifier.quarterTurn(turn).clearAndSetSemantics {},
            thumbContent = if (checked) ({
                Icon(if (unavailable) Icons.Default.Close else Icons.Default.Check, null, Modifier.size(16.dp))
            }) else null)
    }
}

@Composable
private fun FlashControl(ui: FinderUi) {
    val (icon, description) = when (ui.flash) {
        Flash.OFF -> R.drawable.ic_flash_off to "フラッシュ オフ"
        Flash.AUTO -> R.drawable.ic_flash_auto to "フラッシュ 自動"
        Flash.ON -> R.drawable.ic_flash_on to "フラッシュ オン"
    }
    val enabled = ui.canChangeFlash
    val color = when {
        !enabled -> Color.Gray
        ui.flash == Flash.ON || (ui.flash == Flash.AUTO && ui.state.dark) -> Peach
        else -> Color.White
    }
    IconButton(onClick = { ui.flash = Flash.entries[(ui.flash.ordinal + 1) % Flash.entries.size] },
        modifier = Modifier.size(48.dp).panel(), enabled = enabled) {
        Icon(painterResource(icon),
            if (ui.state.ready && !ui.state.flash) "フラッシュ非対応" else description,
            tint = color)
    }
}

@Composable
private fun Adjust(ui: FinderUi) {
    IconButton(onClick = { ui.settings = true }, modifier = Modifier.panel(), enabled = !ui.frozen) {
        Canvas(Modifier.size(22.dp).semantics { contentDescription = "撮影設定" }) {
            val d = size.width
            listOf(.32f, .67f, .44f).forEachIndexed { index, x ->
                val y = (.2f + index*.30f)*d
                drawLine(Color.White, Offset(.08f*d,y), Offset(.92f*d,y), 1.65.dp.toPx(), StrokeCap.Round)
                drawCircle(Color.White, .113f*d, Offset(x*d, y))
            }
        }
    }
}

@Composable
private fun ShotButton(ui: FinderUi) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val inner by animateDpAsState(if (pressed || ui.model.busy) 49.dp else 66.dp)
    val shape by animateDpAsState(if (pressed || ui.model.busy) 16.dp else 36.dp)
    val color by animateColorAsState(MaterialTheme.colorScheme.primary)
    val label = when {
        ui.remaining > 0 -> "タイマーを中止"
        ui.model.busy -> "撮影中"
        ui.model.developing >= CaptureQueue.LIMIT -> "現像待ち"
        else -> "撮影"
    }
    Box(Modifier.size(84.dp).clip(CircleShape).background(Color(0xcc0c0e0d))
        .border(3.dp, color, CircleShape).semantics { contentDescription = label }
        .clickable(source, null, ui.state.ready && !ui.model.busy, role = Role.Button, onClick = ui::shoot),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(inner).background(color, RoundedCornerShape(shape)), contentAlignment = Alignment.Center) {
            if (!ui.model.busy && ui.timer > 0) Text((if (ui.remaining > 0) ui.remaining else ui.timer).toString(),
                fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Panel)
        }
    }
}

@Composable
private fun Thumbnail(ui: FinderUi, thumb: Bitmap?) {
    val locked = ui.model.captureOnly
    val activity = LocalActivity.current
    val unlock = remember(activity) { (activity as? LockedCameraActivity)?.let(::GalleryUnlock) }
    Box(Modifier.size(52.dp).clip(RoundedCornerShape(17.dp)).background(Panel)
        .border(1.dp, Color.White.copy(alpha = .4f), RoundedCornerShape(17.dp))
        .clickable(enabled = !ui.frozen, role = Role.Button) {
            if (locked) unlock?.request() else ui.model.gallery = true
        }.semantics {
            contentDescription = if (locked) "ロックを解除してギャラリーを開く" else "最近の撮影と写真の取り込み"
        },
        contentAlignment = Alignment.Center) {
        if (locked) {
            // Draw a generic photograph. Never show an actual thumbnail over the keyguard.
            Canvas(Modifier.offset((-2).dp, (-2).dp).size(27.dp, 24.dp)) {
                val d = size.height / 24f
                drawRoundRect(Color.White, cornerRadius = CornerRadius(4 * d), style = Stroke(2 * d))
                drawCircle(Color.White, 2.4f * d, Offset(7 * d, 7 * d))
                drawPath(Path().apply {
                    moveTo(3 * d, 20 * d)
                    lineTo(9 * d, 12 * d)
                    lineTo(12 * d, 16 * d)
                    lineTo(18 * d, 8 * d)
                    lineTo(25 * d, 20 * d)
                    close()
                }, Color.White)
            }
            Icon(Icons.Default.Lock, null,
                Modifier.align(Alignment.BottomEnd).padding(3.dp).size(23.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape).padding(4.dp),
                tint = Color(0xff0f1916))
            return@Box
        }
        if (thumb != null) Image(thumb.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (ui.model.developing == 0) Icon(Icons.Default.Add, null, tint = Color.White)
        if (ui.model.developing > 0) {
            val count = ui.model.developing
            Box(Modifier.align(if (thumb == null) Alignment.Center else Alignment.BottomEnd)
                .padding(3.dp).size(24.dp).background(Panel, CircleShape)
                .clearAndSetSemantics { contentDescription = "${count}枚を現像中" },
                contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Mint, strokeWidth = 2.dp)
                Text(count.toString(), color = Color.White, fontSize = 12.sp,
                    lineHeight = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun Fold(ui: FinderUi) {
    val expanded = ui.expanded
    IconButton(onClick = ui::toggle, modifier = Modifier.size(52.dp).panel()) {
        Icon(Icons.Default.KeyboardArrowDown, if (expanded) "操作を畳む" else "操作を展開",
            Modifier.size(32.dp).rotate(if (expanded) 0f else 180f), tint = Color.White)
    }
}

@Composable
internal fun BoxScope.Deck(ui: FinderUi, horizontal: Boolean, thumb: Bitmap?) {
    val insets = WindowInsets.safeDrawing
    val turn = if (horizontal) landscapeTurn() else 0f
    CompositionLocalProvider(LocalUpright provides turn) {
        Box(Modifier.matchParentSize().windowInsetsPadding(insets).quarterTurn(-turn)) {
            if (ui.showFlash) {
                Row(Modifier.align(Alignment.TopCenter).padding(12.dp)
                    .widthIn(max = 490.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.quarterTurn(turn)) { FlashControl(ui) }
                    if (ui.expanded) {
                        RawSwitch(ui)
                        Box(Modifier.quarterTurn(turn)) {
                            if (ui.model.captureOnly) {
                                Icon(Icons.Default.Lock, "撮影専用", Modifier.size(48.dp).padding(12.dp),
                                    tint = Color.White)
                            } else Adjust(ui)
                        }
                    }
                }
            }
            Column(Modifier.align(Alignment.BottomCenter).padding(14.dp)
                .widthIn(max = 420.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ui.expanded) ModeBar(ui)
                if (ui.expanded || ui.quick) RatioBar(ui, horizontal)
                if (!ui.expanded) QuickRatio(ui, horizontal, Modifier)
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Box(Modifier.align(Alignment.CenterStart).quarterTurn(turn)) {
                        Thumbnail(ui, thumb)
                    }
                    Box(Modifier.align(Alignment.Center).quarterTurn(turn)) { ShotButton(ui) }
                    Box(Modifier.align(Alignment.CenterEnd)) { Fold(ui) }
                }
            }
        }
    }
    val info = buildList {
        if (!ui.expanded && ui.model.keepRaw) add(if (ui.state.ready && !ui.state.raw) "JPEG" else "RAW")
        if (!ui.snap && !ui.expanded && ui.state.lenses.size > 1) ui.state.lens?.let { add("${it.mm} mm") }
        if (ui.exposure != 0f) add(String.format(Locale.US, "%+.1f EV", ui.exposure))
    }
    // Preserve a tap target on each side of the centered status when folded.
    val sideInset = if (!ui.expanded && ui.showFlash) 72.dp else 0.dp
    if (info.isNotEmpty()) Text(info.joinToString("   "), Modifier.align(Alignment.TopCenter)
        .windowInsetsPadding(insets).padding(top = if (horizontal || !ui.expanded) 14.dp else 74.dp)
        .widthIn(max = 490.dp).padding(horizontal = sideInset)
        .panel().padding(horizontal = 12.dp, vertical = 5.dp), color = Color.White, fontSize = 12.sp)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSheet(ui: FinderUi) {
    ModalBottomSheet(onDismissRequest = { ui.settings = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SettingsContent(ui)
    }
}

@Composable
internal fun SettingsContent(ui: FinderUi) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
        Text("撮影設定", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        fun store(key: String, value: Boolean) = ui.model.prefs.edit().putBoolean(key, value).apply()
        GuideSetting("グリッド", ui.grid, painterResource(R.drawable.ic_grid_on)) { ui.grid = it; store("grid", it) }
        GuideSetting("水平器", ui.level, painterResource(R.drawable.ic_straighten)) { ui.level = it; store("level", it) }
        GuideSetting("俯瞰ガイド", ui.overhead, rememberVectorPainter(Icons.Default.Add)) { ui.overhead = it; store("overhead", it) }
        if (!ui.snap && (ui.ringStatus != RingStatus.ABSENT ||
                android.os.Build.MODEL == "25128PNA1G" || android.os.Build.MODEL == "25128PNA1C")) {
            if (ui.ringStatus == RingStatus.WAITING || ui.ringStatus == RingStatus.RECEIVED) {
                GuideSetting("リングの回転方向を反転", ui.reverseRing, rememberVectorPainter(Icons.Default.Refresh)) {
                    ui.reverseRing = it
                    store("reverseRing", it)
                }
            }
            if (ui.model.developerMode) {
                Text("ズームリング　${ui.ringStatus.label}", Modifier.padding(start = 36.dp),
                    style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
            }
        }
        Spacer(Modifier.height(12.dp))
        SettingLabel("セルフタイマー", painterResource(R.drawable.ic_timer))
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().panel()) {
            listOf(0,3,10).forEach { seconds ->
                Option(if (seconds == 0) "切" else "${seconds}秒", ui.timer == seconds,
                    Modifier.weight(1f)) { ui.timer = seconds }
            }
        }
        HorizontalDivider(Modifier.padding(top = 24.dp, bottom = 8.dp))
        AboutKomaEntry(ui.model)
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun SettingLabel(label: String, icon: Painter?, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.size(24.dp), tint = Color.White)
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun GuideSetting(label: String, value: Boolean, icon: Painter? = null, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp).toggleable(value, role = Role.Switch, onValueChange = set),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        SettingLabel(label, icon, Modifier.weight(1f))
        Switch(value, onCheckedChange = null)
    }
}
