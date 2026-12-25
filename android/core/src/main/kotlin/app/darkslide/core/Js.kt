package app.darkslide.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.floor

/*
 * JavaScript's arithmetic and text conversions, as far as the model leans on them. The mockup and this
 * module must agree on every digit, and Java rounds and prints differently in places.
 * No \s, \d or \w in regular expressions anywhere in this module: Android's engine reads them as Unicode
 * classes, the desktop JVM as ASCII.
 */

/** What JavaScript calls undefined: a member that is not there (JSON null is Kotlin's null). */
internal object Undefined

/** Math.round: halves go up. */
internal fun jsRound(x: Double): Double {
    if (x.isNaN() || x.isInfinite()) return x
    val f = floor(x)
    return if (x - f >= 0.5) f + 1.0 else f
}

/** Number.prototype.toFixed for a finite value that is not negative. */
internal fun toFixed(x: Double, decimals: Int): String =
    if (x.isNaN() || x.isInfinite() || x >= 1e21) jsNumber(x)
    else BigDecimal(x).setScale(decimals, RoundingMode.HALF_UP).toPlainString()

/** String(number): the shortest digits that read back as the same number. */
internal fun jsNumber(x: Double): String {
    if (x.isNaN()) return "NaN"
    if (x.isInfinite()) return if (x > 0) "Infinity" else "-Infinity"
    if (x == 0.0) return "0"
    if (x == floor(x) && abs(x) < 1e15) return x.toLong().toString()
    val exact = BigDecimal(abs(x))
    var short = exact
    for (p in 1..17) {
        short = exact.round(MathContext(p, RoundingMode.HALF_EVEN))
        if (short.toDouble() == abs(x)) break
    }
    short = short.stripTrailingZeros()
    val digits = short.unscaledValue().toString()
    val k = digits.length
    val n = k - short.scale()               // the decimal point stands after n digits
    val body = when {
        n in k..21 -> digits + "0".repeat(n - k)
        n in 1..21 -> digits.substring(0, n) + "." + digits.substring(n)
        n in -5..0 -> "0." + "0".repeat(-n) + digits
        else -> {
            val e = n - 1
            digits.substring(0, 1) + (if (k > 1) "." + digits.substring(1) else "") + "e" + (if (e < 0) "-" else "+") + abs(e)
        }
    }
    return if (x < 0) "-$body" else body
}

/** String(value) for a value read from JSON. */
internal fun jsString(v: Any?): String = when (v) {
    null -> "null"
    Undefined -> "undefined"
    is Number -> jsNumber(v.toDouble())
    is List<*> -> v.joinToString(",") { if (it == null || it === Undefined) "" else jsString(it) }
    is Map<*, *> -> "[object Object]"
    else -> v.toString()
}

internal fun isJsSpace(c: Char): Boolean = when (c) {
    ' ', '\t', '\n', '\r', '\u000B', '\u000C', '\u00A0', '\u1680', '\u2028', '\u2029', '\u202F', '\u205F', '\u3000', '\uFEFF' -> true
    else -> c in '\u2000'..'\u200A'
}

private val DECIMAL = Regex("[+-]?([0-9]+\\.?[0-9]*|\\.[0-9]+)([eE][+-]?[0-9]+)?")

/** Number(value). */
internal fun toNumber(v: Any?): Double = when (v) {
    null -> 0.0
    is Double -> v
    is Number -> v.toDouble()
    is Boolean -> if (v) 1.0 else 0.0
    is String -> {
        val s = v.trim(::isJsSpace)
        when {
            s.isEmpty() -> 0.0
            s == "Infinity" || s == "+Infinity" -> Double.POSITIVE_INFINITY
            s == "-Infinity" -> Double.NEGATIVE_INFINITY
            s.length > 2 && s[0] == '0' && s[1] in "xXoObB" -> {
                val radix = when (s[1]) { 'x', 'X' -> 16; 'o', 'O' -> 8; else -> 2 }
                val body = s.substring(2)
                if (body.all { it < '\u0080' && Character.digit(it, radix) >= 0 }) java.math.BigInteger(body, radix).toDouble() else Double.NaN
            }
            DECIMAL.matches(s) -> s.toDouble()
            else -> Double.NaN
        }
    }
    is List<*> -> toNumber(jsString(v))
    else -> Double.NaN
}

/** A value that is a finite number, or null. */
internal fun finite(v: Any?): Double? = (v as? Number)?.toDouble()?.takeIf { !it.isNaN() && !it.isInfinite() }

/** The number of an own recipe out of a number: a whole number from 1 on, else null. */
internal fun wholeId(v: Double): Int? = if (v >= 1.0 && v <= Int.MAX_VALUE.toDouble() && floor(v) == v) v.toInt() else null

/** object[key] of parsed JSON. */
internal fun prop(v: Any?, key: String): Any? = when (v) {
    is Map<*, *> -> if (v.containsKey(key)) v[key] else Undefined
    is List<*> -> key.toIntOrNull()?.takeIf { it >= 0 && it < v.size && it.toString() == key }?.let { v[it] } ?: Undefined
    else -> Undefined
}

internal fun isObject(v: Any?): Boolean = v is Map<*, *> || v is List<*>

/** Object.keys of parsed JSON. */
internal fun keysOf(v: Any?): List<String> = when (v) {
    is Map<*, *> -> v.keys.map { it.toString() }
    is List<*> -> v.indices.map { it.toString() }
    else -> emptyList()
}

/** Decimals of the shown values: at most two. Also turns -0 into 0. */
internal fun fix(v: Double): Double = jsRound(v * 100) / 100 + 0.0

internal fun clamp(v: Double, lo: Double, hi: Double): Double = if (v < lo) lo else if (v > hi) hi else v

internal fun log2(v: Double): Double = StrictMath.log(v) / 0.6931471805599453
