package app.darkslide.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/*
 * js/controls.js, first half: the table of places and controls, «Градация», «Проба» and the geometry of the tape.
 * The arithmetic of a frame is in Frames.kt.
 */

private const val LENGTH = 640.0                 // every range is 640 px long

/** UI.ids */
object Ids {
    val places: List<String> = listOf("film", "light", "dev", "print", "texture")
    val light: List<String> = listOf("exposure", "temp", "tint")
    val recipe: List<String> = listOf("push", "chroma", "print", "grade", "grain", "grainSize", "halation", "halationRadius", "bloom", "vignette")
    val given: List<String> = listOf("grain", "grainSize", "halation", "halationRadius", "bloom")
    val controls: List<String> get() = CONTROLS.keys.toList()
}

/** The gears of the tape. */
object Gear {
    const val COARSE = "coarse"
    const val FINE = "fine"
}

/** A stop of «Формат»: name is a copy id. */
data class Named(val v: Double, val name: String)

internal val FORMAT_STOPS = listOf(
    Named(0.5, "fmt.67"), Named(0.65, "fmt.645"), Named(1.0, "fmt.35"), Named(1.4, "fmt.half"), Named(2.0, "fmt.110"),
)

data class Seat(val v: Double, val half: Double, val name: String, val end: Boolean)

/** UI.grade: «Градация», the stored grade (−100…100) and the Harman grades of a black-and-white paper. */
object Grade {
    // Harman gradients of the grades 0 to 4, linear between; 1.0 is grade 00
    private val HARMAN = doubleArrayOf(1.1, 1.4, 1.65, 2.0, 3.0)

    fun gradient(v: Double): Double = 1.65 * StrictMath.pow(2.0, 0.5 * v / 100)

    /** The Harman grade; 2 at v = 0. */
    fun harman(v: Double): Double {
        val g = gradient(v)
        if (g <= HARMAN[0]) return maxOf(-1.0, (g - HARMAN[0]) / (HARMAN[0] - 1.0))
        for (i in 0 until HARMAN.size - 1) {
            if (g <= HARMAN[i + 1]) return i + (g - HARMAN[i]) / (HARMAN[i + 1] - HARMAN[i])
        }
        return (HARMAN.size - 1).toDouble()
    }

    /** The nearest half grade, 0…3.5. */
    fun half(v: Double): Double = clamp(jsRound(harman(v) * 2) / 2, 0.0, 3.5)

    /** The stored grade whose paper has this Harman grade, clamped to the scale. */
    fun fromHarman(g: Double): Double {
        val top = HARMAN.size - 1
        val gr = if (g <= 0) HARMAN[0] + clamp(g, -1.0, 0.0) * (HARMAN[0] - 1.0)
        else if (g >= top) HARMAN[top]
        else {
            val i = floor(g).toInt()
            HARMAN[i] + (g - i) * (HARMAN[i + 1] - HARMAN[i])
        }
        return clamp(jsRound(200 * log2(gr / 1.65)), -100.0, 100.0) + 0.0
    }

    /** Seats of the tape as stored values; the two ends read «0» and «3½». */
    val seats: List<Seat> = listOf(
        -100.0 to 0.0, -80.0 to 0.5, -47.0 to 1.0, -23.0 to 1.5, 0.0 to 2.0, 29.0 to 2.5, 56.0 to 3.0, 100.0 to 3.5,
    ).map { (v, h) -> Seat(v, h, Fmt.half(h), v == -100.0 || v == 100.0) }
}

// ---- The table

// step: v + k · step; set: fixed values; stops; mul: v × 2^(k ÷ 4); whole: five whole-frame prints
internal class Proba(val step: Double = 0.0, val set: List<Double>? = null, val stops: Boolean = false, val mul: Boolean = false, val whole: Boolean = false)

private val ALL = listOf("negative", "slide", "bw")
private val COLOUR = listOf("negative", "slide")
private val PRINTED = listOf("negative", "bw")

/**
 * store, key, sign: where the shown value lives in a frame (frame[store][key] × sign). engine, gain: the engine
 * parameter and its factor. minor, major, numeral: graduations of the tape in coarse gear. def null: the film's own.
 */
