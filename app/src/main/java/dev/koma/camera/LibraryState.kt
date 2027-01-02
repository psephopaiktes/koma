package dev.koma.camera

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Properties

/** A MediaStore row can disappear after the publish call returns but before our
 * process writes DONE. Only an unarmed job is allowed to allocate another row. */
internal enum class SavePhase { QUEUED, WRITING, PUBLISHING, DONE, UNKNOWN }
internal enum class RowState { MISSING, PENDING, PUBLISHED }
internal enum class SaveStep { INSERT, WRITE, COMMIT, FINISH, FREEZE }

internal fun nextStep(phase: SavePhase, row: RowState): SaveStep = when {
    phase == SavePhase.DONE -> SaveStep.FINISH
    phase == SavePhase.UNKNOWN -> SaveStep.FREEZE
    row == RowState.PUBLISHED -> SaveStep.FINISH
    phase == SavePhase.PUBLISHING && row == RowState.MISSING -> SaveStep.FREEZE
    phase == SavePhase.PUBLISHING -> SaveStep.COMMIT
    row == RowState.PENDING -> SaveStep.WRITE
    else -> SaveStep.INSERT
}

internal data class SaveRecord(
    val recipe: Recipe,
    val jpeg: String?,
    val dng: String?,
    val phase: SavePhase = SavePhase.QUEUED,
    val uri: String? = null,
    val usedRaw: Boolean = false,
    val warning: String? = null,
    val rendererRevision: Int? = null
) {
    fun source(dir: File) = Source(jpeg?.let { File(dir, it) }, dng?.let { File(dir, it) })

    /** On recovery either completed input may still be usable. Retention never selects the renderer. */
    fun developmentSource(dir: File): Source {
        fun available(name: String?) = name?.let { File(dir, it) }?.takeIf { it.isFile && it.length() > 0 }
        val inputs = Source(available(jpeg), available(dng))
        val files = listOfNotNull(inputs.jpeg, inputs.dng)
        require(files.isNotEmpty() && files.all { it.length() <= MAX_INPUT }) {
            "撮影ファイルのサイズを確認できません"
        }
        return inputs
    }

    /** The previous checkpoint remains readable until the new one has been synced. */
    fun persist(dir: File, name: String = RECORD) {
        val props = Properties().apply {
            setProperty("look", recipe.look.name)
            setProperty("ratio", recipe.ratio.name)
            setProperty("keepRaw", recipe.keepRaw.toString())
            setProperty("imported", recipe.imported.toString())
            setProperty("ev", recipe.ev.toString())
            setProperty("editEv", recipe.editEv.toString())
            setProperty("crop", recipe.crop.toString())
            recipe.light?.let { light ->
                light.aperture?.let { setProperty("light.aperture", it.toString()) }
                light.seconds?.let { setProperty("light.seconds", it.toString()) }
                light.iso?.let { setProperty("light.iso", it.toString()) }
                light.fired?.let { setProperty("light.fired", it.toString()) }
                light.compensation?.let { setProperty("light.compensation", it.toString()) }
            }
            setProperty("phase", phase.name)
            setProperty("usedRaw", usedRaw.toString())
            uri?.let { setProperty("uri", it) }
            jpeg?.let { setProperty("jpeg", it) }
            dng?.let { setProperty("dng", it) }
            warning?.let { setProperty("warning", it) }
            rendererRevision?.let { setProperty("rendererRevision", it.toString()) }
        }
        val temp = File(dir, "record.tmp")
        FileOutputStream(temp).use {
            props.store(it, null)
            it.fd.sync()
        }
        check(temp.renameTo(File(dir, name))) { "保存状態を記録できません" }
    }

    companion object {
        const val RECORD = "shot.properties"
        const val REQUEST = "capture.properties"

        /** Update the same request used by crash recovery, before either input is committed. */
        fun recordLight(dir: File, light: ShotLight) {
            if (!File(dir, REQUEST).isFile || File(dir, RECORD).exists()) return
            val request = read(dir, REQUEST)
            if (!request.recipe.imported) {
                request.copy(recipe = request.recipe.copy(light = light)).persist(dir, REQUEST)
            }
        }

        fun captureRecipe(dir: File, recipe: Recipe): Recipe {
            if (recipe.imported || !File(dir, REQUEST).isFile) return recipe
            val light = try {
                read(dir, REQUEST).recipe.light
            } catch (_: Exception) {
                null // Missing optional metering must not block a live save.
            }
            return if (light != null) recipe.copy(light = light) else recipe
        }

        /** Only capture files that crossed an atomic rename are eligible. An import
         * has no capture request and must never be implicitly accepted here. */
        fun restoreCapture(dir: File): Boolean {
            if (File(dir, RECORD).exists()) return true
            if (!File(dir, REQUEST).isFile) return false
            val jpeg = File(dir, "capture.jpg").takeIf { it.isFile }?.name
            val dng = File(dir, "capture.dng").takeIf { it.isFile }?.name
            if (jpeg == null && dng == null) return false
            read(dir, REQUEST).copy(jpeg = jpeg, dng = dng).persist(dir)
            return true
        }

        fun read(dir: File, name: String = RECORD): SaveRecord {
            val p = Properties()
            File(dir, name).inputStream().use { p.load(it) }
            fun get(key: String) = checkNotNull(p.getProperty(key))
            fun positive(key: String) = p.getProperty(key)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
            val light = if (p.stringPropertyNames().any { it.startsWith("light.") }) ShotLight(
                positive("light.aperture"), positive("light.seconds"),
                p.getProperty("light.iso")?.toIntOrNull()?.takeIf { it > 0 },
                p.getProperty("light.fired")?.toBooleanStrictOrNull(),
                p.getProperty("light.compensation")?.toFloatOrNull()?.takeIf { it.isFinite() }
            ) else null
            val recipe = Recipe(
                Look.valueOf(get("look")), Ratio.valueOf(get("ratio")), get("keepRaw").toBooleanStrict(),
                get("crop").toFloat(), get("ev").toFloat(), get("imported").toBooleanStrict(),
                get("editEv").toFloat(), light
            )
            return SaveRecord(
                recipe, p.getProperty("jpeg"), p.getProperty("dng"), SavePhase.valueOf(get("phase")),
                p.getProperty("uri"), get("usedRaw").toBooleanStrict(), p.getProperty("warning"),
                p.getProperty("rendererRevision")?.toIntOrNull()?.takeIf { it > 0 }
            )
        }
    }
}

