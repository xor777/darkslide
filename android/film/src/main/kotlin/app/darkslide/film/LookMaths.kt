package app.darkslide.film

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The web engine's maths outside the shaders, ported line for line from section 1 and section 4 of
 * prototype/js/engine.js: what turns a look and a parameter set into the shader's uniforms. Doubles
 * throughout, as in JavaScript. Pure: no Android classes, tested on the JVM against FilmLab.model.
 */
internal object LookMaths {
    const val STOP = 0.30103
    const val MID_GREY = 0.18
    val MID_GREY_DENSITY = -log10(MID_GREY)

    // Section 4 of engine.js; checked against the generated shaders.json in the unit tests.
    const val MAX_SOURCE_EDGE = 4096
    const val GLOW_LONG_EDGE = 512
    const val GLOW_LEVELS = 5
    const val GLOW_RANGE_LIMIT = 64.0
    const val SCRATCH_SIZE = 1024
    const val AREA_TEXELS = 12.0
    const val SHEET_LIMIT = 2048
    const val HISTOGRAM_EDGE = 256
    val BLOOM_WEIGHTS = doubleArrayOf(0.0, 0.0, 0.10, 0.30, 0.60)
    const val HALATION_STAGE = 0.75
    const val HALATION_SKIRT = 0.4

    fun clamp(v: Double, lo: Double, hi: Double): Double = if (v < lo) lo else if (v > hi) hi else v

    fun softplus(v: Double, k: Double): Double {
        val kv = k * v
        return if (kv > 20) v else ln(1 + exp(kv)) / k
    }

    /** Characteristic curve: density as a function of log exposure x. */
    fun curve(x: Double, g: Double, t: Double, kt: Double, ks: Double, r: Double): Double {
        var d = g * (x - t)
        d = softplus(d, kt)
        d = r - softplus(r - d, ks)
        return d
    }

    // --- source and camera -------------------------------------------------------------------

    class SourceNumbers(val invContrast: Double, val expand: Double, val emissiveGain: Double, val white: Double)

    fun deriveSource(hasEmissive: Boolean, emissiveGain: Double?, expand: Double?, undoContrast: Double?): SourceNumbers {
        var undo = undoContrast?.takeIf { it.isFinite() } ?: 1.25
        if (!(undo > 0)) undo = 1.25
        val ex = expand?.takeIf { it.isFinite() } ?: if (hasEmissive) 0.0 else 1.0
        return SourceNumbers(
            invContrast = 1 / undo,
            expand = max(0.0, ex),
            emissiveGain = if (hasEmissive) (emissiveGain?.takeIf { it.isFinite() } ?: 24.0) else 0.0,
            white = MID_GREY * (1 / MID_GREY).pow(1 / undo),
        )
    }

    fun highlightWeight(u0: Double): Double {
        val u = clamp(u0, 0.0, 1.0)
        val u3 = u * u * u
        val u6 = u3 * u3
        return 0.35 * u3 + 0.65 * u6 * u6
    }

    /** Scene light for one pixel: linear base colour and, optionally, the linear emissive colour. */
    fun sceneLight(s: SourceNumbers, rgb: DoubleArray, emissive: DoubleArray?): DoubleArray {
        val l = DoubleArray(3) { MID_GREY * (max(rgb[it], 1e-6) / MID_GREY).pow(s.invContrast) }
        val y = 0.2126 * l[0] + 0.7152 * l[1] + 0.0722 * l[2]
        val k = 1 + s.expand * 3 * highlightWeight((y - MID_GREY) / (s.white - MID_GREY))
        return DoubleArray(3) { l[it] * k + (if (emissive != null) emissive[it] * s.emissiveGain else 0.0) }
    }

    /** White balance gains, scaled so that the Rec.709 luminance of a neutral holds. */
    fun whiteBalance(temp: Double, tint: Double): DoubleArray {
        val r = 2.0.pow(0.5 * temp)
        val g = 2.0.pow(-0.35 * tint)
        val b = 2.0.pow(-0.5 * temp)
        val y = 0.2126 * r + 0.7152 * g + 0.0722 * b
        return doubleArrayOf(r / y, g / y, b / y)
    }

