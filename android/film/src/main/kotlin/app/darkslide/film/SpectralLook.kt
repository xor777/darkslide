package app.darkslide.film

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** What counts as black when a paper's white and black are put at their places on the screen. */
internal enum class Black {
    /** All the dye the paper can make. */
    PAPER,

    /** A print of an unexposed frame. */
    FRAME,
}

/** A film on a medium with the settings its tables depend on; films and papers go by the names of their profiles. */
internal data class SpectralChoice(
    val film: String,
    /** Null for a slide, which is seen directly. */
    val paper: String?,
    /** In stops, -2..2. */
    val push: Float = 0f,
    /** Saturation, -1..1. */
    val chroma: Float = 0f,
    /** Enlarger filters in CC on top of the neutral ones; unlike those they show in grey. */
    val magenta: Float = 0f,
    val yellow: Float = 0f,
    val black: Black = Black.PAPER,
    /** A slide keeps its own tint in grey, and only the lightness of grey is set. */
    val cast: Boolean = false,
)

/** How a medium's white, black and grey reach the screen. */
internal class Finish(
    /** The line Y' = scale Y + shift that puts white and black at their codes. */
    val scale: Double,
    val shift: Double,
    /** Log exposure of the paper, or density of the slide, that shows as neutral mid grey behind that line. */
    val grey: DoubleArray,
)

/** The numbers a shader needs beside the tables. */
internal class SpectralUniforms(
    val slide: Boolean,
    /** Slides: added to the layers' log exposure. */
    val filmOff: DoubleArray,
    /** Slides: what the silver of a layer is counted down from. */
    val silver: DoubleArray,
    /** The medium's densest: the end of the view cube, and on slides the limit of what the spread may give. */
    val dmax: DoubleArray,
    /** By rows: row k, column m says how much the silver of layer k holds back layer m. */
    val couplers: DoubleArray,
    /** Negatives: added to the paper's log exposure. */
    val off: DoubleArray,
    val grey: DoubleArray,
    val grade: Double,
    val spread: Double,
    /** In stops, plus is lighter. Slides have [lamp] in its place. */
    val print: Double,
    val lamp: Double,
    /** By rows: XYZ to linear sRGB. */
    val view: DoubleArray,
    val finishScale: Double,
    val finishShift: Double,
)

/**
 * What goes with the tables of [SpectralTables]: white, black and grey of a medium, the offsets that keep grey neutral at
 * every push and saturation, and the laws of the controls. The twin of sections 5, 7 and 8 of prototype/js/spectral.js.
 * Grey is solved on the tables as a shader reads them, half floats and filter fractions of 8 bits included; the exposure
 * table alone is mixed in full, because the shader mixes its texels itself.
 */
internal object SpectralLook {
    const val GREY = LookMaths.MID_GREY

    /** Clear paper on the screen, of 255. */
    private const val WHITE_CODE = 250.0

    /** The paper's darkest on the screen, of 255. */
    private val BLACK_CODE = mapOf(
        "kodak_portra_endura" to 7.9, "kodak_ektacolor_edge" to 13.0, "fujifilm_crystal_archive_typeii" to 5.2,
        "kodak_endura_premier" to 3.7, "kodak_2383" to 0.8, "kodak_2393" to 0.16,
    )

    // ---- controls -------------------------------------------------------------------------------

    /** Light that comes back through the film's base, per layer, by the film's antihalation; and at the control's end. */
    private val HALATION = mapOf(
        "strong" to doubleArrayOf(0.015, 0.005, 0.0), "weak" to doubleArrayOf(0.08, 0.02, 0.0), "none" to doubleArrayOf(0.3, 0.1, 0.015),
    )
    private val HALATION_TOP = mapOf(
        "strong" to doubleArrayOf(0.3, 0.1, 0.015), "weak" to doubleArrayOf(0.3, 0.1, 0.015), "none" to doubleArrayOf(0.42, 0.14, 0.021),
    )

