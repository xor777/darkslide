package app.darkslide.core

import kotlin.math.abs

/*
 * js/recipe.js: the formula of the edge line, the recipe as text and its parser, the sentences of «В этом кадре»,
 * the labels of history steps.
 */

private val TEXTURE = listOf("grain", "grainSize", "halation", "halationRadius", "bloom", "vignette")

// ---- The formula

/** One item of the formula: the line is lead + text + tail of every part. */
data class FormulaPart(val id: String, val lead: String, val text: String, val tail: String)

data class Formula(val text: String, val parts: List<FormulaPart>)

/** The edge formula in path order, modified controls only: «CINESTILL 800T (ЭКСП +0,30) › 2383 · ЗЕРНО 35». */
fun UI.formula(frame: Frame): Formula {
    val film = filmRec(frame.film) ?: return Formula("", emptyList())
    val parts = ArrayList<FormulaPart>()
    fun mod(id: String) = frameModified(frame, id)
    fun add(id: String, lead: String, text: String, tail: String = "") { parts.add(FormulaPart(id, lead, text, tail)) }
    // ordinary spaces only: the line is one row of a monospaced face and is never wrapped
    fun code(id: String) = Fmt.code(id, frameGet(frame, id), film).replace('\u00A0', ' ').replace('\u202F', ' ')
    fun item(id: String) = add(id, " \u00B7 ", code(id))

    add("film", "", film.code)
    if (film.id == NONE) return Formula(film.code, parts)
    val light = listOf("exposure", "temp", "tint").filter(::mod)     // the frame's own values, in parentheses
    light.forEachIndexed { i, id -> add(id, if (i == 0) " (" else " \u00B7 ", code(id), if (i == light.size - 1) ")" else "") }
    listOf("strength", "push", "chroma").forEach { if (mod(it)) item(it) }
    if (film.type == "slide") {
        if (mod("lamp")) item("lamp")
    } else {
        add("paper", " \u203A ", paperOf(frame, film)?.code ?: "")   // «›» says "printed on"; a slide is not printed
        if (film.type == "bw") {
            if (mod("grade")) add("grade", " ", Fmt.cell("grade", frameGet(frame, "grade"), film))
            if (mod("density")) item("density")
        } else {
            if (mod("density")) item("density")
            if (mod("grade")) item("grade")
        }
    }
    TEXTURE.forEach { if (mod(it)) item(it) }
    return Formula(parts.joinToString("") { it.lead + it.text + it.tail }, parts)
}

// ---- The recipe as text

/** What [Recipe.parse] understood. patch: control id → shown value (a Double, or an id for film and paper). */
data class Parsed(val patch: Map<String, Any>, val understood: Int, val skipped: Int)

/** UI.recipe */
object Recipe {
    private fun keyOf(id: String, film: FilmRecord) = UI.label(id, film).lowercase()

    /** The recipe as plain text, lines separated by '\n'. */
    fun text(frame: Frame): String {
        val film = filmRec(frame.film) ?: return ""
        val lines = arrayListOf(UI.t("recipe.head"), keyOf("film", film) + ": " + film.name)
        (listOf("strength", "push", "chroma", "paper", "density", "grade", "lamp") + TEXTURE).filter { available(it, film) }
            .mapTo(lines) { keyOf(it, film) + ": " + Fmt.cell(it, UI.frameGet(frame, it), film) }
        return lines.joinToString("\n")
    }

    /** The lines of the light, shown under the recipe: the light stays with the frame. */
    fun lightLines(frame: Frame): List<String> {
        val film = filmRec(frame.film) ?: return emptyList()
        return UI.place("light", film)!!.controls.map { keyOf(it, film) + ": " + Fmt.cell(it, UI.frameGet(frame, it), film) }
    }

    // Lower case, «ё» as «е», every run of spaces as one ordinary space.
    private fun norm(s: String): String {
        val b = StringBuilder()
        for (c in s.lowercase()) {
            if (isJsSpace(c)) { if (b.isNotEmpty() && b.last() != ' ') b.append(' ') } else b.append(if (c == '\u0451') '\u0435' else c)
        }
        return b.trimEnd(' ').toString()
    }

    private fun bare(s: String): String = norm(s).filter { it in '0'..'9' || it in 'a'..'z' || it in '\u0430'..'\u044F' }