    /** Per-channel gain of the camera step: exposure times white balance. */
    fun cameraGain(p: Params): DoubleArray {
        val wb = whiteBalance(p.temp.toDouble(), p.tint.toDouble())
        val k = 2.0.pow(p.exposure.toDouble())
        return doubleArrayOf(wb[0] * k, wb[1] * k, wb[2] * k)
    }

    // --- film and paper ----------------------------------------------------------------------

    /** Everything the per-pixel maths needs (deriveLook in engine.js). Matrices are row by row. */
    class Derived(
        val slide: Boolean,
        val sens: DoubleArray,
        val leOffset: DoubleArray,
        val gamma: DoubleArray,
        val toe: DoubleArray,
        val range: DoubleArray,
        val toeK: Double,
        val shoulderK: Double,
        val sat: Double,
        val matrix: DoubleArray?,
    ) {
        var slideGain = 1.0
        var paperGamma = 0.0
        var paperRange = 0.0
        var paperToeK = 0.0
        var paperShoulderK = 0.0
        var blackOffset = 0.0
        var blackScale = 1.0
        var paperTone = doubleArrayOf(1.0, 1.0, 1.0)
        var paperBase = doubleArrayOf(1.0, 1.0, 1.0)
        var printLight = doubleArrayOf(0.0, 0.0, 0.0)
    }

    fun deriveLook(film: Film, paper: Paper?, p: Params): Derived {
        val f = film.look
        val slide = film.type == FilmType.SLIDE
        val push = p.push.toDouble()
        val d = Derived(
            slide = slide,
            sens = f.sens,
            // le = log10(e / 0.18) + speed - 0.2 stop per push step; pushing also steepens the curve
            leOffset = DoubleArray(3) { MID_GREY_DENSITY + f.speed[it] - 0.2 * STOP * push },
            gamma = DoubleArray(3) { f.gamma[it] * (1 + 0.16 * push) },
            toe = f.toe,
            range = f.range,
            toeK = f.toeK,
            shoulderK = f.shoulderK,
            sat = f.coupleSat * 2.0.pow(0.5 * p.chroma.toDouble()),
            matrix = f.coupleMatrix,
        )
        if (slide) {
            d.slideGain = 2.0.pow(p.print.toDouble())
        } else {
            requireNotNull(paper) { "a negative or black-and-white film needs a print medium" }
            d.paperGamma = paper.gamma * 2.0.pow(0.5 * p.grade.toDouble())
            d.paperRange = paper.range
            d.paperToeK = paper.toeK
            d.paperShoulderK = paper.shoulderK
            d.blackOffset = paper.blackComp * 10.0.pow(-d.paperRange)
            d.blackScale = 1 / (1 - d.blackOffset)
            d.paperTone = paper.tone
            d.paperBase = paper.base
            d.printLight = solvePrintLight(d, f.cast, p.print.toDouble())
        }
        return d
    }

    /** Film layers: exposure E (three channels) -> developed, coupled densities. No grain. */
    fun filmDensity(d: Derived, e: DoubleArray): DoubleArray {
        val out = DoubleArray(3)
        for (i in 0 until 3) {
            val v = d.sens[i * 3] * e[0] + d.sens[i * 3 + 1] * e[1] + d.sens[i * 3 + 2] * e[2]
            val le = log10(max(v, 1e-5)) + d.leOffset[i]
            out[i] = curve(le, d.gamma[i], d.toe[i], d.toeK, d.shoulderK, d.range[i])
        }
        return coupleLayers(d, out)
    }

    fun coupleLayers(d: Derived, den: DoubleArray): DoubleArray {
        val m = (den[0] + den[1] + den[2]) / 3
        val c = doubleArrayOf(m + d.sat * (den[0] - m), m + d.sat * (den[1] - m), m + d.sat * (den[2] - m))
        val mx = d.matrix ?: return c
        return DoubleArray(3) { mx[it * 3] * c[0] + mx[it * 3 + 1] * c[1] + mx[it * 3 + 2] * c[2] }
    }

    fun paperDensity(d: Derived, pe: Double): Double =
        curve(pe, d.paperGamma, 0.0, d.paperToeK, d.paperShoulderK, d.paperRange)

