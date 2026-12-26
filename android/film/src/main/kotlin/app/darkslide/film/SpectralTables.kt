package app.darkslide.film

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Half floats as their 16 bits. */
internal object Half {
    const val ONE: Short = 0x3C00

    /** 2^(10 - e) for the exponents -14..16. */
    private val SCALE = DoubleArray(31) { 2.0.pow(24 - it) }

    /** 2^(e - 15) for the stored exponents 1..31. */
    private val POWER = DoubleArray(32) { 2.0.pow(it - 15) }

    /** The nearest one; a value half way goes up. NaN and what does not fit are errors. */
    fun of(v: Double): Short {
        val sign = if (v < 0) 0x8000 else 0
        val a = abs(v)
        require(a < 65520) { "spectral: $v does not fit a half float" }
        var e = max(Math.getExponent(a), -14)
        var m = (a * SCALE[e + 14] + 0.5).toInt()
        if (m == 2048) {
            m = 1024
            e++
        }
        return (if (m < 1024) sign or m else sign or ((e + 15) shl 10) or (m - 1024)).toShort()
    }

    fun toDouble(bits: Short): Double {
        val h = bits.toInt()
        val e = h shr 10 and 31
        val m = h and 1023
        val a = if (e != 0) (1 + m / 1024.0) * POWER[e] else m / 16777216.0
        return if (h and 0x8000 != 0) -a else a
    }
}

/**
 * A table as a texture is uploaded: half floats, x first, then y, then z, [channels] to a texel. Of four the last is 1.
 * Nobody writes into it once it is made.
 */
internal class Table(val width: Int, val height: Int, val depth: Int, val channels: Int, val half: ShortArray) {
    fun at(texel: Int, channel: Int): Double = Half.toDouble(half[texel * channels + channel])
}

/** The film's strip and what push and saturation mean for this film beside it. */
internal class FilmStrip(
    /** Row 0: the measured curves; row 1: those the film would have without couplers. */
    val table: Table,
    /** Strength of the couplers, 1 is the measured one. */
    val amount: Double,
    /** How far the layers are spread around their mean behind the film. */
    val spread: Double,
    /** The densest each layer gets at this push. */
    val tops: DoubleArray,
    /** The smallest step of the inner axis, as a share of a step of the outer one: it must stay above 0. */
    val rises: Double,
)

/**
 * The tables a shader reads in place of sums over wavelengths. The twin of section 6 of prototype/js/spectral.js: the same
 * steps in the same order in double precision, so that both sides round to the same half floats. The model is
 * spektrafilm's, https://github.com/andreavolpato/spektrafilm. Pure: no Android classes.
 *
 * Every builder takes [raw], a place for the values before rounding, three to a texel, which only tests ask for.
 */
internal object SpectralTables {
    /** Rises when a table or a picture made from the same settings changes. */
    const val REV = 1

    const val STRIP = 1024

    /** The strip has four texels to a step of the curves, so that every node of theirs is a texel; the first node is this one. */
    private const val STRIP_AT = 73
    const val STRIP_LO = SpectralPack.FIRST - STRIP_AT * SpectralPack.STEP / 4
    const val STRIP_HI = SpectralPack.FIRST + (STRIP - 1 - STRIP_AT) * SpectralPack.STEP / 4
    const val PAPER_LO = -2.5
    const val PAPER_HI = 1.5
    const val PRINT_NODES = 25
    const val PRINT_LO = -0.1
    const val PRINT_OVER = 1.05

    /** Added to light before its logarithm. */
    const val TINY = 1e-10

    private const val NODES = SpectralPack.NODES
    private const val FIRST = SpectralPack.FIRST
    private const val STEP = SpectralPack.STEP

    // ---- film ---------------------------------------------------------------------------------