    /**
     * The control's value h (0..1) at a film whose own value is [own]: nothing at 0, the class's strength at [own], the
     * most at 1. A film whose own value is 0 has no place for the class's strength: it goes from nothing to the most.
     */
    fun halation(antihalation: String, h: Float, own: Float): DoubleArray {
        val a = HALATION.getValue(antihalation)
        val top = HALATION_TOP.getValue(antihalation)
        val v = h.toDouble()
        val at = own.toDouble()
        return DoubleArray(3) {
            when {
                at <= 0 -> top[it] * v.pow(1.5)
                v <= at -> a[it] * (v / at).pow(1.5)
                else -> a[it] + (top[it] - a[it]) * ((v - at) / (1 - at)).pow(1.5)
            }
        }
    }

    // ---- reading tables as a shader does ----------------------------------------------------------

    /** A texture's filter knows 256 steps between two texels. */
    fun fraction(f: Double): Double = LookMaths.jsRound(f * 256) / 256

    /** Reads a row of a strip that spans lo..hi. */
    fun readStrip(t: Table, row: Int, lo: Double, hi: Double, x: DoubleArray): DoubleArray {
        val last = t.width - 1
        return DoubleArray(3) { c ->
            val p = LookMaths.clamp((x[c] - lo) / (hi - lo), 0.0, 1.0) * last
            val i = min(p.toInt(), last - 1)
            val f = fraction(p - i)
            t.at(row * t.width + i, c) * (1 - f) + t.at(row * t.width + i + 1, c) * f
        }
    }

    fun readCube(t: Table, lo: DoubleArray, hi: DoubleArray, d: DoubleArray): DoubleArray {
        val n = t.width
        val i = IntArray(3)
        val f = DoubleArray(3)
        for (c in 0 until 3) {
            val p = LookMaths.clamp((d[c] - lo[c]) / (hi[c] - lo[c]), 0.0, 1.0) * (n - 1)
            i[c] = min(p.toInt(), n - 2)
            f[c] = fraction(p - i[c])
        }
        val out = DoubleArray(3)
        for (corner in 0 until 8) {
            val x = corner and 1
            val y = corner shr 1 and 1
            val z = corner shr 2
            val w = (if (x == 1) f[0] else 1 - f[0]) * (if (y == 1) f[1] else 1 - f[1]) * (if (z == 1) f[2] else 1 - f[2])
            val texel = ((i[2] + z) * n + i[1] + y) * n + i[0] + x
            for (c in 0 until 3) out[c] += w * t.at(texel, c)
        }
        return out
    }

    /**
     * Log exposure of the film's layers for a colour of linear sRGB. Node (u, v) of the film's table is the colour
     * (u, v (1 - u), (1 - u)(1 - v)); it holds square roots, and the light's amount is a factor. The four texels around a
     * place are mixed in full, without the steps of a texture's filter: the shader reads them one by one.
     */
    fun logExposure(film: FilmProfile, r: Double, g: Double, b: Double): DoubleArray {
        val t = film.exposure
        val last = t.width - 1
        val s = r + g + b + 1e-9
        val x = LookMaths.clamp(r / s, 0.0, 1.0) * last
        val y = LookMaths.clamp(g / max(g + b, 1e-9), 0.0, 1.0) * last
        val i = min(x.toInt(), last - 1)
        val j = min(y.toInt(), last - 1)
        val fx = x - i
        val fy = y - j
        val o = j * t.width + i
        return DoubleArray(3) { c ->
            val v = (t.at(o, c) * (1 - fx) + t.at(o + 1, c) * fx) * (1 - fy) +
                (t.at(o + t.width, c) * (1 - fx) + t.at(o + t.width + 1, c) * fx) * fy
            log10(max(v * v * s, 0.0) + SpectralTables.TINY)
        }
    }

    /** Layer exposure to the film's dye density, with couplers. */
    fun develop(film: FilmProfile, strip: FilmStrip, x: DoubleArray): DoubleArray {
        val s = readStrip(strip.table, 0, SpectralTables.STRIP_LO, SpectralTables.STRIP_HI, x)
        for (k in 0 until 3) s[k] = (if (film.positive) strip.tops[k] - s[k] else s[k]) * strip.amount
        val left = DoubleArray(3) { m -> x[m] - s[0] * film.couplers[0][m] - s[1] * film.couplers[1][m] - s[2] * film.couplers[2][m] }
        return readStrip(strip.table, 1, SpectralTables.STRIP_LO, SpectralTables.STRIP_HI, left)
    }

