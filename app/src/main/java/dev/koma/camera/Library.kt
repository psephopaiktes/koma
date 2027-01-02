package dev.koma.camera

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.BaseColumns
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns as M
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

internal data class Shot(
    val dir: File, val record: SaveRecord, val raw: File?,
    private val missingJpeg: Boolean = false
) {
    val rawBytes = raw?.length() ?: 0L
    val hasJpeg get() = !missingJpeg && record.uri != null
    val rawAlone get() = record.phase == SavePhase.DONE && !hasJpeg && raw != null
    val id get() = dir.name
    val uri get() = if (hasJpeg) record.uri?.let(Uri::parse) else null

    // A trash restore can make the same URI readable again. Only change this
    // view of a finished shot, never the durable record or recovery inputs.
    fun forGallery(published: Boolean): Shot? = when {
        record.phase != SavePhase.DONE -> this
        published && record.uri != null -> if (missingJpeg) copy(missingJpeg = false) else this
        raw != null -> copy(missingJpeg = true)
        else -> null
    }
    val time get() = id.substringBefore('-').toLong()
    val rawName get() = "KOMA_${id}.dng"
}

private const val MIB = 1024L * 1024L
private const val PATH = "Pictures/KOMA/"
private const val UNKNOWN = "JPEGの公開状態を確認できないため、自動保存を停止しました"
private const val MISSING_RAW = "RAWを取得できなかったため、JPEGのみ保存しました"
private const val STORAGE = "空き容量を増やしてから保存を再試行してください"
private val collection get() = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

private fun File.ensure(): File = apply { check(isDirectory || mkdirs()) { STORAGE } }

object Library {
    private fun work(c: Context) = File(c.noBackupFilesDir, "work").ensure()
    private fun archive(c: Context) = File(c.noBackupFilesDir, "shots").ensure()
    private var initialized = false
    private val capturing = mutableSetOf<File>()

    /** Only once per process, before prepare can create a live uncommitted draft. */
    private fun initialize(c: Context) {
        if (initialized) return
        work(c).listFiles()?.forEach {
            // Leave confirmed inputs in place, even when a corrupt record or a
            // full disk prevents recovery. Each job gets an independent retry.
            if (!canRecover(it)) it.deleteRecursively()
        }
        val yesterday = System.currentTimeMillis() - 86400000L
        File(c.cacheDir, "export").listFiles()?.filter { it.lastModified() < yesterday }?.forEach {
            it.deleteRecursively()
        }
        initialized = true
    }

    fun prepare(context: Context): File = prepare(context, null)

    @Synchronized
    fun prepare(context: Context, recipe: Recipe?): File {
        initialize(context)
        val root = work(context)
        check(root.usableSpace >= 128 * MIB) { STORAGE }
        return File(root, "${System.currentTimeMillis()}-${UUID.randomUUID()}").also {
            check(it.mkdir()) { STORAGE }
            if (recipe != null) {
                SaveRecord(recipe, null, null).persist(it, SaveRecord.REQUEST)
                capturing.add(it)
            }
        }
    }

    @Synchronized
    internal fun cancel(dir: File) {
        capturing.remove(dir)
        if (!File(dir, SaveRecord.RECORD).exists()) dir.deleteRecursively()
    }

    // Never hold the short directory lock during a render, EXIF rewrite or
    // MediaStore I/O. The opposite order (directory -> renderer) is forbidden.
    private val renderer = Any()
    internal fun <T> withRenderer(action: () -> T): T = synchronized(renderer, action)

    internal fun preview(source: Source, recipe: Recipe): Bitmap =
        withRenderer { Render.preview(source, recipe) }

    fun finish(context: Context, dir: File, source: Source, recipe: Recipe): String? = withRenderer {
        try {
            save(context, dir, source, recipe)
        } finally {
            synchronized(this) { capturing.remove(dir) }
        }
    }