    /**
     * The film at a push in stops and a saturation from -1 to 1, over log exposure [STRIP_LO]..[STRIP_HI].
     *
     * Saturation is the amount of couplers. Above 0 it goes up to 1.45 or to 0.9 of where the inner curve folds; what the
     * couplers cannot give, the paper stage gives by spreading the layers around their mean.
     */
    fun filmStrip(film: FilmProfile, push: Float, chroma: Float, raw: DoubleArray? = null): FilmStrip {
        val curves = developed(film, push.toDouble())
        val tops = tops(curves)
        val c = chroma.toDouble()
        val room = LookMaths.clamp(0.9 * foldOf(film, curves) - 1, 0.0, 0.45)
        val amount = if (c < 0) 1 + c else 1 + c * room
        val spread = when {
            film.positive -> 2.0.pow(0.25 * c)
            c > 0 -> 2.0.pow(0.25 * c * (1 + 2 * (1 - room / 0.45)))
            else -> 1.0
        }
        val inner = Array(3) { DoubleArray(NODES) }
        val rises = innerCurves(film, curves, tops, amount, inner)
        val out = rgba(STRIP * 2)
        for (i in 0 until STRIP) {
            val p = (i - STRIP_AT) / 4.0
            for (m in 0 until 3) {
                put(out, raw, i, m, at(curves[m], p))
                put(out, raw, STRIP + i, m, at(inner[m], p))
            }
        }
        val table = Table(STRIP, 2, 1, 4, out)
        if (!film.positive) steady(table, film, curves, inner, amount)
        return FilmStrip(table, amount, spread, tops, rises)
    }

    /**
     * Makes a negative's strip right at mid grey. Rounding to half floats moves a density by up to 5e-4, and strong couplers
     * make that ten times as much in the inner curve. The print's offset is solved at grey: a miss there would go into every
     * tone. So the two texels around grey in each layer move by a step or two of half floats, row 0 first, then row 1 at the
     * place that row 0 leads to. On a slide the place of grey is known only after the solve, and the couplers are weak.
     */
    private fun steady(t: Table, film: FilmProfile, curves: Array<DoubleArray>, inner: Array<DoubleArray>, amount: Double) {
        val m = film.couplers
        val x = SpectralLook.logExposure(film, SpectralLook.GREY, SpectralLook.GREY, SpectralLook.GREY)
        fun held(s: DoubleArray) = DoubleArray(3) { x[it] - (s[0] * m[0][it] + s[1] * m[1][it] + s[2] * m[2][it]) * amount }
        fun wanted(set: Array<DoubleArray>, y: DoubleArray) = DoubleArray(3) { at(set[it], (y[it] - FIRST) / STEP) }
        val silver = wanted(curves, x)
        settle(t, 1, held(settle(t, 0, x, silver, 1)), wanted(inner, held(silver)), 2)
    }

    /** Moves the texels of a row around the places [y] so that they read as [v]; answers what they then read. */
    private fun settle(t: Table, row: Int, y: DoubleArray, v: DoubleArray, reach: Int) = DoubleArray(3) { c ->
        val p = LookMaths.clamp((y[c] - STRIP_LO) / (STRIP_HI - STRIP_LO), 0.0, 1.0) * (STRIP - 1)
        val i = min(p.toInt(), STRIP - 2)
        val f = SpectralLook.fraction(p - i)
        val o = (row * STRIP + i) * 4 + c
        val one = t.half[o].toInt()
        val two = t.half[o + 4].toInt()
        var least = Double.POSITIVE_INFINITY
        var found = 0.0
        for (a in -reach..reach) for (b in -reach..reach) {
            val h = max(one + a, 0).toShort()
            val k = max(two + b, 0).toShort()
            val reads = Half.toDouble(h) * (1 - f) + Half.toDouble(k) * f
            val miss = abs(reads - v[c])
            if (miss < least) {
                least = miss
                found = reads
                t.half[o] = h
                t.half[o + 4] = k
            }
        }
        found
    }

    fun tops(curves: Array<DoubleArray>) = DoubleArray(3) { max(0.0, curves[it].max()) }

