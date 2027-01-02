package dev.koma.camera

import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal val GalleryBlack = Color(0xff0c0e0e)
internal val GalleryGrey = Color(0xffb1b7b4)
internal val GalleryPanel = Color(0xff1b201f)

private fun Throwable.localized(fallback: String): String =
    message?.takeIf { it.any { char -> char in 'ぁ'..'ヿ' || char in '一'..'龯' } } ?: fallback

/** Both screens use the same ordered results. Only the shot ID survives a reload. */
internal class GalleryPhotos(shots: List<Shot>?, val rawOnly: Boolean) {
    val loading = shots == null
    val raw = shots.orEmpty().filter { it.raw != null }
    val items = if (rawOnly) raw else shots.orEmpty().filterNot { it.rawAlone }

    /** Keep the current ID when a RAW remains in this filter. Otherwise move to
     * the next older photo, or back one at the end, even if a new shot arrived. */
    fun afterRemoval(id: String?, updated: GalleryPhotos): String? {
        val index = pageOf(id) ?: return null
        val remaining = updated.items.mapTo(hashSetOf()) { it.id }
        return items.drop(index).firstOrNull { it.id in remaining }?.id
            ?: items.take(index).lastOrNull { it.id in remaining }?.id
            ?: updated.items.firstOrNull()?.id
    }

    fun remainingSelection(ids: Set<String>): Set<String> =
        if (ids.isEmpty()) ids else items.mapNotNullTo(mutableSetOf()) { it.id.takeIf(ids::contains) }

    fun pageOf(id: String?): Int? = id?.let { target ->
        items.indexOfFirst { it.id == target }.takeIf { it >= 0 }
    }
}

