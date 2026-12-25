package app.darkslide.core

import kotlin.math.abs
import kotlin.math.floor

/*
 * js/copy.js: every word, number format and icon of the interface. The deck itself is generated (DeckData.kt).
 */

private const val THIN = '\u202F'      // before % and EV
private const val MINUS = "\u2212"
private const val TIMES = "\u00D7"

/** UI.copy */
object Copy {
    /** The space before % and EV. If a font lacks U+202F, set "\u00A0" before the first text is shown. */
    var thin: String = THIN.toString()
    fun ids(): List<String> = (DeckData.deck.keys + native.keys).toList()
    /** The longest text the slot holds, in characters; 0: no limit. */
    fun max(id: String): Int = DeckData.deck[id]?.first ?: 0
    /** Consulted before the mockup's deck. The tests that compare with the mockup empty it. */
    internal var native: Map<String, String> = NativeDeck.texts
}

private val warned = HashSet<String>()
private fun warnOnce(key: String, text: String) { if (warned.add(key)) UI.log(text, null) }

private fun thin(s: String): String =
    if (Copy.thin == THIN.toString() || s.indexOf(THIN) < 0) s else s.replace(THIN.toString(), Copy.thin)

/** The string with this id; {name} is replaced by the variable. An unknown id gives the id itself and one warning. */
fun UI.t(id: String, vararg vars: Pair<String, Any?>): String = t(id, if (vars.isEmpty()) null else vars.toMap())

fun UI.t(id: String, vars: Map<String, Any?>?): String {
    var s = Copy.native[id] ?: DeckData.deck[id]?.second
    if (s == null) {
        warnOnce("t:$id", "copy: no string with the id \"$id\"")
        return id
    }
    if (vars != null) {
        s = HOLE.replace(s) { m -> vars[m.groupValues[1]]?.let { jsString(it) } ?: m.value }
    }
    return thin(s)
}

private val HOLE = Regex("\\{([A-Za-z0-9_]+)\\}")

fun UI.has(id: String): Boolean = id in Copy.native || id in DeckData.deck

/** The lines of a long text («how.text»); an empty one stands between two groups. */
fun UI.paras(id: String): List<String> = t(id).split("\n")

/** The label of a control as this film shows it: «Тепло» or «Фильтр», «Контраст» or «Градация», … */
fun UI.label(id: String, film: Any? = null): String {
    if (id !in Fmt.FORMAT) return id
    if (isBw(film)) {
        if (id == "temp") return t("ctl.filter")
        if (id == "grade") return t("ctl.gradation")
    }
    return t("ctl.$id")
}

private fun isBw(film: Any?): Boolean = filmRec(film)?.type == "bw"

/** The readout of «окно»: the number part and the direction word ("" when there is none). */
data class Readout(val num: String, val word: String)

/** The ends of a scale as text. */
data class RangeText(val min: String, val max: String)

/** UI.fmt. Values are shown values: a number, or for "film" and "paper" an id or a record. */
object Fmt {
    // kind: pct | ev | signed (whole numbers) | signed2 (two decimals) | whole | times | format | paper | film
    internal class F(val kind: String, val words: String? = null, val wordsBw: String? = null, val given: Boolean = false)

    internal val FORMAT: Map<String, F> = linkedMapOf(
        "film" to F("film"),
        "strength" to F("pct"),
        "exposure" to F("ev"),
        "temp" to F("signed", "word.temp", "word.filter"),
        "tint" to F("signed", "word.tint"),
        "push" to F("signed2", "word.push"),
        "chroma" to F("signed", "word.chroma"),
        "paper" to F("paper"),
        "density" to F("signed2", "word.density"),
        "grade" to F("signed", "word.grade"),          // black-and-white: «Градация», see cell
        "lamp" to F("signed2", "word.lamp"),
        "grain" to F("whole", given = true),
        "grainSize" to F("format", given = true),
        "halation" to F("whole", given = true),
        "halationRadius" to F("times", given = true),
        "bloom" to F("whole", given = true),
        "vignette" to F("whole"),
    )

