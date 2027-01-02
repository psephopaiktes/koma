package dev.koma.camera

import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class DngPackedTest {
    private fun withInput(bytes: ByteArray, block: (RandomAccessFile) -> Unit) {
        val file = File.createTempFile("packed", ".bin")
        try {
            file.writeBytes(bytes)
            RandomAccessFile(file, "r").use(block)
        } finally {
            file.delete()
        }
    }

    @Test fun unalignedCropsPreserveSensorCodesAndIgnoreRowPadding() {
        // Last byte has all padding bits set. A second, black row follows immediately.
        val vectors = mapOf(
            10 to "00 3f f4 8e a5 80 3f",
            12 to "00 0f ff 12 32 a5 80 0f",
            14 to "00 03 ff f0 48 c2 a5 80 03"
        )
        for ((bits, hex) in vectors) {
            val row = hex.split(" ").map { it.toInt(16).toByte() }.toByteArray()
            val expected = intArrayOf(0, (1 shl bits) - 1, 0x123, 0x2a5, 1 shl (bits - 1))
            val packed = DngPacked(bits, expected.size)
            assertEquals(row.size, packed.rowBytes)
            withInput(byteArrayOf(42) + row + ByteArray(row.size)) { input ->
                for (left in expected.indices) for (end in left + 1..expected.size) {
                    val output = ByteArray(2 * (end - left))
                    val pixels = packed.line(input, 1L, left, output)
                    assertSame(output, pixels.array())
                    assertEquals(ByteOrder.LITTLE_ENDIAN, pixels.order())
                    for (x in left until end) assertEquals(expected[x], pixels.short.toInt())
                    assertFalse(pixels.hasRemaining())
                }
                val output = ByteArray(10) { -1 }
                packed.line(input, 1L + row.size, 0, output)
                assertArrayEquals(ByteArray(10), output)
            }
        }
    }

    @Test fun invalidBoundsAndIncompleteRowsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { DngPacked(16, 5) }
        assertThrows(IllegalArgumentException::class.java) { DngPacked(12, Int.MAX_VALUE) }
        val packed = DngPacked(12, 5)
        withInput(ByteArray(packed.rowBytes - 1)) { input ->
            fun invalid(start: Long, left: Int, bytes: Int) {
                assertThrows(IllegalArgumentException::class.java) {
                    packed.line(input, start, left, ByteArray(bytes))
                }
            }
            invalid(-1L, 0, 2)
            invalid(Long.MAX_VALUE, 0, 2)
            invalid(0L, -1, 2)
            invalid(0L, Int.MAX_VALUE, 2)
            invalid(0L, 4, 4)
            invalid(0L, 0, 3)
            invalid(0L, 0, 0)
            assertThrows(EOFException::class.java) { packed.line(input, 0L, 0, ByteArray(2)) }
        }
    }
}
