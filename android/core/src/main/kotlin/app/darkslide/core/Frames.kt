package app.darkslide.core

/*
 * js/controls.js, second half: the arithmetic of a frame. Nothing here emits anything.
 */

/** Numbers of a frame under their names; every name is always present. */
class Values internal constructor(names: List<String>) {
    private val map = LinkedHashMap<String, Double>().apply { names.forEach { put(it, 0.0) } }
    operator fun get(key: String): Double = map.getValue(key)
    operator fun set(key: String, v: Double) { require(key in map) { "no value named $key" }; map[key] = v }
    fun toMap(): Map<String, Double> = LinkedHashMap(map)
    internal fun take(o: Values) { for (k in map.keys) map[k] = o[k] }
    internal fun sameAs(o: Values): Boolean = map.all { (k, v) -> v == o[k] }
}

/** What is selected: the open place and control, the control last used in every place, the face each two-faced cell shows. */
class Selection internal constructor(var place: String = "film", var control: String = "film") {
    val last: MutableMap<String, String> = LinkedHashMap(FIRST)
    /** "grain" → "grain" | "grainSize", "halation" → "halation" | "halationRadius". */
    val faces: MutableMap<String, String> = linkedMapOf("grain" to "grain", "halation" to "halation")

    internal fun copy(): Selection = Selection(place, control).also { it.last.putAll(last); it.faces.putAll(faces) }
    fun toJson(): Map<String, Any?> = linkedMapOf("place" to place, "control" to control, "last" to LinkedHashMap(last), "faces" to LinkedHashMap(faces))
}

/**
 * A frame. Numbers are in the units shown, except recipe["print"], which keeps the engine's sign
 * (density = −print, lamp = +print). Read a frame freely; change the current one only through State.
 */
class Frame internal constructor(var film: String) {
    var paperHand: String? = null
    /** The number of the own recipe whose values the frame holds, or null. */
    var ownId: Int? = null
    var strength: Double = 100.0
    /** exposure, temp, tint */
    val light = Values(Ids.light)
    /** push, chroma, print, grade, grain, grainSize, halation, halationRadius, bloom, vignette */
    val recipe = Values(Ids.recipe)
    /** The film-given controls the user has left away from the film's default. */
    val touched: MutableSet<String> = LinkedHashSet()
    var sel = Selection()

    /** Everything but the selection, from another frame. */
    internal fun put(s: Frame) {
        film = s.film
        paperHand = s.paperHand
        ownId = s.ownId
        strength = s.strength
        light.take(s.light)
        recipe.take(s.recipe)
        val t = s.touched.toList()
        touched.clear()
        touched.addAll(t)
    }

    internal fun sameRecipe(o: Frame): Boolean =
        film == o.film && paperHand == o.paperHand && strength == o.strength && recipe.sameAs(o.recipe) && touched == o.touched

    /** Equal in everything history keeps (all but the selection). */
    internal fun same(o: Frame): Boolean = sameRecipe(o) && ownId == o.ownId && light.sameAs(o.light)

    fun toJson(withSel: Boolean = true): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>("film" to film, "paperHand" to paperHand, "ownId" to ownId, "strength" to strength,
            "light" to light.toMap(), "recipe" to recipe.toMap(), "touched" to touchedJson(touched))
        if (withSel) out["sel"] = sel.toJson()
        return out
    }
}

internal fun touchedJson(touched: Set<String>): Map<String, Any?> = Ids.given.associateWith { it in touched }

/** Which control a place opens on when nothing is remembered. */
internal val FIRST: Map<String, String> = linkedMapOf("film" to "film", "light" to "exposure", "dev" to "push", "print" to "density", "texture" to "grain")

/** A saved recipe, «Своя N». */
data class Own(val id: Int, val name: String, val film: String, val paperHand: String?, val strength: Double, val recipe: Map<String, Double>, val touched: Set<String>) {
    fun toJson(): Map<String, Any?> = linkedMapOf("id" to id, "name" to name, "film" to film, "paperHand" to paperHand,
        "strength" to strength, "recipe" to recipe, "touched" to touchedJson(touched))

    /** The recipe as a frame with neutral light. */
    internal fun frame(): Frame = Frame(film).also { f ->
        f.paperHand = paperHand
        f.strength = strength
        for ((k, v) in recipe) f.recipe[k] = v
        f.touched.addAll(touched)
    }

    internal companion object {
        fun of(id: Int, name: String, f: Frame) = Own(id, name, f.film, f.paperHand, f.strength, f.recipe.toMap(), f.touched.toSet())
    }
}

/** What the engine needs for a frame: strength is 0…1, params the thirteen engine parameters by name. */
class EngineLook(val film: FilmRecord?, val paper: PaperRecord?, val params: Map<String, Double>, val strength: Double)

internal fun roundShown(c: Raw, v: Double): Double = clamp(fix(jsRound(v / c.fine!!) * c.fine), c.min!!, c.max!!)