    // Key of a line → control id; both faces of a control are understood whatever the film. The light is known
    // and deliberately not taken: it stays with the frame.
    private val keys: Map<String, String?> by lazy {
        val out = LinkedHashMap<String, String?>()
        for (id in listOf("film", "strength", "push", "chroma", "paper", "density", "lamp", "grade", "gradation", "grain", "grainSize",
            "halation", "halationRadius", "bloom", "vignette")) out[norm(UI.t("ctl.$id"))] = id
        for (id in listOf("exposure", "temp", "filter", "tint")) out[norm(UI.t("ctl.$id"))] = null
        out
    }

    private val NUMBER = Regex("^([+\\-\u2212\u2013\u2014]?)[ ]*([0-9]+(?:[.,][0-9]+)?)?[ ]*(\u00BD)?")

    // «+0,30 EV», «−8», «80 %», «×1,40», «~2½», «½» → a number, or null
    private fun parseNumber(text: String): Double? {
        var s = norm(text)
        if (s.startsWith('~') || s.startsWith('\u2248')) s = s.substring(1).trimStart(' ')
        if (s.isNotEmpty() && s[0] in "\u00D7x\u0445*") s = s.substring(1).trimStart(' ')
        val m = NUMBER.find(s) ?: return null
        val digits = m.groups[2]?.value
        val half = m.groups[3] != null
        if (digits == null && !half) return null
        var n = digits?.replace(',', '.')?.toDouble() ?: 0.0
        if (half) n += 0.5
        if (n.isInfinite()) return null
        val sign = m.groupValues[1]
        return if (sign != "" && sign != "+") -n else n
    }

    private class Entry(val id: String, val names: List<String>)

    private fun findRecord(list: List<Entry>, value: String): String? {
        val want = norm(value).let { if (it.startsWith('~')) it.substring(1).trimStart(' ') else it }
        if (want.isEmpty()) return null
        val loose = bare(want)
        return (list.firstOrNull { r -> r.names.any { norm(it) == want } } ?: list.firstOrNull { r -> r.names.any { bare(it) == loose } })?.id
    }

    private fun parseFormat(value: String): Double? {
        val v = norm(value).replace(" ", "").replace('x', '\u00D7').replace('\u0445', '\u00D7').replace('*', '\u00D7').replace('.', ',')
        return when (v) {
            "6\u00D77" -> 0.5
            "6\u00D74,5", "645" -> 0.65
            "35\u043C\u043C", "35mm", "35" -> 1.0
            "110" -> 2.0
            norm(UI.t("fmt.half")) -> 1.4
            else -> parseNumber(value)
        }
    }

    private fun parseGradation(value: String): Double? {
        val h = parseNumber(value) ?: return null
        return Grade.seats.firstOrNull { abs(it.half - h) < 0.01 }?.v ?: Grade.fromHarman(h)
    }

    /** Lines of the light, unknown keys and values that cannot be read count as skipped; empty lines and the captions do not count. */
    fun parse(source: String?): Parsed {
        val patch = LinkedHashMap<String, Any>()
        var understood = 0
        var skipped = 0
        // by letters alone: «Свет — в рецепт не входит» of an older recipe is the caption of today without its dash
        val ignore = listOf("recipe.head", "recipe.head.old", "recipe.frame", "recipe.frame.old").map { bare(UI.t(it)) }
        for (line in (source ?: "").replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val plain = norm(line)
            if (plain.isEmpty() || bare(line) in ignore) continue
            val at = line.indexOf(':')
            var id = if (at < 0) null else keys[norm(line.substring(0, at))]
            if (id == null) { skipped++; continue }
            val value = line.substring(at + 1)
            // the mockup finds this word in every JavaScript object and counts the line as understood; it writes nothing
            if (id == "grainSize" && norm(value).replace(" ", "") == "constructor") { understood++; continue }
            var v: Any? = when (id) {
                "film" -> findRecord((FilmLab.films + UI.filmOf(UI.NONE)!!).map { Entry(it.id, listOf(it.name, it.short, it.code, it.id)) }, value)
                "paper" -> findRecord(FilmLab.papers.map { Entry(it.id, listOf(it.name, it.short, it.code, it.id)) }, value)
                "grainSize" -> parseFormat(value)
                "gradation" -> { id = "grade"; parseGradation(value) }
                else -> parseNumber(value)
            }
            if (v is Double) v = UI.scale(id, null)!!.round(v, Gear.FINE)
            if (v == null) { skipped++; continue }
            patch[id] = v
            understood++
        }
        return Parsed(patch, understood, skipped)
    }

