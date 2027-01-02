package dev.koma.camera

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val Ink = Color(0xff122520)
private fun Look.label() = if (this == Look.SNAP) "スナップ" else "一眼"
private fun date(shot: Shot) = SimpleDateFormat("M月d日  HH:mm", Locale.JAPAN).format(Date(shot.time))

@Composable
private fun TopRow(title: String, onBack: () -> Unit, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "戻る") }
        Text(title, Modifier.weight(1f), fontWeight = FontWeight.Medium, fontSize = 19.sp,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        action()
    }
}

@Composable
private fun Choice(label: String, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).semantics { selected = active }
        .clip(CircleShape)
        .background(if (active) MaterialTheme.colorScheme.primary else GalleryPanel)
        .clickable(onClick = onClick).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (active) Ink else Color.White, fontSize = 14.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, textAlign = TextAlign.Center)
    }
}

@Composable
private fun GridWithImportMenu(
    selecting: Boolean, onFiles: () -> Unit, onPick: () -> Unit, content: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember(selecting) { mutableStateOf(false) }
    BackHandler(enabled = expanded) { expanded = false }
    Box(Modifier.fillMaxSize()) {
        val grid = Modifier.fillMaxSize()
        Column(if (expanded) grid.clearAndSetSemantics {} else grid, content = content)
        if (selecting) return@Box
        // The gallery stays dark. Its import controls follow the device palette,
        // independently of the current camera look.
        val context = LocalContext.current
        val scheme = remember(context, LocalConfiguration.current) { dynamicDarkColorScheme(context) }
        if (expanded) {
            Box(Modifier.matchParentSize().background(scheme.scrim.copy(alpha = .32f))
                .clearAndSetSemantics {}
                .clickable(remember { MutableInteractionSource() }, indication = null) { expanded = false })
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(16.dp),
            horizontalAlignment = Alignment.End) {
            AnimatedVisibility(visible = expanded) {
                Column(Modifier.padding(bottom = 12.dp), horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.primaryContainer, contentColor = scheme.onPrimaryContainer)
                    Button(onClick = { expanded = false; onFiles() }, enabled = expanded,
                        colors = colors, shape = CircleShape, modifier = Modifier.heightIn(min = 50.dp)) {
                        Text("ファイル")
                    }
                    Button(onClick = { expanded = false; onPick() }, enabled = expanded,
                        colors = colors, shape = CircleShape, modifier = Modifier.heightIn(min = 50.dp)) {
                        Text("ギャラリー")
                    }
                }
            }
            val size by animateDpAsState(if (expanded) 48.dp else 56.dp, label = "ImportFabSize")
            FloatingActionButton(onClick = { expanded = !expanded }, modifier = Modifier.size(size),
                shape = if (expanded) CircleShape else RoundedCornerShape(16.dp),
                containerColor = scheme.primary, contentColor = scheme.onPrimary) {
                if (expanded) Icon(Icons.Default.Close, "取り込みメニューを閉じる")
                else Icon(Icons.Default.Add, "写真を取り込む")
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GalleryGrid(
    photos: GalleryPhotos, grid: LazyGridState, change: Int, pending: Int, selected: Set<String>,
    onRawOnly: () -> Unit,
    onSelect: (Set<String>) -> Unit, onOpen: (Shot) -> Unit, onBack: () -> Unit,
    onShare: (List<Shot>) -> Unit, onExport: (List<Shot>) -> Unit, onDelete: (List<Shot>) -> Unit,
    onPick: () -> Unit, onFiles: () -> Unit, onRetry: () -> Unit, onMissing: (Shot) -> Unit = {}
) {
    val context = LocalContext.current
    val rawOnly = photos.rawOnly
    val raw = photos.raw
    val size = remember(raw) { rawSize(context, raw) }
    val results = photos.items
    val picked = results.filter { it.id in selected }
    GridWithImportMenu(picked.isNotEmpty(), onFiles, onPick) {
        TopRow(if (picked.isEmpty()) "最近の撮影" else "${picked.size}枚を選択中", onBack) {
            if (picked.isEmpty()) {
                FilterChip(selected = rawOnly, onClick = onRawOnly, shape = CircleShape,
                    label = { Text("RAWあり  ${raw.size}") },
                    leadingIcon = if (rawOnly) { { Icon(Icons.Default.Check, null) } } else null)
            } else {
                IconButton(onClick = { onDelete(picked) }, enabled = picked.all { it.record.phase == SavePhase.DONE }) {
                    Icon(Icons.Default.Delete, "選択した写真を削除")
                }
                TextButton(onClick = { onSelect(emptySet()) }) { Text("解除") }
            }
        }
        val developing = CaptureQueue.developing
        if (developing > 0) Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(16.dp), color = Mint, strokeWidth = 2.dp)
            Text("${developing}枚を現像中", color = Mint, fontSize = 14.sp)
        }
        if (pending > 0) TextButton(onClick = onRetry, modifier = Modifier.padding(horizontal = 12.dp)) {
            Text("保存を再試行  ·  未完了 ${pending}件", color = Peach)
        }
        if (rawOnly && raw.isNotEmpty()) {
            Text("${raw.size}枚  ·  $size  　アプリを削除するとRAWも失われます",
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                color = Peach, fontSize = 12.sp, lineHeight = 17.sp)
        }
        if (results.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (photos.loading) CircularProgressIndicator()
                else if (developing > 0 && !rawOnly) Text("現像が終わるとここに表示されます", color = GalleryGrey)
                else Column(Modifier.padding(24.dp).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(when {
                        rawOnly -> "保管中のRAWはありません"
                        raw.isNotEmpty() -> "完成JPEGはありません"
                        else -> "まだ写真がありません"
                    }, fontSize = 19.sp)
                    Spacer(Modifier.height(10.dp))
                    Text(when {
                        rawOnly -> "「RAW」をオンにして撮影すると、原本がここに残ります。"
                        raw.isNotEmpty() -> "「RAWあり」から保管中の原本を開けます。"
                        else -> "撮影した写真と、取り込んで保存した写真がここに並びます。"
                    },
                        color = GalleryGrey, textAlign = TextAlign.Center, fontSize = 14.sp)
                }
            }
        } else {
            LazyVerticalGrid(GridCells.Adaptive(108.dp), state = grid, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp,
                    bottom = if (picked.isEmpty()) 88.dp else 4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                items(results, key = { it.id }) { shot ->
                    val active = shot.id in selected
                    fun toggle() {
                        onSelect(if (active) selected - shot.id else selected + shot.id)
                    }
                    val image by produceState<Bitmap?>(null, change, shot) {
                        value = null
                        if (!shot.hasJpeg || shot.record.phase != SavePhase.DONE) return@produceState
                        val readable = withContext(Dispatchers.IO) { Library.visible(context, shot) }
                        if (readable) value = withContext(Dispatchers.IO) { thumb(context, shot, 400) }
                        else onMissing(shot)
                    }
                    Box(Modifier.aspectRatio(1f).background(GalleryPanel)
                        .semantics { this.selected = active }
                        .combinedClickable(
                            onClick = { if (selected.isEmpty()) onOpen(shot) else toggle() },
                            onLongClick = ::toggle, onLongClickLabel = "複数選択"
                        ), contentAlignment = Alignment.Center) {
                        val bitmap = image
                        if (bitmap != null) Image(bitmap.asImageBitmap(), date(shot), Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop)
                        else Text(date(shot), color = GalleryGrey, fontSize = 11.sp)
                        if (shot.raw != null) Text(if (shot.rawAlone) "RAWのみ" else "RAW", Modifier.align(Alignment.BottomStart).padding(6.dp)
                            .background(Color.Black.copy(alpha = .66f), RoundedCornerShape(5.dp))
                            .padding(horizontal = 6.dp, vertical = 1.dp), fontSize = 10.sp, lineHeight = 16.sp,
                            fontWeight = FontWeight.Bold, letterSpacing = 1.sp, color = Color.White)
                        if (active) Box(Modifier.fillMaxSize().border(3.dp, Mint).background(Color.Black.copy(alpha = .45f)),
                            contentAlignment = Alignment.Center) { Icon(Icons.Default.Check, null, tint = Mint) }
                    }
                }
            }
        }
        if (picked.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ onShare(picked) }, Modifier.weight(1f).heightIn(min = 50.dp),
                enabled = picked.all { it.hasJpeg }) { Text("JPEGを共有") }
            if (picked.all { it.raw != null }) Button({ onExport(picked) },
                Modifier.weight(1.4f).heightIn(min = 50.dp)) { Text("RAWを書き出す") }
        }
    }
}