    private fun save(context: Context, dir: File, source: Source, recipe: Recipe): String? {
        require(dir.parentFile == work(context) && dir.isDirectory) { "作業フォルダが見つかりません" }
        if (!File(dir, SaveRecord.RECORD).exists()) {
            val inputs = listOfNotNull(source.jpeg, source.dng)
            require(inputs.isNotEmpty() && inputs.all { it.parentFile == dir }) { "入力画像が見つかりません" }
            SaveRecord(SaveRecord.captureRecipe(dir, recipe), source.jpeg?.name, source.dng?.name).persist(dir)
        }
        val warning = try {
            resumeSave(context, dir)
        } catch (e: Exception) {
            if (e.message?.any { it in 'ぁ'..'ヿ' } == true) throw e
            throw IllegalStateException("保存できませんでした。空き容量を確認して再試行してください", e)
        }
        if (warning == null && recipe.keepRaw && source.dng != null) {
            val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("rawWarning", false)) {
                prefs.edit().putBoolean("rawWarning", true).apply()
                return "RAWはアプリ内だけに残ります。アプリを削除する前に書き出してください"
            }
        }
        return warning
    }

    private fun canRecover(dir: File) = File(dir, SaveRecord.RECORD).isFile ||
        (File(dir, SaveRecord.REQUEST).isFile &&
            (File(dir, "capture.jpg").isFile || File(dir, "capture.dng").isFile))

    @Synchronized
    internal fun pending(context: Context) =
        work(context).listFiles().orEmpty().count { it !in capturing && canRecover(it) } +
            edits(context).listFiles().orEmpty().count { it.armed() }

    fun recover(context: Context): String? = withRenderer {
        val interrupted = synchronized(this) {
            initialize(context)
            work(context).listFiles().orEmpty().filter { it !in capturing && canRecover(it) }.sortedBy { it.name }
        }
        var warning: String? = null
        var failures = 0
        synchronized(deletionLock) {
            for (dir in edits(context).listFiles().orEmpty()) {
                try {
                    restoreEdit(context, dir)
                } catch (_: Exception) {
                    failures++
                }
            }
        }
        for (dir in interrupted) {
            try {
                if (!SaveRecord.restoreCapture(dir)) continue
                resumeSave(context, dir)?.let { warning = it }
            } catch (_: Exception) {
                failures++
            } catch (_: OutOfMemoryError) {
                failures++
            }
        }
        if (failures > 0) "未保存の写真が${failures}件あります。最近の撮影から再試行できます" else warning
    }

    private data class Row(val uri: Uri, val state: RowState, val trashed: Boolean)

    /** A null cursor is a provider error, never proof of absence. The name query
     * closes the small crash window between insert and the first URI checkpoint. */
    private fun row(c: Context, id: String, uri: Uri?): Row? {
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            if (uri == null) {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${M.DISPLAY_NAME} LIKE ? AND ${M.OWNER_PACKAGE_NAME}=?")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("%$id%", c.packageName))
            }
        }
        val cols = arrayOf(BaseColumns._ID, M.IS_PENDING, M.DISPLAY_NAME, M.OWNER_PACKAGE_NAME, M.IS_TRASHED)
        val cursor = checkNotNull(c.contentResolver.query(uri ?: collection, cols, args, null)) {
            "端末の写真を確認できません"
        }
        cursor.use {
            if (!it.moveToFirst()) return null
            check(it.getString(3) == c.packageName && it.getString(2)?.contains(id) == true) {
                "保存先を確認できません"
            }
            val state = if (it.getInt(1) == 1 && it.getInt(4) == 0) RowState.PENDING else RowState.PUBLISHED
            return Row(ContentUris.withAppendedId(collection, it.getLong(0)), state, it.getInt(4) != 0)
        }
    }

    private fun insert(c: Context, id: String): Uri {
        val values = ContentValues().apply {
            put(M.DISPLAY_NAME, "KOMA_$id.jpg")
            put(M.MIME_TYPE, "image/jpeg")
            put(M.RELATIVE_PATH, PATH)
            put(M.IS_PENDING, 1)
        }
        return checkNotNull(c.contentResolver.insert(collection, values)) { "写真の保存先を作成できません" }
    }

    private fun verifyJpeg(file: File, recipe: Recipe) {
        require(file.length() in 4..MAX_INPUT) { "現像結果のサイズが不正です" }
        RandomAccessFile(file, "r").use {
            it.seek(file.length() - 2)
            check(it.readUnsignedShort() == 0xffd9) { "JPEGが途中で切れています" }
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        val w = options.outWidth
        val h = options.outHeight
        val a = recipe.ratio.aspect(w >= h)
        check(w > 0 && h > 0 && options.outMimeType == "image/jpeg" &&
            kotlin.math.abs(w - h * a) <= 4f) { "JPEGの寸法を確認できません" }
        val exif = ExifInterface(file)
        check(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) == ExifInterface.ORIENTATION_NORMAL) {
            "JPEGの向きを確認できません"
        }
        options.inJustDecodeBounds = false
        options.inSampleSize = 8
        checkNotNull(BitmapFactory.decodeFile(file.path, options)) { "JPEGを読み戻せません" }.recycle()
    }

    private fun writeChecked(c: Context, uri: Uri, file: File) {
        val hash = MessageDigest.getInstance("SHA-256")
        val expected = file.inputStream().use { src ->
            checkNotNull(c.contentResolver.openOutputStream(uri, "wt")).use { dest ->
                java.security.DigestInputStream(src, hash).copyTo(dest, 65536)
            }
            hash.digest()
        }
        checkNotNull(c.contentResolver.openInputStream(uri)).use { src ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = src.read(buffer)
                if (n < 0) break
                hash.update(buffer, 0, n)
            }
        }
        check(expected.contentEquals(hash.digest())) { "保存した写真の内容が一致しません" }
    }

    private fun resumeSave(c: Context, dir: File): String? {
        var job = SaveRecord.read(dir)
        fun checkpoint(next: SaveRecord) {
            next.persist(dir)
            job = next
        }
        val output = File(dir, "developed.jpg")
        val target = if (job.phase == SavePhase.DONE || job.phase == SavePhase.UNKNOWN) null
            else row(c, dir.name, job.uri?.let(Uri::parse))
        val step = nextStep(job.phase, target?.state ?: RowState.MISSING)
        if (step == SaveStep.FREEZE) {
            // Keep even uncertain inputs private. Do not recreate an externally removed JPEG.
            checkpoint(job.copy(phase = SavePhase.UNKNOWN, warning = UNKNOWN))
        } else if (step != SaveStep.FINISH) {
            if (step == SaveStep.INSERT || step == SaveStep.WRITE) {
                check(dir.usableSpace > 64 * MIB) { STORAGE }
                if (!output.exists()) {
                    val src = job.developmentSource(dir)
                    val temp = File(dir, "developing.jpg")
                    temp.delete()
                    val result = try {
                        Render.develop(src, temp, job.recipe)
                    } catch (_: OutOfMemoryError) {
                        error("現像に必要なメモリが不足しています")
                    }
                    verifyJpeg(temp, job.recipe)
                    RandomAccessFile(temp, "rw").use { it.fd.sync() }
                    checkpoint(job.copy(
                        recipe = job.recipe.copy(light = result.light ?: job.recipe.light),
                        usedRaw = result.usedRaw, warning = result.warning,
                        rendererRevision = RENDERER_REVISION
                    ))
                    check(temp.renameTo(output)) { STORAGE }
                } else verifyJpeg(output, job.recipe)
                val uri = target?.uri ?: insert(c, dir.name)
                checkpoint(job.copy(phase = SavePhase.WRITING, uri = uri.toString()))
                writeChecked(c, uri, output)
                checkpoint(job.copy(phase = SavePhase.PUBLISHING))
            }
            val uri = Uri.parse(checkNotNull(job.uri))
            val values = ContentValues().apply { put(M.IS_PENDING, 0) }
            check(c.contentResolver.update(uri, values, null, null) == 1) { "写真を公開できません" }
            check(row(c, dir.name, uri)?.state == RowState.PUBLISHED) { "写真の公開を確認できません" }
        }
        if (job.phase != SavePhase.UNKNOWN) {
            // Only a confirmed JPEG permits discarding working inputs. Keep usedRaw
            // independently of the retained file, including after a crash during cleanup.
            val keep = job.source(dir).dng?.takeIf { job.recipe.keepRaw && it.isFile && it.length() > 0 }
            checkpoint(job.copy(
                phase = SavePhase.DONE, uri = job.uri ?: target?.uri?.toString(),
                jpeg = null, dng = keep?.name,
                warning = if (job.recipe.keepRaw && keep == null) MISSING_RAW else job.warning
            ))
            dir.listFiles()?.filter { it.name != SaveRecord.RECORD && it != keep }?.forEach {
                check(it.delete()) { "作業画像を整理できません" }
            }
        }
        check(dir.renameTo(File(archive(c), dir.name))) { "保存の記録を整理できません" }
        return job.warning
    }

    // Only a published KOMA JPEG is editable in place. No import URI is ever a
    // write target. Revalidate ownership even on crash recovery.
    private fun editUri(c: Context, shot: Shot): Uri? {
        val uri = shot.uri ?: return null
        val archiveDir = File(archive(c), shot.id)
        if (shot.record.phase != SavePhase.DONE || shot.dir != archiveDir ||
            archiveDir.canonicalFile != File(archive(c).canonicalFile, shot.id) ||
            ContentUris.withAppendedId(collection, ContentUris.parseId(uri)) != uri) return null
        val projection = arrayOf(M.OWNER_PACKAGE_NAME, M.DISPLAY_NAME, M.RELATIVE_PATH, M.MIME_TYPE,
            M.IS_PENDING, M.IS_TRASHED)
        return c.contentResolver.query(uri, projection, null, null, null)?.use {
            if (it.moveToFirst() && it.getString(0) == c.packageName &&
                it.getString(1) == "KOMA_${shot.id}.jpg" && it.getString(2) == PATH &&
                it.getString(3) == "image/jpeg" && it.getInt(4) == 0 && it.getInt(5) == 0) uri else null
        }
    }

    /** Verify the selected private archive without holding a lock during provider I/O. */
    internal fun bundleOriginal(c: Context, shot: Shot): File = synchronized(deletionLock) {
        val root = archive(c)
        val dir = File(root, shot.id)
        check(shot.dir == dir && dir.canonicalFile == File(root.canonicalFile, shot.id))
        check(!File(edits(c), shot.id).armed())
        val record = SaveRecord.read(dir)
        check(record == shot.record && record.phase == SavePhase.DONE && record.recipe.keepRaw)
        val name = checkNotNull(record.dng)
        check(name == "capture.dng" || name == "input")
        val file = File(dir, name)
        check(file == shot.raw && file.canonicalFile == File(dir.canonicalFile, name))
        check(file.isFile && shot.rawBytes in 1..MAX_INPUT && file.length() == shot.rawBytes)
        file
    }

    // MediaStore can advance GENERATION_MODIFIED during a delayed scan even
    // when no pixel or EXIF changed. The JPEG bytes are the edit precondition.
    internal fun editDigest(c: Context, shot: Shot, onChunk: (Int) -> Unit = {}): ByteArray? {
        val uri = editUri(c, shot) ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        checkNotNull(c.contentResolver.openInputStream(uri)).use { input ->
            val buffer = ByteArray(65536)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n == -1) break
                total += n
                check(n > 0 && total <= MAX_INPUT)
                onChunk(n)
                digest.update(buffer, 0, n)
            }
            check(total >= 4)
        }
        return digest.digest()
    }

    private fun edits(c: Context) = File(c.noBackupFilesDir, "edits")
    private fun File.armed() = File(this, SaveRecord.RECORD).isFile

    // The presence of a record in edits/<shot-id>/ means restore the previous
    // JPEG and recipe together. The rollback copy is outside disposable drafts.
    private fun restoreEdit(c: Context, undo: File) {
        if (undo.armed()) {
            val record = SaveRecord.read(undo)
            val dir = File(archive(c), undo.name)
            val shot = Shot(dir, record, null)
            check(SaveRecord.read(dir).uri == record.uri && editUri(c, shot) != null)
            val backup = File(undo, "before.jpg")
            check(backup.length() in 4..MAX_INPUT)
            writeChecked(c, checkNotNull(shot.uri), backup)
            record.persist(dir)
            check(File(undo, SaveRecord.RECORD).delete())
        }
        undo.deleteRecursively()
    }

    internal fun overwrite(c: Context, item: Draft, recipe: Recipe): Unit = withRenderer {
        synchronized(deletionLock) {
            val shot = checkNotNull(item.original)
            val uri = checkNotNull(shot.uri)
            check(item.canOverwrite && item.dir.parentFile == work(c) && !item.dir.armed())
            val expected = checkNotNull(item.jpegDigest)
            val changed = "写真が変更されました。開き直すか、別で保存してください"
            check(SaveRecord.read(shot.dir) == shot.record && editUri(c, shot) == uri) { changed }
            val undo = File(edits(c).ensure(), shot.id)
            check(!undo.armed()) { "前の編集を復旧してからやり直してください" }
            undo.ensure()
            val original = File(undo, "before.jpg")
            val output = File(item.dir, "edited.jpg")
            val commit = File(undo, SaveRecord.RECORD)
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                checkNotNull(c.contentResolver.openInputStream(uri)).use { input ->
                    original.outputStream().use { dest ->
                        val bytes = java.security.DigestInputStream(input, digest)
                        check(copyBounded(bytes, dest, minOf(MAX_INPUT, undo.usableSpace - 64 * MIB)) >= 4)
                        dest.fd.sync()
                    }
                }
                check(expected.contentEquals(digest.digest())) { changed }
                // Preserve the JPEG's camera EXIF even if the DNG lacks an ExifIFD.
                // Only the explicitly selected input is eligible for development.
                val result = Render.develop(item.source, output, recipe, exifSource = original)
                verifyJpeg(output, recipe)
                val next = shot.record.copy(
                    recipe = recipe.copy(keepRaw = shot.record.recipe.keepRaw,
                        light = result.light ?: recipe.light ?: shot.record.recipe.light),
                    rendererRevision = RENDERER_REVISION,
                    usedRaw = result.usedRaw, warning = result.warning
                )
                check(SaveRecord.read(shot.dir) == shot.record &&
                    expected.contentEquals(editDigest(c, shot))) { changed }
                shot.record.persist(undo)
                writeChecked(c, uri, output)
                next.persist(shot.dir)
                check(commit.delete())
            } finally {
                // On failure retain the editor draft for a retry or Save As.
                // An interrupted rollback keeps its marker for startup recovery.
                restoreEdit(c, undo)
                output.delete()
            }
            cancel(item.dir)
        }
    }

    /** Delete only the published copy of a confirmed shot. Never follow an import
     * URI or a changed MediaStore row. The same constraints apply at mutation time. */
    private fun removePublished(c: Context, shot: Shot) {
        val uri = checkNotNull(shot.uri)
        check(ContentUris.withAppendedId(collection, ContentUris.parseId(uri)) == uri)
        val target = row(c, shot.id, uri) ?: return // already removed outside KOMA
        check(target.uri == uri && target.state == RowState.PUBLISHED)
        if (target.trashed) return // Never empty the system trash.
        val selection = "${M.DISPLAY_NAME}=? AND ${M.OWNER_PACKAGE_NAME}=? AND ${M.MIME_TYPE}=? " +
            "AND ${M.RELATIVE_PATH}=? AND ${M.IS_PENDING}=0 AND ${M.IS_TRASHED}=0"
        val args = arrayOf("KOMA_${shot.id}.jpg", c.packageName, "image/jpeg", PATH)
        check(c.contentResolver.delete(uri, selection, args) == 1)
    }

    private val deletionLock = Any()

    /** A stale confirmation must not act on a different record. Finish JPEG
     * removal first so that a provider error never destroys a retained RAW. */
    internal fun delete(c: Context, shot: Shot, jpeg: Boolean, raw: Boolean): Unit = synchronized(deletionLock) {
        val root = archive(c)
        val dir = File(root, shot.id)
        check(dir == shot.dir && dir.canonicalFile == File(root.canonicalFile, shot.id))
        check(!File(edits(c), shot.id).armed()) { "前の編集を復旧してからやり直してください" }
        val current = SaveRecord.read(dir)
        check(current == shot.record && current.phase == SavePhase.DONE && (jpeg || raw))
        val original = current.source(dir).dng
        if (original != null) {
            check(current.recipe.keepRaw && original.parentFile == dir && original.canonicalFile == File(dir.canonicalFile, original.name) &&
                original.name in setOf("capture.dng", "input"))
        }
        if (raw) check(shot.raw != null && shot.raw == original && current.recipe.keepRaw)
        if (jpeg) removePublished(c, shot)
        if (raw && original != null && original.exists()) check(original.delete())

        val remaining = current.copy(
            uri = if (jpeg) null else current.uri,
            dng = if (raw) null else current.dng
        )
        if (remaining.uri == null && remaining.dng == null) {
            check(File(dir, SaveRecord.RECORD).delete())
            dir.delete() // Never recursively delete unknown files.
        } else remaining.persist(dir)
    }

    private fun records(context: Context): Sequence<Shot> =
        archive(context).listFiles().orEmpty().sortedByDescending { it.name }.asSequence().mapNotNull { dir ->
            runCatching {
                val record = SaveRecord.read(dir)
                val raw = record.source(dir).dng?.takeIf { record.recipe.keepRaw && it.isFile && it.length() > 0L }
                Shot(dir, record, raw)
            }.getOrNull()
        }

    /** Read only the MediaStore rows referenced by this batch of archived shots.
     * Match owner and name too: recycled IDs must not expose unrelated photos.
     * A provider failure falls back to individual checks, never archive cleanup. */
    private fun publishedNames(c: Context, batch: List<Shot>): Map<String, String> {
        val ids = batch.mapNotNull { shot ->
            if (shot.record.phase != SavePhase.DONE) null
            else shot.uri?.lastPathSegment?.toLongOrNull()?.toString()
        }
        if (ids.isEmpty()) return emptyMap()
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_EXCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${BaseColumns._ID} IN (${ids.joinToString(",") { "?" }})")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, ids.toTypedArray())
        }
        val columns = arrayOf(BaseColumns._ID, M.DISPLAY_NAME, M.OWNER_PACKAGE_NAME, M.IS_PENDING, M.IS_TRASHED)
        val result = hashMapOf<String, String>()
        checkNotNull(c.contentResolver.query(collection, columns, args, null)).use { rows ->
            while (rows.moveToNext()) {
                if (rows.getString(2) != c.packageName || rows.getInt(3) != 0 || rows.getInt(4) != 0) continue
                val name = rows.getString(1) ?: continue
                val uri = ContentUris.withAppendedId(collection, rows.getLong(0))
                result[uri.toString()] = name
            }
        }
        return result
    }

    internal fun shots(context: Context): Sequence<Shot> =
        records(context).chunked(200).flatMap { batch ->
            val names = runCatching { publishedNames(context, batch) }.getOrNull()
            batch.mapNotNull { shot ->
                val published = if (names == null) visible(context, shot) else
                    names[shot.record.uri]?.contains(shot.id) == true
                shot.forGallery(published)
            }
        }

    internal fun visible(context: Context, shot: Shot): Boolean = runCatching {
        val uri = shot.uri ?: return false
        val target = row(context, shot.id, uri) ?: return false
        shot.record.phase == SavePhase.DONE && target.state == RowState.PUBLISHED && !target.trashed &&
            context.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true
    }.getOrDefault(false)
}

internal fun thumb(c: Context, shot: Shot, size: Int): Bitmap? = try {
    if (shot.uri == null || shot.record.phase != SavePhase.DONE) null else
        c.contentResolver.loadThumbnail(checkNotNull(shot.uri), Size(size, size), null)
} catch (_: Exception) { null }

// Providers may serve a small cached thumbnail even when a larger size is
// requested. Decode the published JPEG for judging color and detail in the pager.
internal fun detailBitmap(c: Context, shot: Shot): Bitmap? {
    val uri = shot.uri ?: return null
    if (shot.record.phase != SavePhase.DONE) return null
    return try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val edge = maxOf(w, h)
            if (edge > 2048) decoder.setTargetSize(
                (2048L * w / edge).toInt().coerceAtLeast(1),
                (2048L * h / edge).toInt().coerceAtLeast(1)
            )
        }
    } catch (_: Exception) {
        thumb(c, shot, 1500)
    } catch (_: OutOfMemoryError) {
        null
    }
}

suspend fun latestThumb(context: Context): Bitmap? = Library.shots(context)
    .filterNot { it.rawAlone }.take(16).firstNotNullOfOrNull {
        if (Library.visible(context, it)) thumb(context, it, 192) else null
    }
