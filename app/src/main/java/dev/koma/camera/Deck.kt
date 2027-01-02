package dev.koma.camera

import android.graphics.Bitmap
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

private val Panel = Color(0xc0121717)

private fun Modifier.panel() = clip(CircleShape).background(Panel)

@Composable
private fun Option(label: String, selected: Boolean, modifier: Modifier = Modifier,
                   enabled: Boolean = true, click: () -> Unit) {
    val color by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
    Box(modifier.height(48.dp).clip(CircleShape).selectable(selected, enabled, role = Role.RadioButton, onClick = click)
        .padding(3.dp).background(color, CircleShape),
        contentAlignment = Alignment.Center) {
        Text(label, fontSize = 14.sp, maxLines = 1, fontWeight = FontWeight.SemiBold,
            color = if (selected) Color(0xff0f1916) else if (enabled) Color.White else Color.LightGray)
    }
}

@Composable
private fun RatioBar(ui: FinderUi, horizontal: Boolean) {
    Row(Modifier.fillMaxWidth().panel()) {
        Ratio.entries.forEach { ratio ->
            Option(ratio.label(horizontal), ui.ratio == ratio, Modifier.weight(1f), !ui.frozen) {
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
        Text(ui.ratio.label(horizontal), fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
    }
}

@Composable
private fun ModeBar(ui: FinderUi) {
    val enabled = !ui.frozen
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f).panel()) {
            Option("一眼", !ui.snap, Modifier.weight(.9f), enabled) { ui.switch(Look.CAMERA) }
            Option("スナップ", ui.snap, Modifier.weight(1.3f), enabled) { ui.switch(Look.SNAP) }
        }
        val lens = ui.state.lens
        if (ui.snap) {
            val mm = (ui.crop * (lens?.mm ?: 23)).roundToInt()
            Box(Modifier.weight(1f).height(48.dp).panel(), contentAlignment = Alignment.Center) {
                Text("$mm mm 相当", fontWeight = FontWeight.Medium, fontSize = 14.sp, color = Color.White)
            }
        } else {
            val scroll = rememberScrollState()
            val lenses = ui.state.lenses
            BoxWithConstraints(Modifier.weight(1f).height(48.dp).panel(), contentAlignment = Alignment.Center) {
                val width = maxOf(48.dp, maxWidth / lenses.size.coerceAtLeast(1))
                val current = lenses.indexOfFirst { it.id == lens?.id }
                val offset = with(androidx.compose.ui.platform.LocalDensity.current) {
                    (width * current - (maxWidth - width) / 2).roundToPx()
                }
                LaunchedEffect(offset) {
                    if (current >= 0) scroll.animateScrollTo(offset.coerceAtLeast(0))
                }
                if (lenses.isEmpty()) {
                    Text("レンズ", color = Color.White, fontSize = 13.sp)
                }
                Row(Modifier.horizontalScroll(scroll)) {
                    lenses.forEach {
                        Option(if (lenses.size == 1) "${it.mm} mm" else it.mm.toString(), lens?.id == it.id,
                            Modifier.width(width), enabled) { ui.switch(Look.CAMERA, it.id) }
                    }
                }
            }
        }
    }
}