    fun readPrint(film: FilmProfile, cube: Table, density: DoubleArray): DoubleArray =
        readCube(cube, DoubleArray(3) { SpectralTables.PRINT_LO }, SpectralTables.printTop(film), density)

    fun readPaper(strip: Table, y: DoubleArray): DoubleArray =
        readStrip(strip, 0, SpectralTables.PAPER_LO, SpectralTables.PAPER_HI, y)

    /** Linear sRGB of the medium at a density, before white and black are set. */
    fun see(medium: Medium, cube: Table, density: DoubleArray): DoubleArray {
        val v = readCube(cube, DoubleArray(3), medium.dmax, density)
        for (c in 0 until 3) v[c] = SpectralTables.pow10(v[c])
        return times(medium.view.matrix, v)
    }

    fun finished(f: Finish, rgb: DoubleArray): DoubleArray {
        val y = luminance(rgb)
        val k = max(f.scale * y + f.shift, 0.0) / max(y, 1e-6)
        return DoubleArray(3) { rgb[it] * k }
    }

    // ---- white, black and grey ----------------------------------------------------------------------

    /** For a paper, or for a slide when [strip] is null. The film counts, and must be there, only with [Black.FRAME]. */
    fun finish(pack: SpectralPack, medium: Medium, view: Table, strip: Table?, film: FilmProfile?, black: Black): Finish {
        fun seen(d: DoubleArray): Double {
            val xyz = SpectralTables.through(medium.dyes, medium.band, SpectralTables.viewWeights(medium), d)
            for (c in 0 until 3) xyz[c] += SpectralTables.TINY
            return luminance(times(medium.view.matrix, xyz))
        }
        val white = seen(DoubleArray(3))
        val wanted = decode(WHITE_CODE / 255)
        val line: Finish
        if (medium is PaperProfile) {
            val dark = if (black == Black.PAPER) medium.dmax else frame(pack, requireNotNull(film), medium)
            val scale = (wanted - decode(BLACK_CODE.getValue(medium.name) / 255)) / (white - seen(dark))
            line = Finish(scale, wanted - scale * white, DoubleArray(3))
        } else {
            line = Finish(wanted / white, 0.0, DoubleArray(3))          // a slide keeps its own black
        }
        val target = DoubleArray(3) { log10(GREY) }
        fun shown(d: DoubleArray): DoubleArray {
            val v = finished(line, see(medium, view, d))
            for (c in 0 until 3) v[c] = log10(max(v[c], 1e-6))
            return v
        }
        val grey = if (strip != null) solve(DoubleArray(3), target) { shown(readPaper(strip, it)) }
        else solve(DoubleArray(3) { 0.6 }, target) { shown(it) }
        return Finish(line.scale, line.shift, grey)
    }

    /** The paper's density behind clear film. Its curves are read between the nodes of the profiles, as spektrafilm does. */
    private fun frame(pack: SpectralPack, film: FilmProfile, paper: PaperProfile): DoubleArray {
        val y = printed(pack, film, paper, 0f, 0f, DoubleArray(3))
        return DoubleArray(3) { c ->
            val p = LookMaths.clamp((y[c] - SpectralPack.FIRST) / SpectralPack.STEP, 0.0, SpectralPack.NODES - 1.0)
            val i = min(p.toInt(), SpectralPack.NODES - 2)
            val from = SpectralTables.paperDensity(paper, c, SpectralPack.FIRST + i * SpectralPack.STEP)
            from + (p - i) * (SpectralTables.paperDensity(paper, c, SpectralPack.FIRST + (i + 1) * SpectralPack.STEP) - from)
        }
    }

    /** The paper's log exposure behind a film density, summed over wavelengths. */
    private fun printed(
        pack: SpectralPack, film: FilmProfile, paper: PaperProfile, magenta: Float, yellow: Float, density: DoubleArray,
    ): DoubleArray {
        val weights = SpectralTables.enlarger(pack, film, paper, magenta.toDouble(), yellow.toDouble())
        val light = SpectralTables.through(film.dyes, film.band, weights, density)
        return DoubleArray(3) { log10(light[it] + SpectralTables.TINY) }
    }

