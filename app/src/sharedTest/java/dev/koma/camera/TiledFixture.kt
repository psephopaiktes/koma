package dev.koma.camera

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Same pixels and EXIF as BayerFixture, stored as six lossless JPEG tiles. */
internal object TiledFixture {
    fun bytes(flash: Int? = null): ByteArray {
        val original = BayerFixture.bytes()
        val b = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val tags = (0 until b.getShort(8).toInt()).associate { index ->
            val at = 10 + 12 * index
            (b.getShort(at).toInt() and 0xffff) to original.copyOfRange(at, at + 12)
        }.toSortedMap()
        val start = ByteBuffer.wrap(tags.getValue(273)).order(b.order()).getInt(8)
        for (stripTag in listOf(273, 278, 279)) tags.remove(stripTag)
        fun tag(id: Int, type: Int, value: Int, count: Int = 1) {
            tags[id] = ByteBuffer.allocate(12).order(b.order())
                .putShort(id.toShort()).putShort(type.toShort()).putInt(count).putInt(value).array()
        }
        // The phone puts exposure data directly in IFD0 (TIFF/EP).
        val exif = ByteBuffer.wrap(tags.remove(34665)!!).order(b.order()).getInt(8)
        repeat(b.getShort(exif).toInt()) { index ->
            val at = exif + 2 + index * 12
            tags[b.getShort(at).toInt() and 65535] = original.copyOfRange(at, at + 12)
        }
        b.putInt(1200, 18)
        b.putInt(1204, 10)
        tag(33437, 5, 1200)
        tag(41989, 3, 24)
        flash?.let { tag(37385, 3, it) }
        val offsets = start - 48
        val lengths = start - 24
        tag(259, 3, 7)
        tag(322, 4, 32)
        tag(323, 4, 16)
        tag(324, 4, offsets, 6)
        tag(325, 4, lengths, 6)
        b.position(8)
        b.putShort(tags.size.toShort())
        for (entry in tags.values) b.put(entry)
        b.putInt(0)
        check(b.position() <= 512)
        b.position(start)
        repeat(6) { i ->
            val jpeg = tile(if (i % 2 == 0) 240 else 3000)
            b.putInt(offsets + i * 4, b.position())
            b.putInt(lengths + i * 4, jpeg.size)
            b.put(jpeg)
        }
        return original.copyOf(b.position())
    }

    // A 32×16 constant mosaic tile packs adjacent samples into two 16×16 components.
    private fun tile(value: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun emit(vararg bytes: Int) = bytes.forEach { out.write(it) }
        emit(0xff, 0xd8)
        emit(0xff, 0xc3, 0, 14, 16, 0, 16, 0, 16, 2, 0, 0x11, 0, 1, 0x11, 0)
        emit(0xff, 0xc4, 0, 40)
        // Each DC table has codes 0 and 10. Swap their categories between components.
        repeat(2) { id ->
            emit(id, 1, 1)
            repeat(14) { out.write(0) }
            if (id == 0) emit(0, 15) else emit(15, 0)
        }
        emit(0xff, 0xda, 0, 10, 2, 0, 0, 1, 0x10, 1, 0, 0)
        // Initial predictor is 32768. The negative category-15 residual encodes as value - 1.
        val first = (value - 1).toString(2).padStart(15, '0')
        val scan = buildString {
            append("10").append(first).append('0').append(first)
            repeat(255) { append("010") } // Predictor 1 gives zero for both components.
            while (length % 8 != 0) append('1')
        }
        for (octet in scan.chunked(8)) {
            val byte = octet.toInt(2)
            out.write(byte)
            if (byte == 0xff) out.write(0)
        }
        emit(0xff, 0xd9)
        return out.toByteArray()
    }
}
