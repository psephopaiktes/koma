// This product includes DNG technology under license by Adobe.
package dev.koma.camera

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt


internal fun checkImageSize(width: Int, height: Int) {
    require(width in 1..16384 && height in 1..16384 && width.toLong() * height <= 100_000_000) {
        "写真の寸法が対応範囲外です"
    }
}

internal data class Area(val x: Int, val y: Int, val width: Int, val height: Int)

// Camera2 can place capture tags directly in the TIFF image directory (TIFF/EP).
// AndroidX ExifInterface expects these fields in a separate ExifIFD.
internal data class DngExposure(
    val taken: String?, val iso: Int?, val seconds: Double?, val aperture: Double?,
    val focalLength: String?, val equivalent: Int?, val flash: Int? = null
)

// Classic TIFF Bayer, uncompressed strips or lossless JPEG tiles/strips.
// Never treat IFD0's embedded JPEG as the original image.
internal class Dng(private val input: RandomAccessFile) {
    private val size = input.length().also { require(it in 8..MAX_INPUT) }
    private val order = when (input.readUnsignedShort()) {
        0x4949 -> ByteOrder.LITTLE_ENDIAN
        0x4d4d -> ByteOrder.BIG_ENDIAN
        else -> error("TIFFヘッダーがありません")
    }

    private fun read(offset: Int, bytes: Int): ByteBuffer {
        require(offset >= 0 && bytes in 0..1_048_576 && offset.toLong() + bytes <= size)
        input.seek(offset.toLong())
        return ByteBuffer.wrap(ByteArray(bytes).also { input.readFully(it) }).order(order)
    }

    private fun ByteBuffer.shortValue() = short.toInt() and 65535
    private fun ByteBuffer.unsigned() = int.toLong() and 0xffff_ffffL

    private inner class Entry(val type: Int, val count: Int, val word: Int, val location: Int) {
        fun buffer(maxCount: Int): ByteBuffer {
            require(count in 1..maxCount)
            val bytes = count * when (type) {
                1, 2, 7 -> 1
                3 -> 2
                4, 9, 11, 13 -> 4
                5, 10, 12 -> 8
                else -> error("TIFFの値の形式に未対応です")
            }
            return read(if (bytes <= 4) location else word, bytes)
        }

        fun values(limit: Int): DoubleArray {
            val b = buffer(limit)
            return DoubleArray(count) {
                when (type) {
                    1, 7 -> (b.get().toInt() and 255).toDouble()
                    3 -> b.shortValue().toDouble()
                    4, 13 -> b.unsigned().toDouble()
                    5 -> b.unsigned().toDouble() / b.unsigned()
                    9 -> b.int.toDouble()
                    10 -> b.int.toDouble() / b.int
                    11 -> b.float.toDouble()
                    12 -> b.double
                    else -> error("DNGの数値が読み取れません")
                }.also { require(it.isFinite()) }
            }
        }

        fun ints(limit: Int) = values(limit).let { values ->
            IntArray(count) { values[it].toInt().also { n -> require(values[it] == n.toDouble()) } }
        }
    }

    private val seen = mutableSetOf<Int>()
    private inner class Directory(at: Int) {
        val entries = HashMap<Int, Entry>()
        val next: Int

        init {
            require(at >= 8 && seen.size < 16 && seen.add(at))
            val count = read(at, 2).shortValue().also { require(it <= 1024) }
            val dir = read(at + 2, count * 12 + 4)
            repeat(count) {
                val tag = dir.shortValue()
                val type = dir.shortValue()
                val n = dir.int
                val field = at + 2 + dir.position()
                entries[tag] = Entry(type, n, dir.int, field)
            }
            next = dir.int
        }

        fun number(tag: Int, default: Int = -1): Int = entries[tag]?.ints(1)?.single() ?: default
        fun bayer() = number(262) == 32803 && number(254, 0) and 1 == 0
    }

    private val header = read(2, 6).also { require(it.shortValue() == 42) }
    private val root = Directory(header.int)

    private fun findRaw(): Directory {
        require(root.entries[50706]?.ints(4)?.first() == 1)
        if (root.bayer()) return root
        root.entries[330]?.ints(12)?.forEach { offset ->
            val child = Directory(offset)
            if (child.bayer()) return child
        }
        var at = root.next
        while (at != 0) {
            val child = Directory(at)
            if (child.bayer()) return child
            at = child.next
        }
        error("Bayer配列のDNGが必要です")
    }

    private val raw = findRaw()

    private fun tag(id: Int) = raw.entries[id] ?: root.entries[id]
    private fun values(id: Int, count: Int) = tag(id)?.values(count)?.also { require(it.size == count) }
    private fun ints(id: Int, count: Int) = tag(id)?.ints(count)?.also { require(it.size == count) }