    /** Decimal comma, minus U+2212, zero is «0» without a sign, «+» on positive values when signed. */
    fun number(v: Any?, decimals: Int = 0, signed: Boolean = false): String {
        val k = StrictMath.pow(10.0, decimals.toDouble())
        val r = jsRound(toNumber(v) * k) / k
        if (r.isNaN() || r.isInfinite() || r == 0.0) return "0"
        return (if (r < 0) MINUS else if (signed) "+" else "") + toFixed(abs(r), decimals).replace('.', ',')
    }

    /** A half grade as the darkroom writes it: 0, ½, 1, 1½, … */
    fun half(h: Double): String {
        val whole = floor(h + 1e-9)
        return if (h - whole > 0.25) (if (whole == 0.0) "" else jsNumber(whole)) + "\u00BD" else jsNumber(whole)
    }

    private fun formatText(v: Any?): String {
        val n = toNumber(v)
        for (s in UI.formatStops) if (abs(n - s.v) <= 0.005 + 1e-9) return UI.t(s.name)
        val text = number(v, 2, false)
        return TIMES + if (text == "0") "0,00" else text
    }

    private fun filmOf(v: Any?, film: Any?): FilmRecord? = filmRec(v ?: film)
    private fun paperOf(v: Any?): PaperRecord? = v as? PaperRecord ?: FilmLab.paperById(v as? String)

    /** The number part of a control, as in the cells: «+0,30», «80 %», «2½», «35 мм», «×1,40», a short name. */
    fun cell(id: String, v: Any?, film: Any? = null): String {
        val f = FORMAT[id] ?: return jsString(v)
        return when (f.kind) {
            "film" -> filmOf(v, film)?.short ?: ""
            "paper" -> paperOf(v)?.short ?: ""
            "pct" -> thin(number(v, 0, false) + THIN + "%")
            "ev", "signed2" -> number(v, 2, true)
            "signed" -> if (id == "grade" && isBw(film)) half(Grade.half(toNumber(v))) else number(v, 0, true)
            "whole" -> number(v, 0, false)
            "times" -> TIMES + toFixed(abs(toNumber(v)), 2).replace('.', ',')
            else -> formatText(v)
        }
    }

    /** [touched] == false on a film-given control gives the word «как у плёнки» (State.read passes it for you). */
    fun read(id: String, v: Any?, film: Any? = null, touched: Boolean? = null): Readout {
        val f = FORMAT[id]
        val num = cell(id, v, film)
        if (f == null) return Readout(num, "")
        if (f.kind == "ev") return Readout(thin("$num${THIN}EV"), "")
        if (id == "grade" && isBw(film)) {
            val h = Grade.half(toNumber(v))
            return Readout(num, UI.t(if (h < 1.5) "word.soft" else if (h > 3) "word.hard" else "word.normal"))
        }
        if (f.words != null) {
            val words = if (f.wordsBw != null && isBw(film)) f.wordsBw else f.words
            val n = toNumber(v)
            val r = if (f.kind == "signed2") jsRound(n * 100) else jsRound(n)
            val key = words + if (r > 0) ".plus" else if (r < 0) ".minus" else ".zero"
            return Readout(num, if (UI.has(key)) UI.t(key) else "")
        }
        return Readout(num, if (f.given && touched == false) UI.t("word.film") else "")
    }

    /** The name alone in capitals, for tags and the formula: «ЗЕРНО», «ЭКСП», «ФИЛЬТР». */
    fun name(id: String, film: Any? = null): String =
        if (id == "exposure") UI.t("ctl.exposure.code") else UI.label(id, film).uppercase()

    /** One item of the edge formula: «ЭКСП +0,30», «СИЛА 80», a paper's or a film's code. */
    fun code(id: String, v: Any?, film: Any? = null): String {
        val f = FORMAT[id] ?: return jsString(v)
        if (f.kind == "film") return filmOf(v, film)?.code ?: ""
        if (f.kind == "paper") return paperOf(v)?.code ?: ""
        return name(id, film) + " " + if (f.kind == "pct") number(v, 0, false) else cell(id, v, film).uppercase()
    }