    /** Enlarger light per channel, chosen so that a mid-grey scene patch prints as mid grey. */
    fun solvePrintLight(d: Derived, cast: DoubleArray, print: Double): DoubleArray {
        val dg = filmDensity(d, doubleArrayOf(MID_GREY, MID_GREY, MID_GREY))
        var lo = -8.0
        var hi = 8.0
        for (i in 0 until 60) {
            val mid = 0.5 * (lo + hi)
            if (paperDensity(d, mid) < MID_GREY_DENSITY) lo = mid else hi = mid
        }
        val peTarget = 0.5 * (lo + hi)
        return DoubleArray(3) { peTarget + dg[it] - STOP * print - cast[it] / d.paperGamma }
    }

    /** The whole chain for one pixel: exposure after the camera step -> display-linear colour. */
    fun develop(d: Derived, e: DoubleArray): DoubleArray {
        val den = filmDensity(d, e)
        return DoubleArray(3) { i ->
            val v: Double
            if (d.slide) {
                v = 10.0.pow(-(d.range[i] - den[i])) * d.slideGain
            } else {
                val dp = paperDensity(d, d.printLight[i] - den[i])
                v = (10.0.pow(-dp) - d.blackOffset) * d.blackScale *
                    (1 + (d.paperTone[i] - 1) * clamp(dp / 1.5, 0.0, 1.0)) * d.paperBase[i]
            }
            clamp(v, 0.0, 1.0)
        }
    }

    // --- glow and grain ----------------------------------------------------------------------

    fun halationWeights(radius: Double): DoubleArray {
        val top = GLOW_LEVELS - 1
        val w = DoubleArray(top + 1)
        var sum = 0.0
        var amp = 1.0
        val pos = HALATION_STAGE + ln(radius) / ln(2.0)
        for (j in 0 until 3) {
            val p = clamp(pos + j, 0.0, top.toDouble())
            val i0 = floor(p).toInt()
            val f = p - i0
            w[i0] += amp * (1 - f)
            if (i0 < top) w[i0 + 1] += amp * f
            sum += amp
            amp *= HALATION_SKIRT
        }
        for (j in 0..top) w[j] /= sum
        return w
    }

    class Grain(val cells: Double, val rms: Double, val chroma: Double, val norm: Double)

    /** pxPerWidth: output pixels along the image's long edge (0: no grain). */
    fun grainSettings(film: Film, p: Params, pxPerWidth: Double): Grain {
        val chroma = clamp(film.look.grainChroma, 0.0, 1.0)
        val size = max(0.05, film.look.grainSize * p.grainSize)
        val grainsPerWidth = 2200 / size
        var cells = 1.0
        var rms = 0.0
        if (pxPerWidth > 0 && p.grain > 0) {
            cells = min(grainsPerWidth, pxPerWidth)
            rms = 0.06 * p.grain * max(0.0, 1 + 0.35 * p.push) * min(1.0, pxPerWidth / grainsPerWidth)
        }
        return Grain(cells, rms, chroma, 1 / sqrt((1 - chroma) * (1 - chroma) + chroma * chroma))
    }

    /** The first level of the glow pyramid for a picture: [w, h], both multiples of 16. */
    fun pyramidSize(srcW: Int, srcH: Int): IntArray {
        val long = max(srcW, srcH)
        val short = min(srcW, srcH)
        val shortEdge = max(16, Math.round(GLOW_LONG_EDGE.toDouble() * short / long / 16).toInt() * 16)
        return if (srcW >= srcH) intArrayOf(GLOW_LONG_EDGE, shortEdge) else intArrayOf(shortEdge, GLOW_LONG_EDGE)
    }

    /** 8-bit glow targets only: the most light one point of the source can hold. */
    fun glowRange(s: SourceNumbers): Double {
        val most = (s.white * (1 + 3 * s.expand) + s.emissiveGain) * (1 + 10 * s.expand)
        return clamp(most, 0.25, GLOW_RANGE_LIMIT)
    }

    // --- view ----------------------------------------------------------------------------------

    /** readPadding in engine.js: every member a finite number, 0 or more. */
    fun readPadding(p: Padding): Padding {
        fun side(v: Float) = if (v.isFinite()) max(0f, v) else 0f
        return Padding(side(p.top), side(p.right), side(p.bottom), side(p.left))
    }