    fun exposureTags(): DngExposure {
        // Invalid optional metadata must not affect decoding of a valid mosaic.
        fun positive(id: Int) = runCatching { values(id, 1)?.single()?.takeIf { it > 0 } }.getOrNull()
        fun integer(id: Int) = runCatching { ints(id, 1)?.single()?.takeIf { it in 1..65535 } }.getOrNull()
        val taken = runCatching {
            tag(36867)?.takeIf { it.type == 2 && it.count in 19..20 }?.buffer(20)?.let { b ->
                String(ByteArray(19).also { b.get(it) }, Charsets.US_ASCII)
                    .takeIf { it.matches(Regex("""[0-9]{4}:[0-9]{2}:[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}""")) }
            }
        }.getOrNull()
        val focal = runCatching {
            tag(37386)?.takeIf { it.type == 5 }?.buffer(1)?.let { b ->
                val numerator = b.unsigned()
                val denominator = b.unsigned()
                if (numerator > 0 && denominator > 0) "$numerator/$denominator" else null
            }
        }.getOrNull()
        val flash = runCatching { ints(37385, 1)?.single()?.takeIf { it in 0..127 } }.getOrNull()
        return DngExposure(taken, integer(34855), positive(33434), positive(33437), focal, integer(41989), flash)
    }

    private val bits = raw.number(258)
    private val compression = raw.number(259, 1)
    private val tiled = 324 in raw.entries
    val width = raw.number(256)
    val height = raw.number(257)
    val orientation = root.number(274, raw.number(274, 1)).let { if (it == 0) 1 else it }

    init {
        checkImageSize(width, height)
        require(width >= 8 && height >= 8 && orientation in 1..8)
        require(bits == 10 || bits == 12 || bits == 14 || bits == 16)
        require(compression == 1 || compression == 7)
        require(raw.number(277, 1) == 1)
        require(raw.number(339, 1) == 1 && raw.number(317, 1) == 1 && raw.number(266, 1) == 1)
        require(ints(33421, 2).contentEquals(intArrayOf(2, 2)) && raw.number(50711, 1) == 1)
        require(values(50718, 2)?.all { it == 1.0 } != false)
        require(tag(50715) == null && tag(50716) == null) // No per-row/column black deltas.
    }

    val active = (ints(50829, 4) ?: intArrayOf(0, 0, height, width)).let { (top, left, bottom, right) ->
        require(left in 0..width - 8 && top in 0..height - 8)
        require(bottom in top + 8..height && right in left + 8..width)
        Area(left, top, right - left, bottom - top)
    }
    val crop: Area
    val cfa: IntArray
    val black: FloatArray
    val white = ints(50717, 1)?.single() ?: ((1 shl bits) - 1)
    val linear = tag(50712)?.ints(65536)?.also { lut ->
        require(lut.all { it in 0..65535 })
    }
    val color: DngColor
    val exposure = (values(50730, 1)?.single() ?: 0.0).coerceIn(-4.0, 4.0)
    val noise = try {
        tag(51041)?.values(8)?.takeIf { it.size >= 2 && it.all { n -> n in 0.0..1.0 } }
    } catch (_: IllegalArgumentException) {
        null // Invalid optional NoiseProfile. Use DngBayer's default noise estimate.
    }
    val maps = mutableListOf<GainMap>()

    private val raster: DngRaster