    /** The ends of the scale as text: UI.t("kp.range", "min" to r.min, "max" to r.max) → «от −3 до +3». */
    fun range(id: String, film: Any? = null): RangeText {
        val c = UI.control(id, film)
        val lo = c?.min
        val hi = c?.max
        if (lo == null || hi == null) return RangeText("", "")
        fun end(v: Double): String {
            val kind = FORMAT.getValue(id).kind
            return if (kind == "times" || kind == "format" || (id == "grade" && isBw(film))) cell(id, v, film)
            else number(v, 0, lo < 0)
        }
        return RangeText(end(lo), end(hi))
    }
}

// ---- Icons

/**
 * One icon: strokes of 1.5 px with round caps in the current colour, on a box of [width] × [height].
 * [body] is the SVG markup inside; [shapes] the same for a canvas.
 */
data class Icon(val name: String, val width: Int, val height: Int, val body: String) {
    val shapes: List<IconShape> by lazy { IconShape.of(body) }
}

/**
 * One shape of an icon as SVG path data (rectangles and circles are written as paths).
 * [fill] is null (not filled), "currentColor", "var(--tick)" or "var(--safe)"; [stroke] is the line width or 0.
 */
data class IconShape(val d: String, val fill: String?, val stroke: Double, val opacity: Double) {
    internal companion object {
        private val TAG = Regex("<(/?)([a-z]+)([^>]*?)/?>")
        private val ATTR = Regex("([a-z0-9-]+)=\"([^\"]*)\"")

        fun of(body: String): List<IconShape> {
            val out = ArrayList<IconShape>()
            var group: Map<String, String> = emptyMap()
            for (m in TAG.findAll(body)) {
                val own = ATTR.findAll(m.groupValues[3]).associate { it.groupValues[1] to it.groupValues[2] }
                val tag = m.groupValues[2]
                if (tag == "g") { group = if (m.groupValues[1] == "/") emptyMap() else own; continue }
                fun n(k: String) = own.getValue(k).toDouble()
                fun s(v: Double) = jsNumber(fix(v))
                val d = when (tag) {
                    "path" -> own.getValue("d")
                    "rect" -> "M${s(n("x"))} ${s(n("y"))}h${s(n("width"))}v${s(n("height"))}h${s(-n("width"))}z"
                    "circle" -> { val r = s(n("r")); "M${s(n("cx") - n("r"))} ${s(n("cy"))}a$r $r 0 1 0 ${s(2 * n("r"))} 0a$r $r 0 1 0 ${s(-2 * n("r"))} 0z" }
                    else -> continue
                }
                val all = group + own
                out.add(IconShape(d, all["fill"], if (all["stroke"] == "none") 0.0 else all["stroke-width"]?.toDouble() ?: 1.5, all["opacity"]?.toDouble() ?: 1.0))
            }
            return out
        }
    }
}

private fun svg(cls: String, w: Int, h: Int, body: String): String =
    "<svg class=\"$cls\" viewBox=\"0 0 $w $h\" width=\"$w\" height=\"$h\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.5\"" +
        " stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\" focusable=\"false\">$body</svg>"

/** The record of an icon, for drawing; null and one warning for an unknown name. */
fun UI.iconOf(name: String): Icon? = DeckData.icons[name].also { if (it == null) warnOnce("icon:$name", "copy: no icon named \"$name\"") }

/** The same icon as the mockup's inline SVG markup. */
fun UI.icon(name: String): String = iconOf(name)?.let { svg("ic ic-$name", it.width, it.height, it.body) } ?: ""

/** SVG path data of the 20 × 16 curve of a paper tile; rank 0 is the softest of n papers. */
fun UI.curvePath(rank: Int, n: Int): String {
    var a = 3 + if (n > 1) 6.0 * maxOf(0, minOf(n - 1, rank)) / (n - 1) else 0.0
    a = jsRound(a * 100) / 100
    val b = jsRound((18 - a) * 100) / 100
    return "M2 14C${jsNumber(a)} 14 ${jsNumber(b)} 2 18 2"
}

fun UI.curveGlyph(rank: Int, n: Int): String = svg("ic ic-curve", 20, 16, "<path d=\"${curvePath(rank, n)}\"/>")