internal const val MAX_INPUT = 256L * 1024 * 1024

/** Never rely on a provider's reported size. */
internal fun copyBounded(input: InputStream, out: OutputStream, limit: Long = MAX_INPUT): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        total += n
        require(n > 0 && total <= limit) { "ファイルが上限を超えています" }
        out.write(buffer, 0, n)
    }
    require(total > 0) { "空のファイルです" }
    return total
}

/** Share upright, baseline KOMA JPEGs losslessly. Drop APP1 (EXIF + XMP), IPTC,
 * comments and trailing data, keeping the color profile. Fail closed on other
 * JPEG layouts instead of leaking a second metadata segment after a scan. */
internal fun writePrivateJpeg(input: InputStream, output: OutputStream) {
    val src = DataInputStream(input.buffered())
    val dst = DataOutputStream(output.buffered())
    val bad = "この形式のJPEGは共有できません"
    require(src.readUnsignedShort() == 0xffd8) { bad }
    dst.writeShort(0xffd8)
    var headerBytes = 2L
    var baseline = false
    while (true) {
        require(src.readUnsignedByte() == 0xff) { bad }
        val marker = src.readUnsignedByte()
        require(marker in 0xc0..0xfe && marker !in 0xd0..0xd9) { bad }
        val length = src.readUnsignedShort()
        headerBytes += 2 + length
        require(length >= 2 && headerBytes <= MAX_INPUT) { bad }
        val payload = ByteArray(length - 2)
        src.readFully(payload)
        if (marker == 0xc0) baseline = true
        val icc = marker == 0xe2 && payload.size >= 14 &&
            String(payload, 0, 12, Charsets.US_ASCII) == "ICC_PROFILE\u0000"
        if (marker !in 0xe0..0xef && marker != 0xfe || icc) {
            dst.writeShort(0xff00 or marker)
            dst.writeShort(length)
            dst.write(payload)
        }
        if (marker == 0xda) break
    }
    require(baseline) { bad }
    var escaped = false
    val buf = ByteArray(65536)
    var consumed = headerBytes
    while (true) {
        val n = src.read(buf)
        consumed += n
        require(n > 0 && consumed <= MAX_INPUT) { bad }
        for (i in 0 until n) {
            val b = buf[i].toInt() and 0xff
            if (escaped && b == 0xd9) {
                dst.write(buf, 0, i + 1)
                dst.flush()
                return
            }
            require(!escaped || b == 0 || b == 0xff || b in 0xd0..0xd7) { bad }
            escaped = b == 0xff
        }
        dst.write(buf, 0, n)
    }
}