@Composable
private fun PhotoAndControls(
    photo: @Composable BoxScope.() -> Unit,
    controls: @Composable ColumnScope.() -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight && maxWidth >= 560.dp
        val sizing = if (wide) Modifier.width(316.dp).fillMaxHeight() else Modifier
            .fillMaxWidth().heightIn(max = maxHeight * .61f)
        val panel: @Composable () -> Unit = {
            Column(sizing.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp), content = controls)
        }
        if (wide) Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center, content = photo)
            panel()
        } else Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center, content = photo)
            panel()
        }
    }
}

@Composable
internal fun GalleryDetail(
    shots: List<Shot>, initialPage: Int, change: Int, onPage: (Shot) -> Unit, onBack: () -> Unit,
    onEdit: (Shot) -> Unit, onShare: (Shot) -> Unit, onExport: (Shot) -> Unit, onDelete: (Shot) -> Unit,
    onDeleteRaw: (Shot) -> Unit
) {
    val pager = rememberPagerState(initialPage = initialPage) { shots.size }
    LaunchedEffect(pager.settledPage) { onPage(shots[pager.settledPage]) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Share visibility across swipes. Re-evaluate on rotation using the whole
        // viewport, before subtracting the header and controls from the photo.
        val landscape = maxWidth > maxHeight
        var showInfo by rememberSaveable(landscape) { mutableStateOf(!landscape) }
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), key = { shots[it].id }) { index ->
            val shot = shots[index]
            key(change) {
                PhotoDetail(
                    shot, index, shots.size, enabled = index == pager.settledPage && !pager.isScrollInProgress,
                    showInfo = showInfo, toggleInfo = { showInfo = !showInfo },
                    onBack = onBack, onEdit = { onEdit(shot) }, onShare = { onShare(shot) },
                    onExport = { onExport(shot) }, onDelete = { onDelete(shot) },
                    onDeleteRaw = { onDeleteRaw(shot) }
                )
            }
        }
    }
}