/** The film's papers, soft to hard. */
fun UI.papersOf(film: Any?): List<PaperRecord> =
    filmRec(film)?.papers.orEmpty().mapNotNull { FilmLab.paperById(it) }.sortedBy { it.hardness }

/** The paper in force: the hand-picked one if the film lists it, else the usual one; null for slide film. */
fun UI.paperOf(frame: Frame, film: Any? = frame.film): PaperRecord? {
    val f = filmRec(film)
    if (f == null || f.type == "slide") return null
    val hand = frame.paperHand
    if (hand != null && hand in f.papers) FilmLab.paperById(hand)?.let { return it }
    return FilmLab.paperById(f.paper)
}

fun UI.frameCopy(frame: Frame): Frame = Frame(frame.film).also { it.put(frame); it.sel = frame.sel.copy() }

/** Every value at its default for this film, nothing touched, «Плёнка» selected; null for an unknown film. */
fun UI.frameNew(filmId: Any?): Frame? {
    val film = filmRec(filmId) ?: return null
    return Frame(film.id).also { f -> Ids.given.forEach { f.recipe[it] = givenDefault(it, film) } }
}

/** The shown value: a Double, a film id, or a paper id (null for slide film); null for an unknown control. */
fun UI.frameGet(frame: Frame, id: String): Any? {
    val c = CONTROLS[id] ?: return null
    return when (c.store) {
        "film" -> frame.film
        "paper" -> paperOf(frame)?.id
        "strength" -> frame.strength
        "light" -> frame.light[c.key!!]
        else -> fix(c.sign * frame.recipe[c.key!!])
    }
}

/**
 * Writes a shown value INTO this frame: clamps, rounds to the fine step, sets the touched flag, clears ownId when a
 * recipe value changed. paper: the usual one or null lets go of the hand-picked one. Returns the shown value.
 */
fun UI.frameSet(frame: Frame, id: String, v: Any?): Any? {
    val c = CONTROLS[id] ?: return null
    val film = filmRec(frame.film)
    if (c.store == "film") return frame.film
    if (frame.film == UI.NONE) return frameGet(frame, id)      // the photo as shot takes no values
    if (c.store == "paper") {
        val hand = (v as? String)?.takeIf { film != null && it != film.paper && FilmLab.paperById(it) != null }
        if (hand != frame.paperHand) { frame.paperHand = hand; frame.ownId = null }
        return frameGet(frame, "paper")
    }
    val shown = roundShown(c, finite(v) ?: return frameGet(frame, id))
    if (c.store == "strength") {
        if (frame.strength != shown) { frame.strength = shown; frame.ownId = null }
        return shown
    }
    val key = c.key!!
    if (c.store == "light") {
        frame.light[key] = shown                     // the light is not part of a recipe: ownId stays
        return shown
    }
    val stored = fix(c.sign * shown)
    if (frame.recipe[key] != stored) { frame.recipe[key] = stored; frame.ownId = null }
    if (id in Ids.given) {
        // touched exactly when the value was left away from the film's default
        val touched = shown != givenDefault(id, film)
        if ((id in frame.touched) != touched) {
            if (touched) frame.touched.add(id) else frame.touched.remove(id)
            frame.ownId = null
        }
    }
    return shown
}

fun UI.frameWith(frame: Frame, id: String, v: Any?): Frame = frameCopy(frame).also { frameSet(it, id, v) }

/**
 * Film change: untouched film-given values take the new film's defaults; all else stays; ownId clears. «Оригинал» takes
 * everything away; what is selected is not part of that.
 */
fun UI.frameWithFilm(frame: Frame, filmId: Any?): Frame {
    val f = frameCopy(frame)
    val film = filmRec(filmId) ?: return f
    if (film.id == NONE) return frameNew(film)!!.also { it.sel = f.sel }
    f.film = film.id
    f.ownId = null
    Ids.given.forEach { if (it !in f.touched) f.recipe[it] = givenDefault(it, film) }
    return f
}

/** An own recipe replaces exactly the recipe: film, paper, strength, values, touched flags. The light stays. */
fun UI.frameWithOwn(frame: Frame, own: Own?): Frame {
    val f = frameCopy(frame)
    if (own == null || own.film == NONE) return f
    val src = frameNormal(own.toJson()) ?: return f
    f.film = src.film
    f.paperHand = src.paperHand
    f.strength = src.strength
    f.recipe.take(src.recipe)
    f.touched.clear()
    f.touched.addAll(src.touched)
    f.ownId = own.id
    return f
}

private fun neutralize(f: Frame, id: String) {
    val c = CONTROLS[id] ?: return
    if (c.store == "film") return
    if (c.store == "paper") { f.paperHand = null; return }
    val n = c.neutral!!
    when (c.store) {
        "strength" -> f.strength = n
        "light" -> f.light[c.key!!] = n
        else -> f.recipe[c.key!!] = fix(c.sign * n)
    }
}

