package dev.koma.camera

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** TIFF FillOrder 1 stores non-byte-aligned samples MSB first. Each row starts on a byte boundary. */
internal class DngPacked(private val bits: Int, private val width: Int) {
    init {
        require(bits == 10 || bits == 12 || bits == 14)
        require(width in 1..16384)
    }

    val rowBytes = (width * bits + 7) / 8
    private val row = ByteArray(rowBytes)
    private val mask = (1 shl bits) - 1

    fun line(input: RandomAccessFile, rowStart: Long, left: Int, output: ByteArray): ByteBuffer {
        require(output.isNotEmpty() && output.size % 2 == 0)
        val count = output.size / 2
        require(left >= 0 && left <= width - count)
        require(rowStart >= 0 && rowStart <= Long.MAX_VALUE - rowBytes)
        input.seek(rowStart)
        input.readFully(row)

        val start = left * bits
        var index = start / 8
        // The high bits of the first fetched byte may belong to the previous pixel.
        var available = -(start % 8)
        var window = 0
        var dst = 0
        repeat(count) {
            while (available < bits) {
                window = (window shl 8) or (row[index++].toInt() and 255)
                available += 8
            }
            available -= bits
            val sample = (window ushr available) and mask
            output[dst++] = sample.toByte()
            output[dst++] = (sample ushr 8).toByte()
        }
        return ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN)
    }
}