internal class Raw(
    val place: String, val kind: String, val store: String, val key: String? = null, val sign: Int = 1,
    val min: Double? = null, val max: Double? = null, val coarse: Double? = null, val fine: Double? = null,
    val def: Double? = null, val neutral: Double? = null, val engine: String? = null, val gain: Double = 1.0,
    val minor: Double = 0.0, val major: Double = 0.0, val numeral: Double = 0.0,
    val proba: Proba? = null, val keypad: Boolean = false, val face: String? = null, val faceOf: String? = null,
    val types: List<String> = ALL,
)

private fun hundred(place: String, store: String, key: String, step: Double, types: List<String>) = Raw(
    place, "linear", store, key, min = -100.0, max = 100.0, coarse = 1.0, fine = 1.0, def = 0.0, neutral = 0.0,
    engine = key, gain = 0.01, minor = 5.0, major = 25.0, numeral = 50.0, proba = Proba(step), keypad = true, types = types)

private fun stopsOf(place: String, store: String, key: String, end: Double, proba: Proba, types: List<String> = ALL, sign: Int = 1) = Raw(
    place, "linear", store, key, sign, min = -end, max = end, coarse = 0.05, fine = 0.01, def = 0.0, neutral = 0.0,
    engine = key, gain = 1.0, minor = 0.1, major = 0.5, numeral = 1.0, proba = proba, keypad = true, types = types)

private fun amount(key: String, def: Double?, proba: Proba, face: String? = null) = Raw(
    "texture", "linear", "recipe", key, min = 0.0, max = 100.0, coarse = 1.0, fine = 1.0, def = def, neutral = 0.0,
    engine = key, gain = 0.01, minor = 2.0, major = 10.0, numeral = 20.0, proba = proba, keypad = true, face = face)

internal val CONTROLS: Map<String, Raw> = linkedMapOf(
    "film" to Raw("film", "film", "film"),
    "strength" to Raw("film", "linear", "strength", min = 0.0, max = 100.0, coarse = 1.0, fine = 1.0, def = 100.0, neutral = 100.0,
        minor = 2.0, major = 10.0, numeral = 20.0, proba = Proba(20.0), keypad = true),

    "exposure" to stopsOf("light", "light", "exposure", 3.0, Proba(0.5)),
    "temp" to hundred("light", "light", "temp", 20.0, ALL),
    "tint" to hundred("light", "light", "tint", 20.0, COLOUR),

    "push" to stopsOf("dev", "recipe", "push", 2.0, Proba(set = listOf(-2.0, -1.0, 0.0, 1.0, 2.0))),
    "chroma" to hundred("dev", "recipe", "chroma", 25.0, COLOUR),

    "paper" to Raw("print", "paper", "paper", types = PRINTED),
    "density" to stopsOf("print", "recipe", "print", 2.0, Proba(0.5), PRINTED, -1),
    "grade" to hundred("print", "recipe", "grade", 30.0, PRINTED),
    "lamp" to stopsOf("print", "recipe", "print", 2.0, Proba(0.5), listOf("slide")),

    "grain" to amount("grain", null, Proba(15.0), "grainSize"),
    "grainSize" to Raw("texture", "stops", "recipe", "grainSize", min = 0.5, max = 2.0, coarse = 0.0, fine = 0.01, neutral = 1.0,
        engine = "grainSize", proba = Proba(stops = true), faceOf = "grain"),
    "halation" to amount("halation", null, Proba(20.0), "halationRadius"),
    "halationRadius" to Raw("texture", "log", "recipe", "halationRadius", min = 0.5, max = 2.0, coarse = 0.05, fine = 0.01, neutral = 1.0,
        engine = "halationRadius", proba = Proba(mul = true), keypad = true, faceOf = "halation"),
    "bloom" to amount("bloom", null, Proba(15.0)),
    "vignette" to amount("vignette", 0.0, Proba(20.0, whole = true)),
)

private fun hundredths(v: Double): Double = jsRound(v * 100)

