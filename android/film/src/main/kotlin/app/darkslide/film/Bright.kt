package app.darkslide.film

import android.graphics.Gainmap
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/*
 * The brightness layer of an HDR photo on the screen. A phone writes such a photo as an ordinary picture and a small second
 * one, a gain map, that says where and how much brighter a screen with headroom shows it. The picture is developed as ever,
 * into 8 bits of sRGB; a last pass, of the window alone, multiplies it by the layer and writes values that may pass 1. A
 * saved JPEG carries the same layer beside the same picture, so the screen shows what the file will be.
 */

/** The numbers of a brightness layer (android.graphics.Gainmap) as that last pass takes them. */
internal class GainFacts(
    /** Natural logarithms of the least and the most gain, a channel each. */
    val logMin: FloatArray,
    val logMax: FloatArray,
    /** 1 / gamma of the layer's own encoding. */
    val invGamma: FloatArray,
    val epsSdr: FloatArray,
    val epsHdr: FloatArray,
    /** The headroom of a screen, as a ratio to its white, at which the layer begins to show and at which it shows whole. */
    val from: Float,
    val full: Float,
    /** The layer has one channel. */
    val one: Boolean,
) {
    companion object {
        fun of(g: Gainmap, one: Boolean): GainFacts {
            val min = g.ratioMin
            val max = g.ratioMax
            val gamma = g.gamma
            return GainFacts(
                FloatArray(3) { ln(max(min[it], 1e-6f)) }, FloatArray(3) { ln(max(max[it], 1e-6f)) },
                FloatArray(3) { 1f / max(gamma[it], 1e-6f) }, g.epsilonSdr.copyOf(3), g.epsilonHdr.copyOf(3),
                max(g.minDisplayRatioForHdrTransition, 1f), max(g.displayRatioForFullHdr, 1f), one,
            )
        }
    }
}

internal object BrightMaths {
    /**
     * How much of a layer a screen shows that gives [ratio] of headroom: none at [from] and below, all of it at [full] and
     * above, by the stops between.
     */
    fun weight(ratio: Float, from: Float, full: Float): Float {
        if (!(ratio > from) || !(ratio > 1f)) return 0f
        if (ratio >= full || full <= from) return 1f
        return ((ln(ratio) - ln(from)) / (ln(full) - ln(from))).coerceIn(0f, 1f)
    }

    /**
     * One channel of a pixel in linear light, [sdr], under the layer's value [g] (0..1) at the weight [w], on a screen that
     * gives [ratio] of headroom: what the pass writes before it is encoded, 1 being the brightest the screen gives.
     */
    fun apply(sdr: Float, g: Float, f: GainFacts, channel: Int, w: Float, ratio: Float): Float {
        val boost = f.logMin[channel] + (f.logMax[channel] - f.logMin[channel]) * g.pow(f.invGamma[channel])
        return ((sdr + f.epsSdr[channel]) * exp(boost * w) - f.epsHdr[channel]) / max(1f, ratio)
    }
}
