package dev.koma.camera

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class DngTest {
    // Two strips, an odd ActiveArea origin, a second crop, four distinct black
    // levels and a non-neutral mosaic. In camera space this is 25% gray.
    private fun fixture(
        order: ByteOrder = ByteOrder.LITTLE_ENDIAN,
        cfa: IntArray = intArrayOf(0, 1, 1, 2),
        compression: Int = 1,
        strip: Int = 1024,
        unknownRequired: Boolean = false,
        forward: Boolean = true,
        opcodes: ByteArray? = null,
        scaledNeutral: Boolean = false,
        noise: Boolean = false
    ): ByteArray {
        val bytes = ByteArray(1024 + 16 * 14 * 2)
        val b = ByteBuffer.wrap(bytes).order(order)
        b.putShort(if (order == ByteOrder.LITTLE_ENDIAN) 0x4949 else 0x4d4d)
        b.putShort(42).putInt(8)
        b.position(10)
        var next = 400
        var tags = 0
        fun tag(id: Int, type: Int, vararg values: Int) {
            val size = when (type) { 1, 7 -> 1; 3 -> 2; else -> 4 }
            val count = if (type == 5 || type == 10) values.size / 2 else values.size
            b.putShort(id.toShort()).putShort(type.toShort()).putInt(count)
            val end = b.position() + 4
            if (size * values.size > 4) {
                b.putInt(next)
                b.position(next)
                next += size * values.size
            }
            for (value in values) when (size) {
                1 -> b.put(value.toByte())
                2 -> b.putShort(value.toShort())
                else -> b.putInt(value)
            }
            b.position(end)
            tags++
        }
        fun floats(id: Int, vararg v: Float) = tag(id, 11, *IntArray(v.size) { v[it].toBits() })
        tag(256, 4, 16)
        tag(257, 4, 14)
        tag(258, 3, 16)
        tag(259, 3, compression)
        tag(262, 3, 32803)
        tag(273, 4, strip, 1248)
        tag(274, 3, 6)
        tag(278, 4, 7)
        tag(279, 4, 224, 224)
        tag(33421, 3, 2, 2)
        tag(33422, 1, *cfa)
        tag(50706, 1, 1, 4, 0, 0)
        tag(50713, 3, 2, 2)
        tag(50714, 3, 64, 68, 72, 76)
        tag(50717, 4, 4160)
        tag(50719, 4, 2, 2)
        tag(50720, 4, 10, 8)
        floats(50721, 0.5f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0.25f)
        if (scaledNeutral) tag(50728, 5, 512, 1, 1024, 1, 256, 1)
        else floats(50728, 0.5f, 1f, 0.25f)
        tag(50829, 4, 1, 1, 13, 15)
        if (forward) floats(50964, 0.436f, 0.385f, 0.143f, 0.222f, 0.717f, 0.061f, 0.014f, 0.097f, 0.714f)
        if (noise) floats(51041, .0003f, .000001f, .0002f, .000001f, .0004f, .000001f)
        if (unknownRequired) tag(51009, 7, 0,0,0,1, 0,0,0,100, 1,3,0,0, 0,0,0,0, 0,0,0,0)
        if (opcodes != null) tag(51009, 7, *IntArray(opcodes.size) { opcodes[it].toInt() })
        check(b.position() + 4 <= 400 && next <= 1024)
        b.putShort(8, tags.toShort())
        b.position(1024)
        for (y in 0 until 14) for (x in 0 until 16) {
            val k = ((y - 1) and 1) * 2 + ((x - 1) and 1)
            val black = 64 + 4 * k
            val code = black + (4160 - black) * intArrayOf(2, 4, 1)[cfa[k]] / 16
            b.putShort(code.toShort())
        }
        return bytes
    }

    private fun parse(bytes: ByteArray, inspect: (Dng) -> Unit = {}) {
        val file = File.createTempFile("bayer", ".dng")
        try {
            file.writeBytes(bytes)
            RandomAccessFile(file, "r").use { inspect(Dng(it)) }
            assertArrayEquals(bytes, file.readBytes())
        } finally {
            file.delete()
        }
    }

    @Test fun allBayerOrdersAndEndianVariantsPreserveNeutral() {
        val patterns = listOf(intArrayOf(0,1,1,2), intArrayOf(2,1,1,0), intArrayOf(1,0,2,1), intArrayOf(1,2,0,1))
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            for (pattern in patterns) for (forward in listOf(true, false)) {
                parse(fixture(order, pattern, forward = forward)) { dng ->
                    assertEquals(6, dng.orientation)
                    assertEquals(Area(3, 3, 10, 8), dng.crop)
                    for (area in listOf(dng.crop, dng.active)) {
                        val reader = DngBayer(dng, area)
                        val row = FloatArray(3 * area.width)
                        for (y in 0 until area.height) {
                            if (y < area.height / 2) {
                                val preview = FloatArray(area.width / 2 * 3)
                                reader.preview(y, preview)
                                for (value in preview) assertEquals(0.25f, value, 0.004f)
                            }
                            reader.read(y, row)
                            for (value in row) assertEquals(0.25f, value, 0.004f)
                        }
                    }
                }
            }
        }
    }

    @Test fun chromaPassHandlesAllBayerPhasesAndOddCutsWithoutMovingTheMeter() {
        for (cfa in listOf(intArrayOf(0,1,1,2), intArrayOf(2,1,1,0), intArrayOf(1,0,2,1), intArrayOf(1,2,0,1))) {
            val bytes = fixture(cfa = cfa, noise = true)
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            // Uniform neutral shadows with variation on R and B photosites.
            for (y in 0 until 14) for (x in 0 until 16) {
                val k = ((y - 1) and 1) * 2 + ((x - 1) and 1)
                val channel = cfa[k]
                val variation = if (channel == 1) 0 else (x * 7 + y * 3) % 9 - 4
                b.putShort(1024 + 2 * (16 * y + x), (64 + 4 * k + intArrayOf(80,160,40)[channel] + variation).toShort())
            }
            parse(bytes) { dng ->
                val original = DngBayer(dng, dng.active)
                val filtered = DngBayer(dng, dng.active, denoise = true)
                val area = Area(4, 4, 7, 5)
                val cut = DngBayer(dng, area, denoise = true)
                val before = FloatArray(dng.active.width * 3)
                val after = FloatArray(before.size)
                val row = FloatArray(area.width * 3)
                original.preview(1, before)
                filtered.preview(1, after)
                assertArrayEquals(before, after, 0f)
                fun chroma(v: FloatArray): Double = v.indices.step(3).sumOf {
                    val r = v[it] - v[it+1]
                    val bDiff = v[it+2] - v[it+1]
                    (r * r + bDiff * bDiff).toDouble()
                }
                var initial = 0.0
                var result = 0.0
                for (y in 0 until dng.active.height) {
                    original.read(y, before)
                    filtered.read(y, after)
                    initial += chroma(before)
                    result += chroma(after)
                    val local = y + dng.active.y - area.y
                    if (local in 0 until area.height) {
                        cut.read(local, row)
                        val start = 3 * (area.x - dng.active.x)
                        assertArrayEquals(after.copyOfRange(start, start + row.size), row, 1e-7f)
                    }
                }
                assertTrue("Chroma energy $initial -> $result", result < .75 * initial)
            }
        }
    }

    @Test fun rejectsInvalidAndUnsupportedData() {
        val bad = listOf(
            fixture(compression = 7), fixture(strip = -1), fixture(strip = Int.MAX_VALUE),
            fixture(cfa = intArrayOf(1, 1, 1, 2)), fixture().copyOf(1471),
            fixture().copyOf(34), fixture(unknownRequired = true)
        )
        bad.forEach { bytes -> assertThrows(IllegalArgumentException::class.java) { parse(bytes) } }
    }

    @Test fun unusableOptionalMatricesFallBackToTheMatchingColorProfile() {
        val neutral = doubleArrayOf(0.5, 1.0, 0.25)
        val color = doubleArrayOf(0.5,0.0,0.0, 0.0,1.0,0.0, 0.0,0.0,0.25)
        val zero = DoubleArray(9)
        val invalidWhite = DoubleArray(9) { if (it % 4 == 0) 4.0 else 0.0 }
        fun convert(vararg tags: Pair<Int, DoubleArray>): DngColor {
            val values = mapOf(50728 to neutral, *tags)
            return DngColor { tag, _ -> values[tag] }
        }
        val expected = convert(50721 to color)
        for (bad in listOf(zero, invalidWhite)) {
            val actual = convert(50721 to color, 50723 to zero, 50964 to bad)
            assertArrayEquals(expected.matrix, actual.matrix, 1e-6f)
            assertArrayEquals(expected.balance, actual.balance, 1e-6f)
        }
        val second = convert(50721 to zero, 50722 to color, 50723 to invalidWhite)
        assertArrayEquals(expected.matrix, second.matrix, 1e-6f)
        assertThrows(IllegalArgumentException::class.java) { convert(50721 to zero, 50722 to zero) }
        assertThrows(IllegalArgumentException::class.java) { convert(50721 to color, 50728 to DoubleArray(3)) }
    }

    @Test fun cameraNeutralIsARatioIndependentOfItsScale() {
        parse(fixture(scaledNeutral = true)) { dng ->
            assertArrayEquals(floatArrayOf(2f, 1f, 4f), dng.color.balance, 0f)
            val row = FloatArray(dng.crop.width * 3)
            DngBayer(dng, dng.crop).read(0, row)
            for (value in row) assertEquals(0.25f, value, 0.004f)
        }
    }

    @Test fun aSingleUsableForwardProfileCanTransformWhiteBalancedPixelsWithoutAnInverseColorMatrix() {
        val forward = doubleArrayOf(0.436,0.385,0.143, 0.222,0.717,0.061, 0.014,0.097,0.714)
        val calibration = doubleArrayOf(1.0,0.05,0.0, 0.0,1.0,0.0, 0.0,0.0,1.0)
        val color = doubleArrayOf(0.5,0.0,0.0, 0.0,1.0,0.0, 0.0,0.0,0.25)
        fun convert(vararg tags: Pair<Int, DoubleArray>): DngColor {
            val values = mapOf(50728 to doubleArrayOf(0.5,1.0,0.25), *tags)
            return DngColor { tag, _ -> values[tag] }
        }
        val expected = convert(50721 to color, 50723 to calibration, 50964 to forward)
        for (index in 0..1) {
            val actual = convert(50721 to DoubleArray(9), 50722 to DoubleArray(9),
                (50723 + index) to calibration, (50964 + index) to forward)
            assertArrayEquals(expected.matrix, actual.matrix, 1e-6f)
        }
        // Never choose between two different profiles by guessing the illuminant.
        assertThrows(IllegalArgumentException::class.java) {
            convert(50964 to forward, 50965 to calibration)
        }
        assertThrows(IllegalArgumentException::class.java) {
            convert(50964 to forward, 50728 to doubleArrayOf(10.0, 0.001, 10.0))
        }
    }

    @Test fun camera2MapsAreRelativeToActiveAreaAndOptionalAsASet() {
        fun maps(optional: Boolean, lastGain: Float): ByteArray {
            // Four big-endian opcodes inside a little-endian TIFF. Each covers
            // one CFA phase of the 14x12 ActiveArea at raw sensor offset (1,1).
            val b = ByteBuffer.allocate(4 + 4 * (16 + 80)).putInt(4)
            for (k in 0..3) {
                b.putInt(9).putInt(0x01030000).putInt(if (optional) 1 else 0).putInt(80)
                for (v in intArrayOf(k / 2, k % 2, 12, 14, 0, 1, 2, 2, 1, 1)) b.putInt(v)
                b.putDouble(1.0).putDouble(1.0).putDouble(0.0).putDouble(0.0).putInt(1)
                b.putFloat(if (k == 3) lastGain else 2f + k)
            }
            return b.array()
        }
        parse(fixture(opcodes = maps(true, 5f))) { dng ->
            assertEquals(4, dng.maps.size)
            val row = FloatArray(4) { 1f }
            for (map in dng.maps) map.correct(row, 12, 11, dng.active)
            assertArrayEquals(floatArrayOf(4f, 5f, 4f, 5f), row, 0f)
        }
        parse(fixture(opcodes = maps(true, 0f))) { dng ->
            assertTrue(dng.maps.isEmpty())
            val row = FloatArray(dng.crop.width * 3)
            DngBayer(dng, dng.crop).read(0, row)
            for (value in row) assertEquals(0.25f, value, 0.004f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            parse(fixture(opcodes = maps(false, 0f)))
        }
    }

    @Test fun gainMapUsesBilinearInterpolationOnItsOwnColorPlane() {
        val data = ByteBuffer.allocate(92)
        for (v in intArrayOf(0,0,4,4,0,1,2,2,2,2)) data.putInt(v)
        data.putDouble(1.0).putDouble(1.0).putDouble(0.0).putDouble(0.0).putInt(1)
        data.putFloat(1f).putFloat(2f).putFloat(3f).putFloat(4f)
        data.rewind()
        val map = GainMap(data)
        val row = FloatArray(4) { 1f }
        val active = Area(0, 0, 4, 4)
        map.correct(row, 1, 0, active)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f, 1f), row, 0.00001f)
        val variance = FloatArray(4) { 1f }
        map.correct(row, 2, 0, active, variance)
        for (x in row.indices) assertEquals(row[x] * row[x], variance[x], 1e-6f)
        assertArrayEquals(floatArrayOf(2.375f, 1f, 2.875f, 1f), row, 0.00001f)
    }
}