/** Does this film show this control? */
internal fun available(id: String, film: FilmRecord?): Boolean {
    val c = CONTROLS[id] ?: return false
    if (film == null) return false
    if (id == "film") return true
    if (film.type !in c.types) return false
    return id != "paper" || film.papers.size > 1
}

/** The film's own value for a film-given control, as shown. */
internal fun givenDefault(id: String, film: FilmRecord?): Double {
    val d = finite(film?.defaults?.get(id)) ?: FilmLab.DEFAULT_PARAMS[id] ?: 0.0
    val c = CONTROLS.getValue(id)
    return clamp(fix(if (c.gain == 0.01) jsRound(d * 100) else d), c.min!!, c.max!!)
}

/** The default as shown: a Double; a film id for "film"; a paper id (null for slide film) for "paper". */
fun UI.defaultOf(id: String, film: Any? = null): Any? {
    val c = CONTROLS[id] ?: return null
    val f = filmRec(film)
    return when {
        id == "film" -> f?.id
        id == "paper" -> f?.paper
        c.def == null -> givenDefault(id, f)
        else -> c.def
    }
}

/** What a hold shows: 0, ×1 for grainSize and halationRadius, 100 for strength, the usual paper. */
fun UI.neutralOf(id: String, film: Any? = null): Any? {
    val c = CONTROLS[id] ?: return null
    return if (id == "film" || id == "paper") defaultOf(id, film) else c.neutral
}

/** The record of a control as a film shows it. The number fields are null for "film" and "paper". */
data class Control(
    val id: String, val place: String,
    /** "film", "paper", "linear", "log", "stops" («Формат») or "seats" («Градация»). */
    val kind: String,
    val label: String, val labelId: String,
    /** This film has the control. */
    val available: Boolean,
    val min: Double?, val max: Double?,
    /** 0 for stops and seats: the next stop or seat. */
    val coarse: Double?, val fine: Double?,
    val decimals: Int, val signed: Boolean,
    val def: Any?, val neutral: Any?,
    /** Carries a touched flag. */
    val given: Boolean,
    val face: String?, val faceOf: String?,
    /** May be typed. */
    val keypad: Boolean,
    /** Has a test strip; [whole]: as five whole-frame prints. */
    val proba: Boolean, val whole: Boolean,
    val store: String, val key: String?, val sign: Int, val engine: String?, val gain: Double,
)

private val controlCache = HashMap<String, Control>()
private val placesCache = HashMap<String, List<Place>>()
private val scaleCache = HashMap<String, Scale>()

internal fun clearCaches() { controlCache.clear(); placesCache.clear(); scaleCache.clear() }

/** null for an unknown id. [film] may be omitted for fields that do not depend on it. */
fun UI.control(id: String?, film: Any? = null): Control? {
    val c = CONTROLS[id ?: return null] ?: return null
    val f = filmRec(film)
    return controlCache.getOrPut(id + "|" + (f?.id ?: "")) {
        val bw = f?.type == "bw"
        val seats = id == "grade" && bw
        Control(
            id = id, place = c.place, kind = if (seats) "seats" else c.kind,
            label = label(id, f), labelId = if (bw && id == "temp") "ctl.filter" else if (seats) "ctl.gradation" else "ctl.$id",
            available = if (f != null) available(id, f) else true,
            min = c.min, max = c.max, coarse = if (seats) 0.0 else c.coarse, fine = c.fine,
            decimals = if (c.fine != null && c.fine < 1) 2 else 0, signed = c.min != null && c.min < 0,
            def = defaultOf(id, f), neutral = neutralOf(id, f), given = id in Ids.given,
            face = c.face, faceOf = c.faceOf, keypad = !seats && c.keypad, proba = c.proba != null, whole = c.proba?.whole == true,
            store = c.store, key = c.key, sign = c.sign, engine = c.engine, gain = c.gain,
        )
    }
}

// ---- Places

/** A cell of «ручки»; face is the control behind it or null. */
data class Cell(val id: String, val face: String?)