    /** Linear between the nodes of a profile's curve; p is a place counted in nodes, the ends are held. */
    private fun at(curve: DoubleArray, p: Double): Double {
        if (!(p > 0)) return curve[0]
        if (p >= curve.size - 1) return curve[curve.size - 1]
        val i = p.toInt()
        return curve[i] + (p - i) * (curve[i + 1] - curve[i])
    }

    /**
     * The film's curves at a push, on the axis of the profile. Development by p stops makes them steeper around log
     * exposure 0, curve((1 + 0.2 p) x). A film with curves measured at +1 and +2 uses those above 0, blended in between.
     */
    private fun developed(film: FilmProfile, push: Double): Array<DoubleArray> {
        if (push == 0.0) return film.curves
        if (push > 0 && film.pushed.isNotEmpty()) {
            val k = min(floor(push).toInt(), film.pushed.size - 1)
            val f = min(push - k, 1.0)
            val from = if (k == 0) film.curves else film.pushed[k - 1]
            val to = film.pushed[k]
            return Array(3) { c -> DoubleArray(NODES) { from[c][it] + f * (to[c][it] - from[c][it]) } }
        }
        return Array(3) { c -> DoubleArray(NODES) { at(film.curves[c], ((1 + 0.2 * push) * (FIRST + it * STEP) - FIRST) / STEP) } }
    }

    /**
     * How much stronger the couplers could get before the curve without them turns back on itself: at that amount one step
     * of log exposure is taken back whole by what the step develops.
     */
    private fun foldOf(film: FilmProfile, curves: Array<DoubleArray>): Double {
        val sign = if (film.positive) -1 else 1
        var steepest = 0.0
        for (m in 0 until 3) for (i in 1 until NODES) {
            var held = 0.0
            for (k in 0 until 3) held += sign * (curves[k][i] - curves[k][i - 1]) * film.couplers[k][m]
            steepest = max(steepest, held)
        }
        return STEP / steepest
    }

    /**
     * The curves the film would have without couplers, into [out]: they answer the measured density at the exposure that
     * is left when the couplers have taken their part, so that a grey comes back to the measured curves. Computed at the
     * nodes of the profile; close to the fold these curves are steep, and other nodes would give another film. What holds
     * a layer back is developed silver, which on slide film is what the positive lacks. Returns [FilmStrip.rises].
     */
    private fun innerCurves(
        film: FilmProfile, curves: Array<DoubleArray>, tops: DoubleArray, amount: Double, out: Array<DoubleArray>,
    ): Double {
        val axis = DoubleArray(NODES)
        var rises = Double.POSITIVE_INFINITY
        for (m in 0 until 3) {
            for (i in 0 until NODES) {
                var x = FIRST + i * STEP
                for (k in 0 until 3) {
                    val silver = if (film.positive) tops[k] - curves[k][i] else curves[k][i]
                    x -= silver * film.couplers[k][m] * amount
                }
                axis[i] = x
                if (i > 0) rises = min(rises, (x - axis[i - 1]) / STEP)
            }
            val curve = curves[m]
            var j = 0
            for (i in 0 until NODES) {
                val x = FIRST + i * STEP
                out[m][i] = when {
                    x <= axis[0] -> curve[0]
                    x >= axis[NODES - 1] -> curve[NODES - 1]
                    else -> {
                        while (j < NODES - 2 && axis[j + 1] <= x) j++
                        curve[j] + (curve[j + 1] - curve[j]) * (x - axis[j]) / (axis[j + 1] - axis[j])
                    }
                }
            }
        }
        return rises
    }

    // ---- film to paper --------------------------------------------------------------------------

    /**
     * Film density to the paper's log exposure, from [PRINT_LO] to [printTop]. magenta and yellow: filters in CC on top of
     * the neutral ones.
     */
    fun printCube(
        pack: SpectralPack, film: FilmProfile, paper: PaperProfile, magenta: Float, yellow: Float, raw: DoubleArray? = null,
    ): Table = cube(
        PRINT_NODES, DoubleArray(3) { PRINT_LO }, printTop(film), film.dyes, film.band,
        enlarger(pack, film, paper, magenta.toDouble(), yellow.toDouble()), raw,
    )

