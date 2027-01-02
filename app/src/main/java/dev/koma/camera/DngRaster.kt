package dev.koma.camera

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** DNG storage coordinates are independent of the active area and the chosen crop. */
internal class DngRaster(
    private val input: RandomAccessFile, private val order: ByteOrder,
    private val width: Int, private val height: Int,
    private val bits: Int, private val compression: Int,
    private val tileWidth: Int, private val tileHeight: Int, private val tiled: Boolean,
    private val offsets: IntArray, private val lengths: IntArray
) {
    private val columns: Int
    private val packed = if (compression == 1 && bits != 16) DngPacked(bits, width) else null
    private val rowBytes = packed?.rowBytes ?: width * 2
    private fun blockHeight(top: Int) = if (tiled) tileHeight else minOf(tileHeight, height - top)

    init {
        checkImageSize(width, height)
        require(tileWidth in 1..16384 && tileHeight in 1..16384)
        require(compression == 7 || (compression == 1 && !tiled))
        columns = (width - 1) / tileWidth + 1
        val count = columns * ((height - 1) / tileHeight + 1)
        require(columns <= 128 && count in 1..65536)
        require(offsets.size == count && lengths.size == count)
        val size = input.length()
        var total = 0L
        for (i in offsets.indices) {
            require(offsets[i] >= 8 && lengths[i] > 0 && offsets[i].toLong() + lengths[i] <= size)
            total += lengths[i]
            if (compression == 1) {
                val required = rowBytes * blockHeight(i * tileHeight)
                require(lengths[i] >= required && (packed == null || lengths[i] == required))
            }
        }
        require(total <= size)
    }

    // Interleave a horizontal band of SOF3 decoders. A rolling window covers the
    // demosaic halo (y-3..y+3) without decoding entire tiles or re-seeking per pixel.
    private val rows = if (compression == 7) Array(8) { ShortArray(columns * tileWidth) } else emptyArray()
    private val indices = IntArray(rows.size) { -1 }
    private var next = 0
    private var decoders = if (compression == 7) band(0) else emptyArray()

    private fun band(top: Int) = Array(columns) { col ->
        val index = top / tileHeight * columns + col
        DngLossless(input, offsets[index].toLong(), lengths[index], tileWidth, blockHeight(top), bits)
    }

    private fun decoded(y: Int): ShortArray {
        val slot = y % rows.size
        if (indices[slot] == y) return rows[slot]
        val top = y / tileHeight * tileHeight
        if (next > y || next < top || (next == top && top > 0)) {
            // A crop can start several tile rows below the top.
            next = top
            decoders = band(top)
        }
        while (next <= y) {
            val i = next % rows.size
            for (col in decoders.indices) decoders[col].readRow(rows[i], col * tileWidth)
            indices[i] = next++
        }
        return rows[slot]
    }

    fun line(y: Int, left: Int, buffer: ByteArray): ByteBuffer {
        require(y in 0 until height && buffer.isNotEmpty() && buffer.size % 2 == 0)
        require(left in 0..width - buffer.size / 2)
        if (compression == 7) {
            val dest = ByteBuffer.wrap(buffer).order(ByteOrder.nativeOrder())
            dest.asShortBuffer().put(decoded(y), left, buffer.size / 2)
            return dest
        }
        val start = offsets[y / tileHeight].toLong() + (y % tileHeight) * rowBytes
        if (packed != null) return packed.line(input, start, left, buffer)
        input.seek(start + left * 2L)
        input.readFully(buffer)
        return ByteBuffer.wrap(buffer).order(order)
    }
}