data class Place(
    val id: String, val label: String, val labelId: String,
    /** In walking order, second faces included. */
    val controls: List<String>,
    val cells: List<Cell>,
    /** The control selected when nothing is remembered; null in a place that waits for a film. */
    val first: String?,
    /** Copy id of the passive note ("slide.note") or null. */
    val note: String?,
) {
    /** Nothing in it until the frame has a film: every place but «Плёнка» at [UI.NONE]. */
    val waits: Boolean get() = controls.isEmpty()
}

/** The five places of this film, in rail order. */
fun UI.places(film: Any?): List<Place> {
    val f = filmRec(film)
    val type = f?.type ?: "negative"
    val many = f != null && f.papers.size > 1
    return placesCache.getOrPut(type + if (many) "+" else "") {
        fun place(id: String, labelId: String, ids: List<String>, first: String?, note: String? = null) = Place(
            id, t(labelId), labelId, ids,
            ids.filter { CONTROLS.getValue(it).faceOf == null }.map { Cell(it, CONTROLS.getValue(it).face) }, first, note)
        val bw = type == "bw"
        val slide = type == "slide"
        // the five stations stay on the rail; without a film only the first one has anything
        if (type == UI.NONE) return@getOrPut listOf(place("film", "place.film", listOf("film"), "film")) +
            listOf("light", "dev", "print", "texture").map { place(it, "place.$it", emptyList(), null) }
        val print = if (slide) listOf("lamp") else if (many) listOf("paper", "density", "grade") else listOf("density", "grade")
        listOf(
            place("film", "place.film", listOf("film", "strength"), "film"),
            place("light", "place.light", if (bw) listOf("exposure", "temp") else listOf("exposure", "temp", "tint"), "exposure"),
            place("dev", "place.dev", if (bw) listOf("push") else listOf("push", "chroma"), "push"),
            place("print", if (slide) "place.projector" else "place.print", print, if (slide) "lamp" else "density", if (slide) "slide.note" else null),
            place("texture", "place.texture", listOf("grain", "grainSize", "halation", "halationRadius", "bloom", "vignette"), "grain"),
        )
    }
}

fun UI.place(placeId: String?, film: Any?): Place? = places(film).firstOrNull { it.id == placeId }

/** The place a control lives in. */
fun UI.placeOf(id: String): String? = CONTROLS[id]?.place

// ---- «Проба»

// Five consecutive members of a list around the index 'at', centred where the list allows.
private fun fiveAround(list: List<Double>, at: Int): List<Double> {
    val from = maxOf(0, minOf(at - 2, maxOf(0, list.size - 5)))
    return list.subList(from, minOf(from + 5, list.size))
}

/** The five values of «Проба» around v as shown values; null for a control without a test strip. */
fun UI.probaSteps(id: String, v: Any?, film: Any? = null): List<Double>? {
    val c = CONTROLS[id] ?: return null
    val p = c.proba ?: return null
    val f = filmRec(film)
    var n = finite(v) ?: defaultOf(id, f) as Double
    if (p.set != null) return p.set
    if (p.stops) return FORMAT_STOPS.map { it.v }
    if (id == "grade" && f?.type == "bw") {
        val list = Grade.seats.map { it.v }
        var best = 0
        for (i in 1 until list.size) if (abs(list[i] - n) < abs(list[best] - n)) best = i
        return fiveAround(list, best)
    }
    n = roundShown(c, n)
    // five consecutive k that include 0 and keep every value in range, centred when possible
    val min = c.min!!
    val max = c.max!!
    val lo: Double
    val hi: Double
    if (p.mul) {
        lo = ceil(4 * log2(min / n) - 1e-9)
        hi = floor(4 * log2(max / n) + 1e-9)
    } else {
        lo = ceil((min - n) / p.step - 1e-9)
        hi = floor((max - n) / p.step + 1e-9)
    }
    val k = clamp(-2.0, maxOf(lo, -4.0), minOf(hi - 4, 0.0))
    return List(5) { i ->
        clamp(fix(if (p.mul) n * StrictMath.pow(2.0, (k + i) / 4) else n + (k + i) * p.step), min, max)
    }
}

// ---- The tape