@Composable
private fun RawSwitch(ui: FinderUi) {
    val checked = ui.model.keepRaw
    val enabled = !ui.frozen && ui.state.ready && (ui.state.raw || checked)
    val unavailable = checked && ui.state.ready && !ui.state.raw
    Row(Modifier.panel().toggleable(checked, enabled, role = Role.Switch, onValueChange = ui::changeRaw)
        .semantics {
            contentDescription = "RAW原本を保管"
            if (unavailable) stateDescription = "このレンズはRAW非対応、JPEGのみ"
        }
        .padding(start = 16.dp, end = 8.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("RAW", color = if (enabled && !unavailable) Color.White else Color.LightGray,
            textDecoration = if (unavailable) TextDecoration.LineThrough else TextDecoration.None,
            fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Switch(checked, onCheckedChange = ui::changeRaw, enabled = enabled,
            modifier = Modifier.clearAndSetSemantics {},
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
    Box(Modifier.size(52.dp).clip(RoundedCornerShape(17.dp)).background(Panel)
        .border(1.dp, Color.White.copy(alpha = .4f), RoundedCornerShape(17.dp))
        .clickable(enabled = !ui.frozen, role = Role.Button) {
            ui.model.gallery = true
        }.semantics { contentDescription = "最近の撮影と写真の取り込み" },
        contentAlignment = Alignment.Center) {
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
    // Snap can open with flash on and the controls folded. Keep its current
    // state visible and reachable at the same position in both layouts.
    if (ui.showFlash) {
        if (!horizontal) {
            Row(Modifier.align(Alignment.TopCenter).windowInsetsPadding(insets)
                .padding(horizontal = 12.dp, vertical = 12.dp).widthIn(max = 490.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                FlashControl(ui)
                if (ui.expanded) {
                    RawSwitch(ui)
                    Adjust(ui)
                }
            }
        } else {
            Column(Modifier.align(Alignment.TopStart).windowInsetsPadding(insets).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlashControl(ui)
                    if (ui.expanded) Adjust(ui)
                }
                if (ui.expanded) RawSwitch(ui)
            }
        }
    }
    if (!horizontal) {
        Column(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(insets).padding(14.dp)
            .widthIn(max = 420.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ui.expanded) ModeBar(ui)
            if (ui.expanded || ui.quick) RatioBar(ui, false)
            if (!ui.expanded) QuickRatio(ui, false, Modifier)
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Box(Modifier.align(Alignment.CenterStart)) { Thumbnail(ui, thumb) }
                Box(Modifier.align(Alignment.Center)) { ShotButton(ui) }
                Box(Modifier.align(Alignment.CenterEnd)) { Fold(ui) }
            }
        }
    } else {
        Row(Modifier.align(Alignment.CenterEnd).windowInsetsPadding(insets).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.widthIn(max = 318.dp), horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ui.expanded) ModeBar(ui)
                if (ui.expanded || ui.quick) RatioBar(ui, true)
                if (!ui.expanded) QuickRatio(ui, true, Modifier)
            }
            Column(Modifier.fillMaxHeight().padding(vertical = 8.dp),
                verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.CenterHorizontally) {
                Fold(ui)
                ShotButton(ui)
                Thumbnail(ui, thumb)
            }
        }
    }
    val info = buildList {
        if (!ui.expanded && ui.model.keepRaw) add(if (ui.state.ready && !ui.state.raw) "JPEG" else "RAW")
        if (!ui.snap && ui.crop > 1.01f) add(String.format(Locale.US, "クロップ %.1f×", ui.crop))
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
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            Text("撮影設定", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            fun store(key: String, value: Boolean) = ui.model.prefs.edit().putBoolean(key, value).apply()
            GuideSetting("グリッド", ui.grid) { ui.grid = it; store("grid", it) }
            GuideSetting("水平器", ui.level) { ui.level = it; store("level", it) }
            GuideSetting("俯瞰ガイド", ui.overhead) { ui.overhead = it; store("overhead", it) }
            Spacer(Modifier.height(12.dp))
            Text("セルフタイマー", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().panel()) {
                listOf(0,3,10).forEach { seconds ->
                    Option(if (seconds == 0) "切" else "${seconds}秒", ui.timer == seconds,
                        Modifier.weight(1f)) { ui.timer = seconds }
                }
            }
            Spacer(Modifier.height(18.dp))
            Text("タップでピントを合わせ、上下にスワイプして明るさを調整します。ダブルタップでAE/AFを固定・解除できます。",
                style = MaterialTheme.typography.bodyMedium, color = Color.LightGray)
            Spacer(Modifier.height(14.dp))
            TextButton(onClick = { ui.settings = false; ui.model.gallery = true }) {
                Text("最近の撮影・写真の取り込み")
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun GuideSetting(label: String, value: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp).toggleable(value, role = Role.Switch, onValueChange = set),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        Switch(value, onCheckedChange = null)
    }
}
