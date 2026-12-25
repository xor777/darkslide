package app.darkslide.io

import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.abs

/**
 * A PNG of 8-bit RGB, marked sRGB. The platform's own encoder takes half a minute for 24 megapixels and adds an alpha
 * channel nobody needs; grain does not compress much better for all that work. [rows] fills a buffer with ARGB rows y until y + n.
 */
internal fun writePng(out: OutputStream, w: Int, h: Int, rows: (pixels: IntArray, y: Int, n: Int) -> Unit) {
    fun chunk(type: String, data: ByteArray, size: Int = data.size) {
        val name = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply { update(name); update(data, 0, size) }
        out.write(ByteBuffer.allocate(4).putInt(size).array())
        out.write(name)
        out.write(data, 0, size)
        out.write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
    }
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    chunk("IHDR", ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(2).put(0).put(0).put(0).array())
    chunk("sRGB", byteArrayOf(0))

    val strip = minOf(64, h)
    val pixels = IntArray(w * strip)
    val stride = w * 3
    var above = ByteArray(stride)
    var row = ByteArray(stride)
    val lines = ByteArray((stride + 1) * strip)
    val packed = ByteArray(1 shl 16)
    val z = Deflater(3)
    fun drain() { while (true) { val n = z.deflate(packed); if (n == 0) return; chunk("IDAT", packed, n) } }
    try {
        var y = 0
        while (y < h) {
            val n = minOf(strip, h - y)
            rows(pixels, y, n)
            var at = 0
            for (i in 0 until n) {
                var x = 0
                for (p in i * w until (i + 1) * w) {
                    val c = pixels[p]
                    row[x] = (c shr 16).toByte(); row[x + 1] = (c shr 8).toByte(); row[x + 2] = c.toByte()
                    x += 3
                }
                at = paeth(row, above, lines, at)
                val t = above; above = row; row = t
            }
            z.setInput(lines, 0, at)
            drain()
            y += n
        }
        z.finish()
        drain()
    } finally { z.end() }
    chunk("IEND", ByteArray(0))
}

/** One line through PNG's filter 4; returns where the next one begins. */
private fun paeth(row: ByteArray, above: ByteArray, to: ByteArray, from: Int): Int {
    to[from] = 4
    val o = from + 1
    for (i in row.indices) {
        val a = if (i >= 3) row[i - 3].toInt() and 0xFF else 0
        val b = above[i].toInt() and 0xFF
        val c = if (i >= 3) above[i - 3].toInt() and 0xFF else 0
        val pa = abs(b - c)
        val pb = abs(a - c)
        val pc = abs(a + b - 2 * c)
        val guess = if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
        to[o + i] = (row[i] - guess).toByte()
    }
    return o + row.size
}