/** A named place of the tape: a stop of «Формат» or a seat of «Градация»; name is the text itself. */
data class Stop(val v: Double, val p: Double, val name: String, val end: Boolean)

/** A graduation: kind is "minor", "major" or "end". */
data class Tick(val v: Double, val p: Double, val kind: String, val label: String?)

/** The tape of a control; null for film and paper. */
fun UI.scale(id: String, film: Any? = null): Scale? {
    val f = filmRec(film)
    val c = control(id, f) ?: return null
    if (c.kind == "film" || c.kind == "paper") return null
    return scaleCache.getOrPut(id + "|" + (f?.id ?: "")) { Scale(c, CONTROLS.getValue(id)) }
}

class Scale internal constructor(private val c: Control, private val raw: Raw) {
    val id: String = c.id
    val kind: String = c.kind
    val min: Double = c.min!!
    val max: Double = c.max!!
    /** The default: the notch. */
    val def: Double = c.def as Double
    val length: Double = LENGTH
    val coarse: Double = c.coarse!!
    val fine: Double = c.fine!!
    /** True for «Формат» and «Градация». */
    val named: Boolean = c.kind == "stops" || c.kind == "seats"
    private val log = c.kind == "log" || c.kind == "stops"

    val stops: List<Stop>? = when (c.kind) {
        "stops" -> FORMAT_STOPS.map { Stop(it.v, p(it.v), UI.t(it.name), it.v == min || it.v == max) }
        "seats" -> Grade.seats.map { Stop(it.v, p(it.v), it.name, it.end) }
        else -> null
    }

    /** Position of a value on the 640 px range, not clamped. */
    fun p(v: Double): Double = if (log) LENGTH / 2 * (1 + log2(v)) else (v - min) * LENGTH / (max - min)

    /** The inverse of [p], clamped to the range, not rounded. */
    fun v(p: Double): Double =
        clamp(if (log) StrictMath.pow(2.0, p / (LENGTH / 2) - 1) else min + p * (max - min) / LENGTH, min, max)

    fun clamp(v: Double): Double = clamp(v, min, max)

    /** Clamped and rounded to the step of the gear. Named scales have no coarse step: see [snap]. */
    fun round(v: Double, gear: String): Double {
        val s = if (gear == Gear.FINE || coarse == 0.0) fine else coarse
        return clamp(fix(jsRound(v / s) * s), min, max)
    }

    private fun nextOf(values: List<Double>, v: Double, dir: Int): Double =
        (if (dir > 0) values.firstOrNull { it > v + 1e-9 } else values.lastOrNull { it < v - 1e-9 }) ?: clamp(v)

    private fun nextMultiple(v: Double, s: Double, dir: Int): Double {
        val k = v / s
        val n = if (dir > 0) floor(k + 1e-6) + 1 else ceil(k - 1e-6) - 1
        return clamp(fix(n * s), min, max)
    }

    /** The next value for «−» (dir −1) and «+» (dir +1); at an end the value itself. */
    fun step(v: Double, dir: Int, gear: String): Double {
        val d = if (dir < 0) -1 else 1
        if (gear != Gear.FINE && named) return nextOf(stops!!.map { it.v }, v, d)
        return nextMultiple(v, if (gear == Gear.FINE) fine else coarse, d)
    }

    /** The next major graduation. */
    fun page(v: Double, dir: Int): Double {
        val d = if (dir < 0) -1 else 1
        if (named) return nextOf(stops!!.map { it.v }, v, d)
        if (kind == "log") return nextOf(PAGES, v, d)
        return nextMultiple(v, raw.major, d)
    }

    /** The nearest stop or seat by position; the rounded value on other scales. */
    fun snap(v: Double): Double {
        if (!named) return round(v, Gear.FINE)
        val at = p(clamp(v))
        var best = stops!![0]
        for (s in stops) if (abs(s.p - at) < abs(best.p - at)) best = s
        return best.v
    }

    // Numerals of the tape: whole numbers where the step is whole, «+» on signed scales.
    private fun numeral(v: Double, decimals: Int): String {
        val text = Fmt.number(v, decimals, c.signed)
        if (decimals != 0 && text == "0") return text
        return (if (log) "\u00D7" else "") + text
    }