    /**
     * A copy of the frame with the patch applied: the film first, so that untouched values follow it and the touched
     * flags of the values after it are judged against the new film.
     */
    fun apply(frame: Frame, patch: Map<String, Any?>?): Frame {
        var f = UI.frameCopy(frame)
        if (patch == null) return f
        // the same film again is no film change: an own recipe stays applied until a value differs
        // «Оригинал» takes no values: the lines after it, or on it, change nothing
        val film = patch["film"] as? String
        if (film != null && film != f.film && filmRec(film) != null) f = UI.frameWithFilm(f, film)
        for (id in listOf("strength", "push", "chroma", "density", "lamp", "grade") + TEXTURE) {
            (patch[id] as? Number)?.let { UI.frameSet(f, id, it) }
        }
        if (patch.containsKey("paper")) UI.frameSet(f, "paper", patch["paper"])
        return f
    }

    /** The sentences of «В этом кадре» on the label card, in order; none without a film. */
    fun facts(frame: Frame): List<String> {
        val film = filmRec(frame.film)?.takeIf { it.id != UI.NONE } ?: return emptyList()
        val out = ArrayList<String>()
        if (film.type == "slide") {
            out.add(UI.t("label.fact.slide"))
        } else {
            UI.paperOf(frame, film)?.let { paper ->
                out.add(UI.t(if (UI.frameModified(frame, "paper")) "label.fact.hand" else "label.fact.usual", "short" to paper.short))
                if (paper.note.isNotEmpty() && paper.note != "\u2026") out.add(paper.note)
            }
        }
        if (frame.strength != 100.0) out.add(UI.t("label.fact.strength", "n" to frame.strength))
        for (id in Ids.given) if (UI.frameModified(frame, id)) {
            out.add(UI.t("label.fact.changed", "name" to UI.label(id, film),
                "v" to Fmt.cell(id, UI.frameGet(frame, id), film), "d" to Fmt.cell(id, UI.defaultOf(id, film), film)))
        }
        // «Остальное — как у плёнки» would be untrue while another control of the recipe is changed
        val more = listOf("push", "chroma", "density", "lamp", "grade", "vignette").any { UI.frameModified(frame, it) }
        out.add(UI.t(if (more) "label.fact.rest.more" else "label.fact.rest"))
        return out
    }
}

// ---- History labels

/** A piece of a step label: text, or an icon to draw (UI.iconOf("arrow")); exactly one of the two is set. */
data class Part(val text: String? = null, val icon: String? = null)

/** «Зерно 31», the arrow, «35»; or one text part («Плёнка Gold 200»). */
fun UI.stepLabel(step: Step?): List<Part> {
    val l = step?.label ?: return emptyList()
    if (l.text != null) return listOf(Part(l.text))
    val id = l.id!!
    val film = step.state.film
    val was = Fmt.cell(id, l.from, film)
    val now = Fmt.cell(id, l.to, film)
    // the same reading twice: the value alone, no arrow from a number to itself
    if (was == now) return listOf(Part(label(id, film) + " " + now))
    return listOf(Part(label(id, film) + " " + was), Part(icon = "arrow"), Part(now))
}

/** Parts as one string with « → », for a content description. */
fun UI.partsText(parts: List<Part>): String = parts.joinToString(" ") { if (it.icon != null) "\u2192" else it.text!! }

fun UI.stepText(step: Step?): String = partsText(stepLabel(step))

/**
 * The message after an undo ("undo": «Отменено: Зерно 31 → 35») or a redo ("redo": «Возвращено: Зерно 31 → 35»):
 * the step is named exactly as «История» names it.
 */
fun UI.undoLine(kind: String, step: Step?): List<Part> {
    val parts = stepLabel(step)
    val lead = t(if (kind == "redo") "undo.redo" else "undo.undo", "step" to "")
    val first = parts.firstOrNull()?.text ?: return listOf(Part(lead)) + parts
    return listOf(Part(lead + first)) + parts.drop(1)
}
