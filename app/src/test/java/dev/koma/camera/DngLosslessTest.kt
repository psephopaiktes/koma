package dev.koma.camera

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DngLosslessTest {
    @get:Rule val tmp = TemporaryFolder()

    // Encode known differences, not pixel values: the fixture never uses a predictor.
    // The second table assigns the same symbols in reverse order using long codes.
    private fun frame(
        width: Int, height: Int, differences: IntArray, channels: Int = 1,
        precision: Int = 16, predictor: Int = 1, restart: Boolean = false, point: Int = 0
    ): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        fun marker(id: Int, size: Int) {
            out.writeShort(0xff00 + id)
            out.writeShort(size + 2)
        }
        out.writeShort(0xffd8)
        marker(0xc3, 6 + channels * 3)
        out.writeByte(precision)
        out.writeShort(height)
        out.writeShort(width / channels)
        out.writeByte(channels)
        repeat(channels) { out.writeByte(it); out.writeShort(0x1100) }
        val nt = minOf(2, channels)
        marker(0xc4, 34 * nt)
        repeat(nt) { t ->
            out.writeByte(t)
            for (i in 1..16) out.writeByte(if (i == 5 + 5 * t) 17 else 0)
            repeat(17) { out.writeByte(if (t == 0) it else 16 - it) }
        }
        if (restart) {
            marker(0xdd, 2)
            out.writeShort(width / channels)
        }
        marker(0xda, 4 + 2 * channels)
        out.writeByte(channels)
        repeat(channels) { out.writeByte(it); out.writeByte((it % 2) shl 4) }
        out.writeByte(predictor)
        out.writeByte(0)
        out.writeByte(point)
        var used = 0
        var value = 0
        fun put(code: Int, n: Int) {
            for (k in n - 1 downTo 0) {
                value = (value shl 1) or ((code ushr k) and 1)
                if (++used == 8) {
                    out.writeByte(value)
                    if (value == 255) out.writeByte(0)
                    used = 0
                    value = 0
                }
            }
        }
        repeat(width * height) { i ->
            if (restart && i > 0 && i % width == 0) {
                put(-1, (8 - used) % 8)
                out.writeShort(0xffd0 + (i / width - 1) % 8)
            }
            val delta = differences[i % differences.size]
            val n = 32 - Integer.numberOfLeadingZeros(kotlin.math.abs(delta))
            if (i % channels % 2 == 0) put(n, 5) else put(16 - n, 10)
            if (n < 16) put(if (delta < 0) delta - 1 else delta, n)
        }
        put(-1, (8 - used) % 8)
        out.writeShort(0xffd9)
        return bytes.toByteArray()
    }

    private fun <T> decode(data: ByteArray, test: (RandomAccessFile) -> T): T =
        RandomAccessFile(tmp.newFile().apply { writeBytes(data) }, "r").use(test)

    @Test fun sevenPredictorsAndPointTransform() {
        val expected = listOf(
            listOf(128,131,126,132,131,133,126,137,172),
            listOf(128,131,126,132,130,128,126,141,163),
            listOf(128,131,126,132,127,133,126,143,162),
            listOf(128,131,126,132,134,131,126,139,171),
            listOf(128,131,126,132,132,131,126,137,171),
            listOf(128,131,126,132,132,128,126,140,167),
            listOf(128,131,126,132,130,130,126,139,169)
        )
        for (p in 1..7) {
            val data = frame(3, 3, intArrayOf(0,3,-5,4,-1,2,-6,11,35), precision = 10, predictor = p, point = 2)
            decode(data) { input ->
                val jpeg = DngLossless(input, 0, data.size, 3, 3, 10)
                val pixels = ShortArray(9)
                repeat(3) { jpeg.readRow(pixels, it * 3) }
                assertEquals(expected[p - 1].map { it * 4 }, pixels.map { it.toInt() })
            }
        }
    }

    @Test fun losslessCategory16WrapStuffedBytesAndRestart() {
        val data = frame(8, 12, intArrayOf(-32768,0,32767,-1,1,32767,-32768,-32768), 4, restart = true)
        assertTrue(data.asList().zipWithNext().contains((-1).toByte() to 0.toByte()))
        decode(data) { input ->
            val jpeg = DngLossless(input, 0, data.size, 8, 12, 16)
            val pixels = ShortArray(10) { 123 }
            repeat(12) {
                jpeg.readRow(pixels, 1)
                assertEquals(listOf(123, 0, 32768, 65535, 32767, 1, 65535, 32767, 65535, 123),
                    pixels.map { it.toInt() and 65535 })
            }
            assertThrows(IllegalArgumentException::class.java) { jpeg.readRow(pixels, 0) }
        }
    }

    @Test fun twoInterleavedComponentsPerTileShareAFileAcrossBufferRefills() {
        val a = frame(512, 384, intArrayOf(-1,1), 2, restart = true)
        val b = frame(512, 384, intArrayOf(1,-1), 2, restart = true)
        decode(a + b) { input ->
            val left = DngLossless(input, 0, a.size, 512, 384, 16)
            val right = DngLossless(input, a.size.toLong(), b.size, 512, 384, 16)
            val pixels = ShortArray(1024)
            repeat(384) {
                left.readRow(pixels, 0)
                right.readRow(pixels, 512)
                for (i in pixels.indices) {
                    val sign = if ((i % 2 == 0) == (i < 512)) -1 else 1
                    assertEquals(32768 + sign * (i % 512 / 2 + 1), pixels[i].toInt() and 65535)
                }
            }
        }
    }

    @Test fun rejectsWrongFrameDimensionsMalformedHuffmanAndTruncatedTile() {
        val data = frame(8, 8, intArrayOf(1), 2)
        decode(data) { input ->
            assertThrows(IllegalArgumentException::class.java) { DngLossless(input, 0, data.size, 4, 8, 16) }
            assertThrows(IllegalArgumentException::class.java) { DngLossless(input, 0, data.size, 8, 4, 16) }
            assertThrows(IllegalArgumentException::class.java) { DngLossless(input, 0, data.size, 8, 8, 12) }
            val jpeg = DngLossless(input, 0, data.size - 1, 8, 8, 16)
            assertThrows(IllegalArgumentException::class.java) { repeat(8) { jpeg.readRow(ShortArray(8), 0) } }
        }
        val dht = data.indexOf(0xc4.toByte())
        data[dht + 4] = 3 // oversubscribed length-one codes
        decode(data) { input ->
            assertThrows(IllegalArgumentException::class.java) { DngLossless(input, 0, data.size, 8, 8, 16) }
        }
    }
}