    // Fine gear: a numeral stands on every multiple (in hundredths) of the smallest of 1, 2, 5 × 10ⁿ that keeps
    // neighbours at least 56 px apart at that place of the ten times magnified tape.
    private fun fineEvery(v: Double): Double {
        val steps = if (fine >= 1) WHOLE_STEPS else SMALL_STEPS
        return steps.firstOrNull { e ->
            val s = e / 100
            val b = if (v + s <= max) v + s else v - s
            abs(p(b) - p(v)) * 10 >= 56
        } ?: steps.last()
    }

    // every null: as fineEvery says
    private fun gridTicks(minor: Double, major: Double, every: Double?, decimals: Int, lo: Double, hi: Double, labelled: Boolean): List<Tick> {
        val m = hundredths(minor)
        val mj = hundredths(major)
        val ev = every?.let { hundredths(it) }
        val from = ceil(hundredths(lo) / m - 1e-9).toInt()
        val to = floor(hundredths(hi) / m + 1e-9).toInt()
        return (from..to).map { k ->
            val h = k * m + 0.0
            val v = h / 100
            val e = ev ?: fineEvery(v)
            Tick(v, p(v), if (h == hundredths(min) || h == hundredths(max)) "end" else if (h % mj == 0.0) "major" else "minor",
                if (labelled && h % e == 0.0) numeral(v, if (ev == null && e < 10) 2 else decimals) else null)
        }
    }

    // Stops and seats lie over a grid: where one falls on a graduation it replaces it.
    private fun withStops(grid: List<Tick>, lo: Double, hi: Double): List<Tick> {
        val list = grid.toMutableList()
        for (s in stops!!) {
            if (s.v < lo - 1e-9 || s.v > hi + 1e-9) continue
            val tick = Tick(s.v, s.p, if (s.end) "end" else "major", s.name)
            val i = list.indexOfFirst { abs(it.v - s.v) < 1e-9 }
            if (i >= 0) list[i] = tick else list.add(tick)
        }
        return list.sortedBy { it.v }
    }

    /**
     * Graduations whose values lie in from…to (default: the whole range). "fine" gives those of the ten times
     * magnified tape; p stays in the 640 px range (multiply by ten yourself).
     */
    fun ticks(gear: String, from: Double? = null, to: Double? = null): List<Tick> {
        val lo = if (from == null) min else maxOf(min, from)
        val hi = if (to == null) max else minOf(max, to)
        if (!(lo <= hi)) return emptyList()
        if (gear == Gear.FINE) {
            // whole-unit scales 1 / 5, the others 0,01 / 0,05; numerals as fineEvery says
            val list = if (fine >= 1) gridTicks(1.0, 5.0, null, 0, lo, hi, kind != "seats") else gridTicks(0.01, 0.05, null, 1, lo, hi, true)
            return if (named) withStops(list, lo, hi) else list
        }
        if (named) return withStops(emptyList(), lo, hi)
        if (kind == "log") {
            // a graduation every tenth of a doubling; major at ×0,71, ×1, ×1,41
            return (0..20).mapNotNull { k ->
                val v = StrictMath.pow(2.0, k / 10.0 - 1)
                if (v < lo - 1e-9 || v > hi + 1e-9) null
                else Tick(v, p(v), if (k == 0 || k == 20) "end" else if (k % 5 == 0) "major" else "minor",
                    if (k % 10 == 0) "\u00D7" + Fmt.number(v, if (v < 1) 1 else 0, false) else null)
            }
        }
        return gridTicks(raw.minor, raw.major, raw.numeral, if (raw.numeral < 1) 1 else 0, lo, hi, true)
    }

    private companion object {
        // the major graduations of «Радиус» between the two ends
        val PAGES = listOf(0.5, 0.71, 1.0, 1.41, 2.0)
        // the steps between two numerals of the fine tape, in hundredths
        val WHOLE_STEPS = listOf(100.0, 200.0, 500.0, 1000.0)
        val SMALL_STEPS = listOf(1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0)
    }
}