@Composable
private fun PhotoDetail(
    shot: Shot, index: Int, count: Int, enabled: Boolean, showInfo: Boolean, toggleInfo: () -> Unit,
    onBack: () -> Unit, onEdit: () -> Unit,
    onShare: () -> Unit, onExport: () -> Unit, onDelete: () -> Unit, onDeleteRaw: () -> Unit
) {
    val c = LocalContext.current
    var info by remember { mutableStateOf("") }
    var available by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(shot) {
        available = withContext(Dispatchers.IO) { Library.visible(c, shot) }
        image = when {
            available -> withContext(Dispatchers.IO) { detailBitmap(c, shot) }
            shot.rawAlone -> withContext(Dispatchers.Default) {
                runCatching { Library.preview(Source(null, shot.raw), shot.record.recipe) }.getOrNull()
            }
            else -> null
        }
        loading = false
        info = withContext(Dispatchers.IO) { runCatching { shotInformation(c, shot) }.getOrDefault("") }
    }
    val infoAction = if (showInfo) "写真情報を隠す" else "写真情報を表示"
    val photo: @Composable BoxScope.() -> Unit = {
        Box(Modifier.fillMaxSize().clickable(
            interactionSource = remember { MutableInteractionSource() }, indication = null,
            enabled = enabled, onClickLabel = infoAction, onClick = toggleInfo
        ), contentAlignment = Alignment.Center) {
            val bitmap = image
            if (loading) CircularProgressIndicator()
            else if (bitmap != null) Image(bitmap.asImageBitmap(), if (shot.rawAlone) "RAWプレビュー" else "完成JPEG",
                Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium)
            else Text(if (shot.raw == null) "端末のJPEGを表示できません" else "JPEGを表示できません。RAW原本は残っています。",
                Modifier.padding(30.dp), color = GalleryGrey, textAlign = TextAlign.Center)
        }
    }
    if (!showInfo) {
        Box(Modifier.fillMaxSize()) {
            photo()
            val button = Modifier.padding(8.dp).background(Color.Black.copy(alpha = .55f), CircleShape)
            IconButton(onClick = onBack, modifier = button.align(Alignment.TopStart)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "戻る", tint = Color.White)
            }
            IconButton(onClick = toggleInfo, enabled = enabled, modifier = button.align(Alignment.TopEnd)) {
                Icon(Icons.Default.Info, infoAction, tint = Color.White)
            }
        }
        return
    }
    val recipe = shot.record.recipe
    Column(Modifier.fillMaxSize()) {
        TopRow(date(shot), onBack) {
            if (count > 1) Text("${index + 1} / $count", Modifier.padding(end = 8.dp), color = GalleryGrey, fontSize = 13.sp)
            IconButton(onClick = toggleInfo, enabled = enabled) { Icon(Icons.Default.Info, infoAction, tint = Mint) }
            if (shot.record.phase == SavePhase.DONE) IconButton(onClick = onDelete, enabled = enabled) {
                Icon(Icons.Default.Delete, if (shot.rawAlone) "RAWだけ削除" else "写真を削除")
            }
            if (available) IconButton(onClick = onShare, enabled = enabled) {
                Icon(Icons.Default.Share, "位置情報を除いてJPEGを共有")
            }
        }
        PhotoAndControls(photo) {
            val ratio = recipe.ratio.label(image?.let { it.width >= it.height } ?: true)
            val source = when {
                shot.rawAlone -> "RAWのみ"
                shot.record.usedRaw -> "RAW現像"
                recipe.imported -> "標準画像"
                else -> "JPEG仕上げ"
            }
            Text("${recipe.look.label()}   /   $ratio   /   $source", color = Mint, fontWeight = FontWeight.Medium)
            if (info.isNotBlank()) Text(info, color = GalleryGrey, fontSize = 13.sp, lineHeight = 19.sp)
            shot.record.warning?.let { Text(it, color = Peach, fontSize = 13.sp) }
            if (available || shot.raw != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onEdit, enabled = enabled, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text("編集")
                }
                if (shot.raw != null) Button(onClick = onExport, enabled = enabled,
                    modifier = Modifier.weight(1.6f).heightIn(min = 48.dp)) {
                    Text("RAWを書き出す")
                }
            }
            if (shot.raw != null && shot.record.phase == SavePhase.DONE && !shot.rawAlone) {
                TextButton(onClick = onDeleteRaw, enabled = enabled, modifier = Modifier.align(Alignment.End)) {
                    Text("RAWだけ削除", color = Peach)
                }
            }
        }
    }
}