    init {
        val start = values(50719, 2) ?: doubleArrayOf(0.0, 0.0)
        val extent = values(50720, 2) ?: doubleArrayOf(active.width.toDouble(), active.height.toDouble())
        val x = start[0].roundToInt()
        val y = start[1].roundToInt()
        val w = extent[0].roundToInt()
        val h = extent[1].roundToInt()
        require(w in 4..active.width && h in 4..active.height)
        require(x in 0..active.width - w && y in 0..active.height - h)
        crop = Area(active.x + x, active.y + y, w, h)

        val planes = ints(50710, 3) ?: intArrayOf(0, 1, 2)
        require(planes.contentEquals(intArrayOf(0, 1, 2)))
        cfa = requireNotNull(ints(33422, 4))
        require(cfa.sorted() == listOf(0, 1, 1, 2) && cfa[0] + cfa[3] == 2)

        val repeat = ints(50713, 2) ?: intArrayOf(1, 1)
        require(repeat.all { it in 1..2 })
        val levels = values(50714, repeat[0] * repeat[1]) ?: doubleArrayOf(0.0)
        require(white in 1..65535 && levels.all { it >= 0 && it < white })
        black = FloatArray(4) { levels[(it / 2 % repeat[0] * repeat[1] + it % repeat[1]) % levels.size].toFloat() }
        color = DngColor(::values)

        val tileWidth = if (tiled) raw.number(322) else width
        val tileHeight = if (tiled) raw.number(323) else
            (raw.entries[278]?.values(1)?.single() ?: height.toDouble())
                .coerceAtMost(height.toDouble()).toInt()
        val offsets = requireNotNull(raw.entries[if (tiled) 324 else 273]).ints(65536)
        val lengths = requireNotNull(raw.entries[if (tiled) 325 else 279]).ints(65536)
        raster = DngRaster(input, order, width, height, bits, compression, tileWidth, tileHeight,
            tiled, offsets, lengths)
        for (id in intArrayOf(51008, 51009, 51022)) {
            val data = tag(id)?.buffer(1_048_576)?.order(ByteOrder.BIG_ENDIAN) ?: continue
            val count = data.int.also { require(it in 0..128) }
            // Camera2 writes one optional map per Bayer site. Applying just
            // three after rejecting a bad fourth would introduce a color cast.
            val optionalMaps = mutableListOf<GainMap>()
            var skipOptionalMaps = false
            repeat(count) {
                val opcode = data.int
                val version = data.int
                val flags = data.int
                val len = data.int
                require(len in 0..data.remaining())
                val end = data.position() + len
                val optional = flags and 1 != 0
                if (id == 51009 && opcode == 9) {
                    try {
                        require(version in 0..0x01060000 && maps.size < 4)
                        val map = GainMap(data.slice().apply { limit(len) })
                        if (optional) optionalMaps += map else maps += map
                    } catch (e: IllegalArgumentException) {
                        if (!optional) throw e
                        skipOptionalMaps = true
                    }
                } else {
                    require(optional) { "必須のDNG補正に対応していません" }
                }
                data.position(end)
            }
            if (!skipOptionalMaps && maps.size + optionalMaps.size <= 4) maps += optionalMaps
        }
    }

    fun line(y: Int, left: Int, buffer: ByteArray): ByteBuffer = raster.line(y, left, buffer)
}

// GainMap opcode in OpcodeList2. Its payload is big-endian even in little-endian TIFFs.
internal class GainMap(data: ByteBuffer) {
    init {
        require(data.remaining() >= 76) // 11 integers and 4 doubles precede the samples.
    }
    private val top = data.int
    private val left = data.int
    private val bottom = data.int
    private val right = data.int
    private val plane = data.int
    private val planes = data.int
    private val dy = data.int
    private val dx = data.int
    private val rows = data.int
    private val cols = data.int
    private val stepY = data.double
    private val stepX = data.double
    private val y0 = data.double
    private val x0 = data.double
    private val gains: FloatArray

    init {
        require(plane == 0 && planes == 1 && data.int == 1 && dy in 1..2 && dx in 1..2)
        require(top in 0..16384 && left in 0..16384 && bottom > top && right > left)
        require(rows in 1..256 && cols in 1..256)
        require(data.remaining() == rows * cols * 4)
        require(stepX in 1e-8..10.0 && stepY in 1e-8..10.0 && x0 in -2.0..2.0 && y0 in -2.0..2.0)
        gains = FloatArray(rows * cols) { data.float.also { require(it in 0.01f..32f) } }
    }

    fun correct(row: FloatArray, y: Int, x: Int, area: Area, variance: FloatArray? = null) {
        // OpcodeList2 rectangles are relative to ActiveArea, not the sensor buffer.
        val localY = y - area.y
        val localX = x - area.x
        if (localY !in top until bottom || (localY - top) % dy != 0) return
        val v = (((localY + 0.5) / area.height - y0) / stepY).coerceIn(0.0, rows - 1.0)
        val a = v.toInt() * cols
        val b = minOf(a + cols, (rows - 1) * cols)
        val fy = (v - v.toInt()).toFloat()
        var p = maxOf(localX, left)
        if ((p - left) % dx != 0) p++
        while (p < minOf(localX + row.size, right)) {
            val u = (((p + 0.5) / area.width - x0) / stepX).coerceIn(0.0, cols - 1.0)
            val i = u.toInt()
            val j = minOf(i + 1, cols - 1)
            val fx = (u - i).toFloat()
            val upper = gains[a + i] + fx * (gains[a + j] - gains[a + i])
            val lower = gains[b + i] + fx * (gains[b + j] - gains[b + i])
            val gain = upper + fy * (lower - upper)
            row[p - localX] *= gain
            if (variance != null) variance[p - localX] *= gain * gain
            p += dx
        }
    }
}