/** The frame a hold shows: without one control (kind "control") or the corrections of a place (kind "place"). */
fun UI.frameWithout(frame: Frame, kind: String, arg: String): Frame {
    val f = frameCopy(frame)
    if (kind == "control") neutralize(f, arg)
    else if (kind == "place") place(arg, f.film)?.controls?.forEach { neutralize(f, it) }
    return f
}

/** Differs from its default (paper: the one in force is not the film's usual one); false for a control the film lacks. */
fun UI.frameModified(frame: Frame, id: String): Boolean {
    val film = filmRec(frame.film)
    if (film == null || !available(id, film) || id == "film") return false
    // a hand-picked paper that happens to be this film's usual one waits, as it waits on a film that does not list it
    if (id == "paper") return paperOf(frame, film).let { it != null && it.id != film.paper }
    return frameGet(frame, id) as Double != defaultOf(id, film) as Double
}

fun UI.placeModified(frame: Frame, placeId: String): Boolean =
    place(placeId, frame.film)?.controls?.any { frameModified(frame, it) } ?: false

/** The control to select in a place: the wanted one when the film has it; density and lamp stand in for each other; null where there is none. */
fun UI.selResolve(frame: Frame, placeId: String, wanted: String?): String? {
    val pl = place(placeId, frame.film) ?: return null
    return when {
        wanted != null && wanted in pl.controls -> wanted
        wanted == "density" && "lamp" in pl.controls -> "lamp"
        wanted == "lamp" && "density" in pl.controls -> "density"
        else -> pl.first
    }
}

/** A frame read from stored JSON, made safe: every number valid, every part present; null when the film is unknown. */
fun UI.frameNormal(data: Any?): Frame? {
    if (!isObject(data)) return null
    val film = filmRec(prop(data, "film") as? String) ?: return null
    val f = frameNew(film)!!
    if (film.id == NONE) return f                 // it has one form, whatever else was stored
    val light = prop(data, "light")
    val recipe = prop(data, "recipe")
    val touched = prop(data, "touched")
    f.paperHand = (prop(data, "paperHand") as? String)?.takeIf { FilmLab.paperById(it) != null }
    f.ownId = finite(prop(data, "ownId"))?.let { wholeId(it) }
    finite(prop(data, "strength"))?.let { f.strength = roundShown(CONTROLS.getValue("strength"), it) }
    for (k in Ids.light) finite(prop(light, k))?.let { f.light[k] = roundShown(CONTROLS.getValue(k), it) }
    for (k in Ids.recipe) finite(prop(recipe, k))?.let { f.recipe[k] = roundShown(CONTROLS.getValue(if (k == "print") "lamp" else k), it) }
    // an untouched value follows the film: that is what the flag means
    for (k in Ids.given) if (prop(touched, k) == true) f.touched.add(k) else f.recipe[k] = givenDefault(k, film)
    val sel = prop(data, "sel")
    if (isObject(sel)) {
        val s = f.sel
        val last = prop(sel, "last")
        for (p in Ids.places) (prop(last, p) as? String)?.let { if (CONTROLS[it]?.place == p) s.last[p] = it }
        val faces = prop(sel, "faces")
        if (prop(faces, "grain") == "grainSize") s.faces["grain"] = "grainSize"
        if (prop(faces, "halation") == "halationRadius") s.faces["halation"] = "halationRadius"
        s.place = (prop(sel, "place") as? String)?.takeIf { it in Ids.places } ?: "film"
        val want = (prop(sel, "control") as? String)?.takeIf { it in CONTROLS } ?: s.last[s.place]
        s.control = selResolve(f, s.place, want)!!
        s.last[s.place] = s.control
        s.turn(s.control)
    }
    return f
}

/** Remembers which face its cell shows. */
internal fun Selection.turn(control: String) {
    if (control == "grain" || control == "grainSize") faces["grain"] = control
    if (control == "halation" || control == "halationRadius") faces["halation"] = control
}

/**
 * Shown values become the engine's units; tint and chroma are 0 for black-and-white film. Without a film the engine still
 * wants one: the catalogue's first, at strength 0, which it draws as the untouched original.
 */
fun UI.toEngine(frame: Frame): EngineLook {
    val none = frame.film == NONE
    val film = if (none) FilmLab.films[0] else filmRec(frame.film)
    val bw = film?.type == "bw"
    val l = frame.light
    val r = frame.recipe
    return EngineLook(film, paperOf(frame, film), linkedMapOf(
        "exposure" to l["exposure"],
        "temp" to l["temp"] / 100,
        "tint" to if (bw) 0.0 else l["tint"] / 100,
        "push" to r["push"],
        "chroma" to if (bw) 0.0 else r["chroma"] / 100,
        "print" to r["print"],
        "grade" to r["grade"] / 100,
        "grain" to r["grain"] / 100,
        "grainSize" to r["grainSize"],
        "halation" to r["halation"] / 100,
        "halationRadius" to r["halationRadius"],
        "bloom" to r["bloom"] / 100,
        "vignette" to r["vignette"] / 100,
    ), if (none) 0.0 else frame.strength / 100)
}