    /** Negatives: what brings the print of grey to the paper's grey. A wanted filter is left to show. */
    fun paperOffset(
        pack: SpectralPack, film: FilmProfile, paper: PaperProfile, strip: FilmStrip, cube: Table, finish: Finish,
        magenta: Float, yellow: Float,
    ): DoubleArray {
        val density = develop(film, strip, logExposure(film, GREY, GREY, GREY))
        val y = readPrint(film, cube, density)
        val off = DoubleArray(3) { finish.grey[it] - y[it] }
        if (magenta != 0f || yellow != 0f) {
            val wish = printed(pack, film, paper, magenta, yellow, density)
            val without = printed(pack, film, paper, 0f, 0f, density)
            for (c in 0 until 3) off[c] += wish[c] - without[c]
        }
        return off
    }

    /** Slides: the shift of log exposure that brings grey to the slide's grey, or with [cast] only to its lightness. */
    fun filmOffset(film: FilmProfile, strip: FilmStrip, view: Table, finish: Finish, cast: Boolean): DoubleArray {
        val x = logExposure(film, GREY, GREY, GREY)
        if (!cast) return solve(DoubleArray(3), finish.grey) { v -> develop(film, strip, DoubleArray(3) { x[it] + v[it] }) }
        var lo = -1.0
        var hi = 1.0                                                    // more light makes a slide lighter
        repeat(40) {
            val mid = (lo + hi) / 2
            val rgb = finished(finish, see(film, view, develop(film, strip, DoubleArray(3) { x[it] + mid })))
            if (luminance(rgb) < GREY) lo = mid else hi = mid
        }
        return DoubleArray(3) { (lo + hi) / 2 }
    }

    /** Newton's steps for three unknowns: x with fn(x) = wanted. */
    private inline fun solve(from: DoubleArray, wanted: DoubleArray, fn: (DoubleArray) -> DoubleArray): DoubleArray {
        val x = from.copyOf()
        for (n in 0 until 8) {
            val miss = fn(x)
            for (i in 0 until 3) miss[i] -= wanted[i]
            if (max(abs(miss[0]), max(abs(miss[1]), abs(miss[2]))) < 1e-7) break
            val slope = DoubleArray(9)
            for (j in 0 until 3) {
                val y = x.copyOf()
                y[j] += 0.01
                val moved = fn(y)
                for (i in 0 until 3) slope[i * 3 + j] = (moved[i] - wanted[i] - miss[i]) / 0.01
            }
            val step = times(inverse(slope), miss)
            for (k in 0 until 3) x[k] -= LookMaths.clamp(step[k], -0.3, 0.3)
        }
        return x
    }

    // ---- pieces ---------------------------------------------------------------------------------------

    /** Share of red, green and blue in the luminance. */
    val LUMA = doubleArrayOf(0.2126, 0.7152, 0.0722)

    private fun luminance(rgb: DoubleArray) = LUMA[0] * rgb[0] + LUMA[1] * rgb[1] + LUMA[2] * rgb[2]

    private fun decode(v: Double) = if (v <= 0.0031308 * 12.92) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)

    /** A matrix by rows times a column. */
    fun times(m: DoubleArray, v: DoubleArray) = DoubleArray(3) { m[it * 3] * v[0] + m[it * 3 + 1] * v[1] + m[it * 3 + 2] * v[2] }

    fun inverse(m: DoubleArray): DoubleArray {
        val a = m[4] * m[8] - m[5] * m[7]
        val b = m[5] * m[6] - m[3] * m[8]
        val c = m[3] * m[7] - m[4] * m[6]
        val det = m[0] * a + m[1] * b + m[2] * c
        return doubleArrayOf(
            a / det, (m[2] * m[7] - m[1] * m[8]) / det, (m[1] * m[5] - m[2] * m[4]) / det,
            b / det, (m[0] * m[8] - m[2] * m[6]) / det, (m[2] * m[3] - m[0] * m[5]) / det,
            c / det, (m[1] * m[6] - m[0] * m[7]) / det, (m[0] * m[4] - m[1] * m[3]) / det,
        )
    }
}
