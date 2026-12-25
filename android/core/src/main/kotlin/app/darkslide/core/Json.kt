package app.darkslide.core

/**
 * JSON as JavaScript reads and writes it. Objects are Map (in order), arrays List, numbers Double, then
 * String, Boolean and null. [stringify] gives the text JSON.stringify gives.
 */
object Json {
    /** Throws IllegalArgumentException when the text is not JSON. */
    fun parse(text: String): Any? {
        val p = Parser(text)
        val v = p.value(0)
        p.ws()
        if (p.i != text.length) p.fail("unexpected text after the value")
        return v
    }

    fun stringify(v: Any?): String = StringBuilder().also { write(it, v) }.toString()

    private fun write(b: StringBuilder, v: Any?) {
        when (v) {
            null, Undefined -> b.append("null")
            is Boolean -> b.append(v)
            is Number -> v.toDouble().let { b.append(if (it.isNaN() || it.isInfinite()) "null" else jsNumber(it)) }
            is Map<*, *> -> {
                b.append('{')
                var first = true
                for ((k, x) in v) {
                    if (x === Undefined) continue
                    if (!first) b.append(',')
                    first = false
                    quote(b, k.toString())
                    b.append(':')
                    write(b, x)
                }
                b.append('}')
            }
            is Iterable<*> -> {
                b.append('[')
                v.forEachIndexed { i, x -> if (i > 0) b.append(','); write(b, x) }
                b.append(']')
            }
            else -> quote(b, v.toString())
        }
    }

    private fun quote(b: StringBuilder, s: String) {
        b.append('"')
        for (i in s.indices) {
            val c = s[i]
            when {
                c == '"' -> b.append("\\\"")
                c == '\\' -> b.append("\\\\")
                c == '\n' -> b.append("\\n")
                c == '\r' -> b.append("\\r")
                c == '\t' -> b.append("\\t")
                c == '\b' -> b.append("\\b")
                c == '\u000C' -> b.append("\\f")
                c < ' ' || lone(s, i) -> b.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> b.append(c)
            }
        }
        b.append('"')
    }

    private fun lone(s: String, i: Int): Boolean = when {
        s[i].isHighSurrogate() -> i + 1 >= s.length || !s[i + 1].isLowSurrogate()
        s[i].isLowSurrogate() -> i == 0 || !s[i - 1].isHighSurrogate()
        else -> false
    }

    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    private class Parser(val s: String) {
        var i = 0

        fun fail(what: String): Nothing = throw IllegalArgumentException("JSON: $what at $i")

        fun ws() { while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++ }

        fun value(depth: Int): Any? {
            if (depth > 200) fail("too deep")
            ws()
            if (i >= s.length) fail("unexpected end")
            return when (s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> number()
            }
        }

        fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) fail("unexpected token")
            i += w.length
            return v
        }

        fun number(): Double {
            val from = i
            while (i < s.length && (s[i] in '0'..'9' || s[i] in "+-.eE")) i++
            val t = s.substring(from, i)
            if (!NUMBER.matches(t)) { i = from; fail("unexpected token") }
            return t.toDouble()
        }

        fun str(): String {
            i++
            val b = StringBuilder()
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return b.toString()
                    c < ' ' -> fail("bad character in a string")
                    c != '\\' -> b.append(c)
                    else -> {
                        if (i >= s.length) fail("unterminated string")
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> b.append(e)
                            'n' -> b.append('\n')
                            'r' -> b.append('\r')
                            't' -> b.append('\t')
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000C')
                            'u' -> {
                                if (i + 4 > s.length || !(i until i + 4).all { s[it] in "0123456789abcdefABCDEF" }) fail("bad escape")
                                b.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> fail("bad escape")
                        }
                    }
                }
            }
        }

        fun arr(depth: Int): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            ws()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                out.add(value(depth + 1))
                ws()
                if (i >= s.length) fail("unterminated array")
                when (s[i++]) { ',' -> {} ; ']' -> return out; else -> fail("',' or ']' was expected") }
            }
        }

        fun obj(depth: Int): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            ws()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("a member name was expected")
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') fail("':' was expected")
                i++
                out[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail("unterminated object")
                when (s[i++]) { ',' -> {} ; '}' -> return out; else -> fail("',' or '}' was expected") }
            }
        }
    }
}
