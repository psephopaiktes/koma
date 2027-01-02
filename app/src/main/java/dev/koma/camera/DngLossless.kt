package dev.koma.camera

import java.io.RandomAccessFile

/**
 * A single Huffman lossless JPEG (T.81, Annex H) in a Bayer strip or tile.
 * DNG groups adjacent sites as interleaved components, each with its own
 * predictor history. No color conversion or JPEG preview decoding is involved.
 */
internal class DngLossless(
    private val input: RandomAccessFile, start: Long, length: Int,
    private val width: Int, private val height: Int, bits: Int
) {
    // All tile decoders share the seekable file. Keep only a small read-ahead
    // window and one row, and restore this stream's cursor on every refill.
    private var cursor = start
    private val end = start + length
    private val bytes = ByteArray(4096)
    private var pos = 0
    private var size = 0
    private fun position() = cursor - (size - pos)
    private fun byte(): Int {
        if (pos == size) {
            require(cursor < end) { "Truncated lossless JPEG" }
            size = minOf(bytes.size.toLong(), end - cursor).toInt()
            input.seek(cursor)
            input.readFully(bytes, 0, size)
            cursor += size
            pos = 0
        }
        return bytes[pos++].toInt() and 255
    }
    private fun word() = (byte() shl 8) or byte()
    private fun marker(): Int {
        require(byte() == 255)
        var id = byte()
        while (id == 255) id = byte()
        return id
    }

    // Short codes use a single lookup. Longer canonical codes have a
    // contiguous interval and a constant offset into the symbol list.
    private class Table {
        val short = ShortArray(256)
        val limit = IntArray(17)
        val base = IntArray(17)
        lateinit var values: ByteArray
    }

    private fun table(stop: Long): Table {
        val t = Table()
        val counts = IntArray(16) { byte() }
        val n = counts.sum()
        require(n in 1..256 && position() + n <= stop)
        t.values = ByteArray(n) { byte().toByte() }
        var next = 0
        var symbol = 0
        for (len in 1..16) {
            val limit = next + counts[len - 1]
            require(limit < (1 shl len)) // the all-ones prefix is reserved
            t.limit[len] = limit
            t.base[len] = symbol - next
            if (len <= 8) for (code in next until limit) {
                val category = t.values[code + t.base[len]].toInt() and 255
                t.short.fill(((len shl 8) or category).toShort(),
                    code shl (8 - len), (code + 1) shl (8 - len))
            }
            symbol += counts[len - 1]
            next = limit shl 1
        }
        return t
    }

    private var channels = 0
    private var predictor = 0
    private var point = 0
    private var restartRows = 0
    private var restartId = 0
    private val order = IntArray(4)
    private val codes = arrayOfNulls<Table>(4)
    private val previous: ShortArray
    private val diagonal = IntArray(4)
    private val precision: Int
    private var row = 0

    init {
        require(width in 1..16384 && height in 1..16384 && bits in 2..16)
        require(start >= 0 && length > 0 && start <= input.length() - length)
        require(word() == 0xffd8)
        val ids = IntArray(4) { -1 }
        val tables = arrayOfNulls<Table>(4)
        var restart = 0
        var segments = 0
        while (true) {
            require(++segments <= 256)
            val id = marker()
            val count = word() - 2
            val stop = position() + count
            require(count >= 0 && stop <= end)
            when (id) {
                0xc3 -> {
                    require(channels == 0 && byte() == bits && word() == height)
                    val samples = word()
                    channels = byte()
                    require(channels == 1 || channels == 2 || channels == 4)
                    require(samples * channels == width && count == 6 + 3 * channels)
                    repeat(channels) { c ->
                        val value = byte()
                        require(value !in ids && byte() == 0x11 && byte() == 0)
                        ids[c] = value
                    }
                }
                0xc4 -> {
                    while (position() < stop) {
                        require(stop - position() >= 18)
                        val index = byte()
                        require(index < 4)
                        tables[index] = table(stop)
                    }
                }
                0xdd -> {
                    require(count == 2)
                    restart = word()
                }
                0xda -> {
                    require(channels > 0 && byte() == channels && count == 4 + 2 * channels)
                    repeat(channels) { c ->
                        val component = ids.indexOf(byte())
                        require(component >= 0 && codes[component] == null)
                        order[c] = component
                        val selector = byte()
                        require(selector and 0xcf == 0)
                        codes[component] = requireNotNull(tables[selector ushr 4])
                    }
                    predictor = byte()
                    require(predictor in 1..7 && byte() == 0)
                    point = byte()
                    require(point < bits)
                    val mcus = width / channels
                    require(restart % mcus == 0)
                    restartRows = restart / mcus
                    break
                }
                in 0xe0..0xef, 0xfe -> { // APPn or COM
                    cursor = stop
                    size = 0
                    pos = 0
                }
                else -> throw IllegalArgumentException("Unsupported lossless JPEG marker")
            }
            require(position() == stop)
        }
        precision = bits - point
        previous = ShortArray(width)
    }

    private var reservoir = 0
    private var available = 0
    private fun extend() {
        val value = byte()
        if (value == 255) require(byte() == 0) // stuffed entropy byte, never consume a marker
        reservoir = (reservoir shl 8) or value
        available += 8
    }

    private fun take(n: Int): Int {
        while (available < n) extend()
        available -= n
        return (reservoir ushr available) and ((1 shl n) - 1)
    }

    private fun category(t: Table): Int {
        // Never read ahead across a restart marker or EOI just to fill an
        // eight-bit prefix. The remaining bits may already identify a symbol.
        if (available == 0) extend()
        var entry: Int
        if (available < 8) {
            entry = t.short[(reservoir shl (8 - available)) and 255].toInt()
            if (entry == 0 || entry ushr 8 > available) extend()
        } else entry = 0
        if (available >= 8) entry = t.short[(reservoir ushr (available - 8)) and 255].toInt()
        if (entry != 0) {
            available -= entry ushr 8
            return entry and 255
        }
        var code = take(8)
        for (len in 9..16) {
            code = (code shl 1) or take(1)
            if (code < t.limit[len]) return t.values[code + t.base[len]].toInt() and 255
        }
        throw IllegalArgumentException("Invalid lossless JPEG Huffman code")
    }

    private fun difference(t: Table): Int {
        val n = category(t)
        if (n == 0) return 0
        if (n == 16) return -32768 // DNG 1.1 and later: no amplitude bits
        require(n < 16)
        val value = take(n)
        return if (value < (1 shl (n - 1))) value + 1 - (1 shl n) else value
    }

    fun readRow(dest: ShortArray, offset: Int) {
        require(row < height && offset >= 0 && offset <= dest.size - width)
        val restart = row > 0 && restartRows > 0 && row % restartRows == 0
        if (restart) {
            available = 0
            require(marker() == 0xd0 + restartId)
            restartId = (restartId + 1) and 7
        }
        val first = row == 0 || restart
        val midpoint = 1 shl (precision - 1)
        for (x in 0 until width step channels) {
            for (i in 0 until channels) {
                val c = order[i]
                val j = x + c
                val b = previous[j].toInt() and 65535
                val prediction = if (x == 0) {
                    if (first) midpoint else b
                } else {
                    val a = previous[j - channels].toInt() and 65535
                    val d = diagonal[c]
                    when (if (first) 1 else predictor) {
                        1 -> a
                        2 -> b
                        3 -> d
                        4 -> a + b - d
                        5 -> a + ((b - d) shr 1)
                        6 -> b + ((a - d) shr 1)
                        else -> (a + b) shr 1
                    }
                }
                diagonal[c] = b
                val value = (prediction + difference(codes[c]!!)) and 65535
                require(value < (1 shl precision))
                previous[j] = value.toShort()
                dest[offset + j] = (value shl point).toShort()
            }
        }
        if (++row == height) require(marker() == 0xd9)
    }
}