    /** The part of the view the image may use at zoom 1 (freeArea in engine.js): [x, y, w, h]. */
    fun freeArea(viewW: Int, viewH: Int, pad: Padding): DoubleArray = doubleArrayOf(
        pad.left.toDouble(), pad.top.toDouble(),
        max(1.0, viewW - pad.left.toDouble() - pad.right), max(1.0, viewH - pad.top.toDouble() - pad.bottom),
    )

    /** The share of the untouched original in a picture (originalShare in engine.js). */
    fun originalShare(strength: Double, compare: Double): Double =
        if (strength == 1.0) compare else 1 - strength * (1 - compare)

    /** Where the image sits in the view, in pixels, y down (deviceRect in engine.js): [x, y, w, h]. */
    fun deviceRect(
        viewW: Int, viewH: Int, srcW: Int, srcH: Int, zoom: Double, cx: Double, cy: Double, pad: Padding = Padding.NONE,
    ): DoubleArray {
        val r = placeExact(viewW, viewH, srcW, srcH, zoom, cx, cy, pad)
        r[0] = jsRound(r[0])
        r[1] = jsRound(r[1])
        return r
    }

    /** The same before the origin is snapped to whole pixels. */
    fun placeExact(
        viewW: Int, viewH: Int, srcW: Int, srcH: Int, zoom: Double, cx: Double, cy: Double, pad: Padding,
    ): DoubleArray {
        val a = freeArea(viewW, viewH, pad)
        val fit = min(a[2] / srcW, a[3] / srcH)
        val w = srcW * fit * zoom
        val h = srcH * fit * zoom
        return doubleArrayOf(a[0] + a[2] / 2 - cx * w, a[1] + a[3] / 2 - cy * h, w, h)
    }

    fun maxZoom(viewW: Int, viewH: Int, srcW: Int, srcH: Int, heldEdge: Int, pad: Padding = Padding.NONE): Double {
        if (srcW <= 0 || srcH <= 0) return 8.0
        val long = max(srcW, srcH)
        val a = freeArea(viewW, viewH, pad)
        val fit = min(a[2] / srcW, a[3] / srcH)
        val perPixel = fit * long / min(long, heldEdge)
        return max(8.0, 8 / perPixel)
    }

    /** clampView in engine.js: [zoom, cx, cy]. */
    fun clampView(
        viewW: Int, viewH: Int, srcW: Int, srcH: Int, heldEdge: Int, zoom: Double, cx: Double, cy: Double,
        pad: Padding = Padding.NONE,
    ): DoubleArray {
        val z = clamp(if (zoom.isFinite()) zoom else 1.0, 1.0, maxZoom(viewW, viewH, srcW, srcH, heldEdge, pad))
        var x = clamp(if (cx.isFinite()) cx else 0.5, 0.0, 1.0)
        var y = clamp(if (cy.isFinite()) cy else 0.5, 0.0, 1.0)
        if (srcW > 0 && srcH > 0) {
            val a = freeArea(viewW, viewH, pad)
            val fit = min(a[2] / srcW, a[3] / srcH)
            val hx = a[2] / (2 * (srcW * fit * z))          // half the free area, as a share of the image
            val hy = a[3] / (2 * (srcH * fit * z))
            x = if (hx >= 0.5) 0.5 else clamp(x, hx, 1 - hx)
            y = if (hy >= 0.5) 0.5 else clamp(y, hy, 1 - hy)
        }
        return doubleArrayOf(z, x, y)
    }

    /** The histogram of w x h RGBA pixels (readHistogram in engine.js): l, r, g, b, 64 bins each. */
    fun histogram(px: java.nio.ByteBuffer, count: Int): Array<IntArray> {
        val out = Array(4) { IntArray(64) }
        for (i in 0 until count) {
            val r = px.get(i * 4).toInt() and 0xff
            val g = px.get(i * 4 + 1).toInt() and 0xff
            val b = px.get(i * 4 + 2).toInt() and 0xff
            out[1][r shr 2]++
            out[2][g shr 2]++
            out[3][b shr 2]++
            out[0][min(255, jsRound(0.2126 * r + 0.7152 * g + 0.0722 * b).toInt()) shr 2]++
        }
        return out
    }

    /** JavaScript's Math.round: halves go up. */
    fun jsRound(v: Double): Double = floor(v + 0.5)
}
