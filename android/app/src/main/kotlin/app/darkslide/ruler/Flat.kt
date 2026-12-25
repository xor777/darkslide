package app.darkslide.ruler

import kotlin.math.abs

/**
 * The flat spot («засечка») of spec 4.2, pure arithmetic. u is the tape's offset from the default, px of the 640 px
 * range; F the half width of the spot; s the unfolded coordinate the finger moves.
 */
internal object Flat {
    /** Half widths: 10 px in the coarse gear, 0,6 px in the fine one (6 px of finger travel). */
    const val COARSE = 10.0
    const val FINE = .6

    private fun sgn(x: Double) = if (x > 0) 1 else if (x < 0) -1 else 0

    /** Tape offset to unfolded coordinate; the default itself is the middle of the spot. */
    fun unfold(u: Double, f: Double) = if (abs(u) < 1e-6) 0.0 else u + f * sgn(u)

    /** Unfolded coordinate to tape offset: nothing moves for 2F of travel, nothing jumps at its rims. */
    fun fold(s: Double, f: Double) = if (abs(s) <= f) 0.0 else s - f * sgn(s)

    /** The finger travelled t px in this gear; lo and hi are the unfolded ends of the scale. */
    fun travel(s: Double, t: Double, gear: Double, lo: Double, hi: Double) = (s + t / gear).coerceIn(lo, hi)
}

/** What the keypad's keys make of the typed text (spec 4.7). The minus is U+2212, as everywhere in the interface. */
internal object Typing {
    const val MINUS = '\u2212'

    /** [key]: a digit, ",", "sign" or "back". Returns the text unchanged when the key does not apply. */
    fun type(text: String, key: String, comma: Boolean, sign: Boolean): String {
        val neg = text.startsWith(MINUS)
        val body = if (neg) text.drop(1) else text
        val next = when (key) {
            "back" -> text.dropLast(1)
            "sign" -> if (!sign) text else if (neg) body else MINUS + body
            "," -> if (!comma || ',' in body) text else text + if (body.isEmpty()) "0," else ","
            else -> text + key
        }
        return if (next.length > 6) text else next               // no value of any scale is longer
    }

    /** The number, or null for text without a digit: «Готово» is then «Отмена». */
    fun number(text: String): Double? = text.replace(MINUS, '-').replace(',', '.').takeIf { t -> t.any(Char::isDigit) }?.toDoubleOrNull()
}