    fun printTop(film: FilmProfile) = DoubleArray(3) { film.reach[it] * PRINT_OVER }

    /**
     * The enlarger for a film on a paper: weights of the sum over wavelengths. The light is set so that the paper's three
     * exposures behind mid grey have the mean 1.
     */
    fun enlarger(pack: SpectralPack, film: FilmProfile, paper: PaperProfile, magenta: Double, yellow: Double): Array<DoubleArray> {
        val neutral = requireNotNull(paper.filters[film.name]) { "spectral: no filters for ${film.name} on ${paper.name}" }
        val pass = doubleArrayOf(pow10(-neutral[0] / 100), pow10(-(neutral[1] + magenta) / 100), pow10(-(neutral[2] + yellow) / 100))
        val weights = Array(3) { DoubleArray(SpectralPack.BANDS) }
        for (k in film.band[0]..film.band[1]) {
            var light = pack.lamp[k] * pow10(-film.base[k])
            for (c in 0 until 3) light *= 1 - (1 - pack.dichroics[c][k]) * (1 - pass[c])
            for (c in 0 until 3) weights[c][k] = light * paper.sensitivity[c][k]
        }
        val g = through(film.dyes, film.band, weights, film.mid)
        val factor = exp(-(ln(g[0]) + ln(g[1]) + ln(g[2])) / 3)
        for (w in weights) for (k in w.indices) w[k] *= factor
        return weights
    }

    /** Light behind the dyes at the densities d against three receivers, summed over the band. */
    fun through(dyes: Array<DoubleArray>, band: IntArray, weights: Array<DoubleArray>, d: DoubleArray): DoubleArray {
        val out = DoubleArray(3)
        for (k in band[0]..band[1]) {
            val t = pow10(-(d[0] * dyes[0][k] + d[1] * dyes[1][k] + d[2] * dyes[2][k]))
            for (c in 0 until 3) out[c] += weights[c][k] * t
        }
        return out
    }

    // ---- paper ------------------------------------------------------------------------------------

    /** The paper's curves over log exposure [PAPER_LO]..[PAPER_HI]. */
    fun paperStrip(paper: PaperProfile, raw: DoubleArray? = null): Table {
        val out = rgba(STRIP)
        for (i in 0 until STRIP) for (c in 0 until 3) {
            put(out, raw, i, c, paperDensity(paper, c, PAPER_LO + (PAPER_HI - PAPER_LO) * i / (STRIP - 1)))
        }
        return Table(STRIP, 1, 1, 4, out)
    }

    /** The paper's density at a log exposure, one layer: three stages of development, each a normal distribution. */
    fun paperDensity(paper: PaperProfile, c: Int, x: Double): Double {
        var d = 0.0
        for (n in 0 until 3) d += paper.amplitudes[c][n] * (0.5 + 0.5 * erf((x - paper.centers[c][n]) / paper.sigmas[c][n] / SQRT2))
        return d
    }

    /** The error function: a series of positive terms, and a continued fraction for the tail. */
    fun erf(x: Double): Double {
        val a = abs(x)
        val v: Double
        if (a < 2.5) {
            var term = a
            var total = a
            var n = 1
            while (n < 200 && term > total * 1e-18) {
                term *= 2 * a * a / (2 * n + 1)
                total += term
                n++
            }
            v = 2 / sqrt(PI) * exp(-a * a) * total
        } else {
            var f = a
            for (k in 60 downTo 1) f = a + k / 2.0 / f
            v = 1 - exp(-a * a) / (sqrt(PI) * f)
        }
        return if (x < 0) -v else v
    }

    // ---- what is seen ---------------------------------------------------------------------------

