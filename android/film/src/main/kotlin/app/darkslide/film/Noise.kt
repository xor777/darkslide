package app.darkslide.film

/**
 * The noise behind the grain of films from measured profiles: a texture of [SIZE] x [SIZE] texels, four bytes each, that
 * repeats. Red, green and blue of texel (x, y) are the top bytes of the three words of pcg3d(x, y, [SEED]), the hash of
 * GLSL_HASH; the fourth byte is 255. Rows come one after the other, x runs first. The twin of noiseBytes() in
 * prototype/js/engine.js: only 32-bit integers that wrap around are used, so both make the same bytes.
 */
internal object Noise {
    const val SIZE = 512
    const val SEED = 11

    fun bytes(): ByteArray {
        val out = ByteArray(SIZE * SIZE * 4)
        var o = 0
        for (j in 0 until SIZE) for (i in 0 until SIZE) {
            var x = i * 1664525 + 1013904223
            var y = j * 1664525 + 1013904223
            var z = SEED * 1664525 + 1013904223
            x += y * z
            y += z * x
            z += x * y
            x = x xor (x ushr 16)
            y = y xor (y ushr 16)
            z = z xor (z ushr 16)
            x += y * z
            y += z * x
            z += x * y
            out[o++] = (x ushr 24).toByte()
            out[o++] = (y ushr 24).toByte()
            out[o++] = (z ushr 24).toByte()
            out[o++] = -1
        }
        return out
    }
}