@Composable
internal fun GalleryEditor(
    item: Draft, remaining: Int, onCancel: () -> Unit, onSkip: () -> Unit, onSave: (Recipe, Boolean) -> Unit
) {
    var recipe by remember { mutableStateOf(item.initial) }
    var last by remember { mutableStateOf<Recipe?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var horizontal by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(recipe) {
        val rendering = recipe
        error = null
        if (last != null) delay(200)
        try {
            val image = withContext(Dispatchers.Default) { Library.preview(item.source, rendering) }
            if (image.height != image.width) horizontal = image.width > image.height
            preview = image
            last = rendering
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            error = "空きメモリが不足しています"
        } catch (_: Exception) {
            error = if (item.source.dng != null) "このDNGは現像できません。対応するJPEGを選んでください"
                else "写真のプレビューを作成できません"
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopRow("編集  ·  ${item.format}", onCancel) {
            if (remaining > 1) TextButton(onClick = onSkip) { Text("次へ  ·  残り$remaining") }
            else TextButton(onClick = onCancel) { Text("キャンセル") }
        }
        PhotoAndControls(photo = {
            preview?.let { Image(it.asImageBitmap(), "仕上がりのプレビュー", Modifier.fillMaxSize()) }
            error?.let { Text(it, Modifier.background(GalleryBlack).padding(22.dp), color = Peach) }
            if (last != recipe && error == null) CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 3.dp)
        }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Look.entries.forEach { option ->
                    Choice(option.label(), recipe.look == option, Modifier.weight(1f)) { recipe = recipe.copy(look = option) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Ratio.entries.forEach { ratio ->
                    Choice(ratio.label(horizontal), recipe.ratio == ratio, Modifier.weight(1f)) {
                        recipe = recipe.copy(ratio = ratio)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("露出", fontSize = 14.sp)
                Slider(value = recipe.editEv, onValueChange = {
                    recipe = recipe.copy(editEv = (it * 3).roundToInt() / 3f)
                }, valueRange = -2f..2f, steps = 11, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                TextButton(onClick = { recipe = recipe.copy(editEv = 0f) }) {
                    Text(String.format(Locale.JAPAN, "%+.1f EV", recipe.editEv))
                }
            }
            if (item.original != null && item.source.dng == null) {
                Text("保存済みのJPEGに重ねて仕上げます。", color = GalleryGrey, fontSize = 12.sp)
            } else if (item.original == null) {
                Text("保存版には元の位置情報が残る場合があります。", color = GalleryGrey, fontSize = 12.sp)
            }
            val ready = last == recipe && error == null
            if (item.original != null && item.canOverwrite) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val button = Modifier.weight(1f).heightIn(min = 52.dp)
                    Button(onClick = { onSave(recipe, true) }, modifier = button, enabled = ready) {
                        Text("上書き保存")
                    }
                    OutlinedButton(onClick = { onSave(recipe, false) }, modifier = button, enabled = ready) {
                        Text("別で保存")
                    }
                }
            } else {
                Button(onClick = { onSave(recipe, false) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    enabled = ready) {
                    Text(if (item.original == null) "写真に保存" else "別で保存")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RawExportSheet(
    shots: List<Shot>, developerMode: Boolean, onClose: () -> Unit, onShare: () -> Unit,
    onFile: () -> Unit, onBundle: () -> Unit
) {
    val c = LocalContext.current
    ModalBottomSheet(onDismissRequest = onClose, containerColor = GalleryPanel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 22.dp, end = 22.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("RAWを書き出す", fontSize = 22.sp, fontWeight = FontWeight.Medium)
            Text("DNG原本   ${shots.size}枚   ·   ${rawSize(c, shots)}", color = Mint)
            if (shots.size == 1) Text(shots.first().rawName, fontSize = 12.sp, color = GalleryGrey)
            Text("原本には位置情報が含まれる場合があります。仕上げや切り抜きは反映されません。", color = GalleryGrey)
            Button(onClick = onShare, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) { Text("アプリに共有") }
            OutlinedButton(onClick = onFile, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                Text(if (shots.size == 1) "ファイルに保存" else "フォルダに保存")
            }
            if (developerMode) {
                HorizontalDivider()
                Text("撮影テスト用に、DNG原本・端末にある完成JPEG・撮影設定をまとめます。" +
                    "一度に${FieldBundle.MAX_SHOTS}枚、DNGとJPEGの合計2 GiBまでです。" +
                    "原本には位置情報が残る場合があります。保存先によってはクラウドに同期されます。",
                    color = GalleryGrey, fontSize = 13.sp, lineHeight = 19.sp)
                TextButton(onClick = onBundle, enabled = FieldBundle.eligible(shots),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("確認用ZIPを保存") }
            }
        }
    }
}