@Composable
internal fun Gallery(model: ShootModel, onBack: () -> Unit) {
    val incoming = model.incoming
    val defaultLook = model.look
    val host = LocalContext.current
    val c = host.applicationContext
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var shots by remember { mutableStateOf<List<Shot>?>(null) }
    var change by remember { mutableIntStateOf(0) }
    var pending by remember { mutableIntStateOf(0) }
    var rawOnly by rememberSaveable { mutableStateOf(false) }
    val photos = remember(shots, rawOnly) { GalleryPhotos(shots, rawOnly) }
    val grid = rememberLazyGridState()
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    val page = remember(photos, detail) { photos.pageOf(detail) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var export by remember { mutableStateOf<List<Shot>>(emptyList()) }
    var deletion by remember { mutableStateOf<Deletion?>(null) }
    var destination by remember { mutableStateOf<List<Shot>>(emptyList()) }
    var queue by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var draft by remember { mutableStateOf<Draft?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }

    fun message(text: String) {
        scope.launch {
            snack.currentSnackbarData?.dismiss()
            snack.showSnackbar(text)
        }
    }
    fun task(label: String, failure: String, action: suspend () -> Unit) {
        if (busy != null) return
        busy = label
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(e.localized(failure))
            } catch (_: OutOfMemoryError) {
                message("メモリが不足しています。写真のサイズを確認してください")
            } finally {
                busy = null
            }
        }
    }

    fun add(items: List<Uri>) {
        if (items.isEmpty()) return
        if (queue.size + items.size > 32) message("取り込みは一度に32枚までです")
        queue = (queue + items).distinct().take(32)
        selected = emptySet()
    }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(32)) { add(it) }
    val browse = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { add(it) }

    fun writeTo(destinationUri: Uri?, folder: Boolean) {
        val targets = destination
        destination = emptyList()
        if (destinationUri == null || targets.isEmpty()) return
        task("RAWを書き出しています", "ファイルを保存できませんでした") {
            val failed = withContext(Dispatchers.IO) {
                targets.filter { shot ->
                    runCatching {
                        val uri = if (folder) {
                            val parent = DocumentsContract.buildDocumentUriUsingTree(
                                destinationUri, DocumentsContract.getTreeDocumentId(destinationUri)
                            )
                            checkNotNull(DocumentsContract.createDocument(c.contentResolver, parent, DNG_MIME, shot.rawName))
                        } else destinationUri
                        exportDng(c, shot, uri)
                    }.isFailure
                }
            }
            selected = failed.map { it.id }.toSet()
            if (failed.isEmpty()) message("DNGを${targets.size}枚書き出しました")
            else message("${failed.size}枚の書き出しに失敗しました。保存先の空き容量を確認してください")
        }
    }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DNG_MIME)) {
        writeTo(it, false)
    }
    val saveFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        writeTo(it, true)
    }

    // Deliberately independent of ordinary RAW export. Never restore a stale request.
    var fieldBundle by remember { mutableStateOf<FieldBundle?>(null) }
    val saveBundle = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val request = fieldBundle
        fieldBundle = null
        if (uri != null && request == null) message("選択が失われました。写真を選び直してください")
        if (uri != null && request != null) {
            val failed = "ZIPを保存できませんでした。未完成のファイルが残った場合は削除してください"
            task("確認用ZIPを保存しています", failed) {
                try {
                    withContext(Dispatchers.IO) { request.save(c, uri) { ensureActive() } }
                    selected = emptySet()
                    message("確認用ZIPを保存しました")
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    message(failed)
                }
            }
        }
    }

    fun share(items: List<Shot>, raw: Boolean) {
        task("共有の準備中", "共有できません。保存先や対応アプリを確認してください") {
            val intent = withContext(Dispatchers.IO) { shareIntent(c, items, raw) }
            host.startActivity(intent)
            selected = emptySet()
        }
    }

    fun openDraft(uri: Uri?, shot: Shot?) {
        task("写真を読み込んでいます", "写真を開けません") {
            try {
                draft = withContext(Dispatchers.IO) { readDraft(c, uri, shot, defaultLook) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (uri == null) throw e
                importError = e.localized("この写真を開けません。元の写真を選び直してください")
            } catch (_: OutOfMemoryError) {
                if (uri == null) message("メモリが不足しています") else importError = "写真が大きすぎます"
            }
        }
    }
    fun advance(item: Draft, skipAll: Boolean = false) {
        if (item.original == null) queue = if (skipAll) emptyList() else queue.drop(1)
        draft = null
    }
    fun discard(item: Draft, all: Boolean) {
        task("取り込みを取り消しています", "取り込みを取り消せません") {
            withContext(Dispatchers.IO) { Library.cancel(item.dir) }
            advance(item, all)
        }
    }
    fun save(item: Draft, recipe: Recipe, overwrite: Boolean) {
        task("現像して保存しています", "保存できません。空き容量を確認してください") {
            try {
                if (overwrite) {
                    val updated = withContext(Dispatchers.IO) {
                        Library.overwrite(c, item, recipe)
                        Library.shots(c).toList()
                    }
                    shots = updated
                    detail = item.original?.id
                    advance(item)
                    message("写真を上書きしました")
                } else {
                    val warning = withContext(Dispatchers.IO) {
                        Library.finish(c, item.dir, item.source, recipe)
                    }
                    advance(item)
                    detail = null
                    message(warning ?: "JPEGを「Pictures/KOMA」に保存しました")
                }
            } catch (e: Exception) {
                if (withContext(Dispatchers.IO) { File(item.dir, SaveRecord.RECORD).exists() }) {
                    advance(item)
                    detail = null
                    message("未保存の写真は「最近の撮影」から再試行できます")
                } else throw e
            } finally {
                change++
            }
        }
    }
    fun back() {
        if (busy != null) return
        val active = draft
        when {
            active != null -> discard(active, true)
            detail != null -> detail = null
            selected.isNotEmpty() -> selected = emptySet()
            else -> onBack()
        }
    }
    BackHandler { back() }

    // Reconcile the visible selection and pager by ID before the next composition.
    // A refresh must never retarget a pending delete to another photo.
    fun refresh(updated: List<Shot>) {
        if (shots == updated) return
        val next = GalleryPhotos(updated, rawOnly)
        if (shots != null && detail != null && next.pageOf(detail) == null) {
            detail = GalleryPhotos(shots, rawOnly).afterRemoval(detail, next)
        }
        selected = next.remainingSelection(selected)
        shots = updated
    }
    var mediaChange by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(c) {
        change++
        val handler = Handler(Looper.getMainLooper())
        val reload = Runnable { mediaChange++ }
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                handler.removeCallbacks(reload)
                handler.postDelayed(reload, 250L)
            }
        }
        // Volume-specific events and the aggregate external collection are both
        // used by media providers. Coalesce notifications from multi-photo edits.
        val resolver = c.contentResolver
        val primary = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        for (uri in listOf(primary, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)) {
            runCatching { resolver.registerContentObserver(uri, true, observer) }
        }
        onPauseOrDispose {
            runCatching { resolver.unregisterContentObserver(observer) }
            handler.removeCallbacks(reload)
        }
    }
    LaunchedEffect(change, CaptureQueue.revision, mediaChange) {
        val result = withContext(Dispatchers.IO) { Library.shots(c).toList() to Library.pending(c) }
        refresh(result.first)
        pending = result.second
    }
    LaunchedEffect(photos) {
        if (!photos.loading && page == null) detail = null
    }
    LaunchedEffect(model.requestedLook) {
        model.requestedLook?.let { look ->
            model.requestedLook = null
            // Leaving this composition would cancel gallery work and discard unsaved edits.
            if (busy != null || draft != null || queue.isNotEmpty() || incoming.isNotEmpty() ||
                destination.isNotEmpty() || fieldBundle != null || deletion != null || importError != null) {
                message("今の操作を完了するか、キャンセルしてから撮影できます")
            } else {
                model.look = look
                onBack()
            }
        }
    }
    LaunchedEffect(incoming) {
        if (incoming.isNotEmpty()) {
            add(incoming)
            model.incoming = emptyList()
        }
    }
    LaunchedEffect(queue, draft, busy, importError) {
        if (queue.isNotEmpty() && draft == null && busy == null && importError == null) {
            openDraft(queue.first(), null)
        }
    }

    Box(Modifier.fillMaxSize().background(GalleryBlack).safeDrawingPadding()) {
        val editing = draft
        when {
            editing != null -> key(editing.dir.name) {
                GalleryEditor(
                    editing, if (editing.original == null) queue.size else 1,
                    onCancel = { back() }, onSkip = { discard(editing, false) },
                    onSave = { recipe, overwrite -> save(editing, recipe, overwrite) }
                )
            }
            page != null -> key(photos) {
                GalleryDetail(
                    photos.items, page, change, onPage = { detail = it.id }, onBack = { back() },
                    onEdit = { openDraft(null, it) }, onShare = { share(listOf(it), false) },
                    onExport = { export = listOf(it) },
                    onDelete = { deletion = Deletion(listOf(it)) },
                    onDeleteRaw = { deletion = Deletion(listOf(it), rawOnly = true) }
                )
            }
            else -> GalleryGrid(
                photos, grid, change, pending, selected, onRawOnly = { rawOnly = !rawOnly },
                onMissing = { missing ->
                    // The file can disappear between the batch query and opening the tile.
                    shots?.let { current ->
                        refresh(current.mapNotNull { if (it == missing) it.forGallery(false) else it })
                    }
                },
                onSelect = { selected = it }, onOpen = { detail = it.id }, onBack = { back() },
                onShare = { share(it, false) }, onExport = { export = it },
                onDelete = { deletion = Deletion(it) },
                onPick = {
                    runCatching {
                        choose.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }.onFailure { message("ファイルから写真を選んでください") }
                },
                onFiles = {
                    runCatching { browse.launch(arrayOf("*/*")) }
                        .onFailure { message("ファイル選択画面を開けません") }
                },
                onRetry = {
                    task("保存を再試行しています", "保存できません。空き容量を確認してください") {
                        message(withContext(Dispatchers.IO) { Library.recover(c) } ?: "保存を完了しました")
                        change++
                    }
                }
            )
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
    }
    if (export.isNotEmpty()) {
        RawExportSheet(export, model.developerMode, onClose = { export = emptyList() }, onShare = {
            share(export, true)
            export = emptyList()
        }, onFile = {
            destination = export
            export = emptyList()
            runCatching {
                if (destination.size == 1) saveFile.launch(destination.first().rawName) else saveFolder.launch(null)
            }.onFailure { destination = emptyList(); message("保存先を開けません") }
        }, onBundle = {
            val picked = export.toList()
            export = emptyList()
            if (fieldBundle == null && FieldBundle.eligible(picked)) {
                task("写真を確認しています", "写真が変更されました。選び直してください") {
                    fieldBundle = withContext(Dispatchers.IO) { FieldBundle.prepare(c, picked) { ensureActive() } }
                    runCatching { saveBundle.launch("KOMA-check.zip") }
                        .onFailure { fieldBundle = null; message("保存先を開けません") }
                }
            }
        })
    }
    deletion?.let { request ->
        DeleteDialog(request, onDismiss = { deletion = null }) { includeRaw ->
            deletion = null
            task("削除しています", "写真を削除できませんでした") {
                val before = photos
                val opened = detail
                val targets = request.targets(includeRaw)
                val (failed, remaining) = withContext(Dispatchers.IO) {
                    val failures = mutableSetOf<String>()
                    for (target in targets) {
                        try {
                            Library.delete(c, target.shot, target.jpeg, target.raw)
                        } catch (_: Exception) {
                            failures += target.shot.id
                        }
                    }
                    failures to Library.shots(c).toList()
                }
                shots = remaining
                detail = before.afterRemoval(opened, GalleryPhotos(remaining, rawOnly))
                selected = if (opened == null) GalleryPhotos(remaining, rawOnly).remainingSelection(failed) else emptySet()
                change++
                message(when {
                    failed.isNotEmpty() -> "${failed.size}件の削除を完了できませんでした"
                    request.rawOnly -> "RAWを${targets.size}枚削除しました"
                    request.raw.isNotEmpty() && !includeRaw -> "JPEGを削除しました。原本は「RAWあり」に残っています"
                    else -> "${targets.size}枚削除しました"
                })
            }
        }
    }
    importError?.let { text ->
        AlertDialog(
            onDismissRequest = { queue = emptyList(); importError = null },
            title = { Text("取り込めませんでした") }, text = { Text(text) },
            confirmButton = {
                TextButton(onClick = { queue = queue.drop(1); importError = null }) {
                    Text(if (queue.size > 1) "次の写真へ" else "閉じる")
                }
            },
            dismissButton = if (queue.size > 1) {
                { TextButton(onClick = { queue = emptyList(); importError = null }) { Text("すべて中止") } }
            } else null
        )
    }
    busy?.let { label ->
        Dialog(onDismissRequest = {}) {
            Surface(shape = MaterialTheme.shapes.large, color = GalleryPanel) {
                Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(16.dp))
                    Text(label)
                }
            }
        }
    }
}