    /** Density of the medium, from 0 to its densest, to log10 XYZ. */
    fun viewCube(medium: Medium, raw: DoubleArray? = null): Table =
        cube(medium.viewNodes, DoubleArray(3), medium.dmax, medium.dyes, medium.band, viewWeights(medium), raw)

    /** Weights of the medium's view: viewing light x base x observer. */
    fun viewWeights(medium: Medium) = Array(3) { c ->
        DoubleArray(SpectralPack.BANDS) {
            if (it in medium.band[0]..medium.band[1]) medium.view.weights[c][it] * pow10(-medium.base[it]) else 0.0
        }
    }

    // ---- pieces -----------------------------------------------------------------------------------

    /** log10(light + 1e-10) of three receivers behind three dyes, on a cube of n nodes from lo to hi, [centred]. */
    private fun cube(
        n: Int, lo: DoubleArray, hi: DoubleArray, dyes: Array<DoubleArray>, band: IntArray, weights: Array<DoubleArray>,
        raw: DoubleArray?,
    ): Table {
        val from = band[0]
        val count = band[1] - from + 1
        // what each dye lets through at each of its nodes
        val pass = Array(3) { c ->
            DoubleArray(n * count) { pow10(-(lo[c] + (hi[c] - lo[c]) * (it / count) / (n - 1)) * dyes[c][from + it % count]) }
        }
        val cyan = pass[0]
        val r = DoubleArray(count)
        val g = DoubleArray(count)
        val b = DoubleArray(count)
        val values = DoubleArray(n * n * n * 3)
        var o = 0
        for (z in 0 until n) for (y in 0 until n) {
            for (k in 0 until count) {
                val t = pass[2][z * count + k] * pass[1][y * count + k]
                r[k] = t * weights[0][from + k]
                g[k] = t * weights[1][from + k]
                b[k] = t * weights[2][from + k]
            }
            for (x in 0 until n) {
                var sr = 0.0
                var sg = 0.0
                var sb = 0.0
                val q = x * count
                for (k in 0 until count) {
                    val p = cyan[q + k]
                    sr += r[k] * p
                    sg += g[k] * p
                    sb += b[k] * p
                }
                values[o++] = log10(sr + TINY)
                values[o++] = log10(sg + TINY)
                values[o++] = log10(sb + TINY)
            }
        }
        return Table(n, n, n, 4, centred(values, n, raw))
    }

    /**
     * Rounds a cube, three values to a texel, after moving its nodes. Between them a texture is read along straight lines,
     * and on a hollow curve these all lie on one side of it: the error has a mean. Every node moves by a twelfth of the
     * second difference along each axis, which for a parabola is the best fit in least squares. A node at the end of an
     * axis does not move along it, so the corners, clear paper among them, stay what they were.
     */
    private fun centred(values: DoubleArray, n: Int, raw: DoubleArray?): ShortArray {
        val out = rgba(n * n * n)
        val row = n * 3
        val slice = row * n
        var i = 0
        for (z in 0 until n) for (y in 0 until n) for (x in 0 until n) for (c in 0 until 3) {
            val v = values[i]
            var bend = 0.0
            if (x > 0 && x < n - 1) bend += values[i - 3] - 2 * v + values[i + 3]
            if (y > 0 && y < n - 1) bend += values[i - row] - 2 * v + values[i + row]
            if (z > 0 && z < n - 1) bend += values[i - slice] - 2 * v + values[i + slice]
            put(out, raw, i / 3, c, v - bend / 12)
            i++
        }
        return out
    }

    fun pow10(v: Double): Double = 10.0.pow(v)

    private const val SQRT2 = 1.4142135623730951

    private fun rgba(texels: Int): ShortArray {
        val out = ShortArray(texels * 4)
        for (i in 3 until out.size step 4) out[i] = Half.ONE
        return out
    }

    private fun put(out: ShortArray, raw: DoubleArray?, texel: Int, channel: Int, v: Double) {
        out[texel * 4 + channel] = Half.of(v)
        if (raw != null) raw[texel * 3 + channel] = v
    }
}
