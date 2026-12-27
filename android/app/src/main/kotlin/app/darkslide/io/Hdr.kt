package app.darkslide.io

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Gainmap
import android.graphics.Paint
import android.util.Log
import androidx.compose.runtime.mutableIntStateOf
import app.darkslide.shell.Shell
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/*
 * The brightness layer of an HDR photo. A phone writes such a photo as an ordinary picture and a second, small one that
 * says where and how much brighter a screen with headroom shows it (a gain map). The picture is developed as ever; the
 * photo's layer goes into the saved JPEG beside it, so the lamps of the file light the screen as the lamps of the photo do.
 * The layer knows nothing of what the film did to the picture (its glow, its shoulder).
 */

private val LUMA = floatArrayOf(.2126f, .7152f, .0722f)

/** The gains of three channels at [k] of their stops: a ratio to the power of k. */
internal fun stops(ratio: FloatArray, k: Float) = FloatArray(3) { ratio[it].pow(k) }

/** Three channels as one, by their share in the brightness: [ratios] average as stops, other numbers as they are. */
internal fun asOne(v: FloatArray, ratios: Boolean): FloatArray {
    var sum = 0f
    for (i in 0..2) sum += LUMA[i] * if (ratios) ln(v[i]) else v[i]
    val one = if (ratios) exp(sum) else sum
    return floatArrayOf(one, one, one)
}

internal object Hdr {
    /** Percent of the photo's stops that a saved JPEG keeps; 0: the file is an ordinary one. The half is for checks alone. */
    val LEVELS = listOf(0, 50, 100)
    private const val KEY = "hdr"
    private val prefs get() = Shell.app.getSharedPreferences("io", Context.MODE_PRIVATE)
    private val kept by lazy { mutableIntStateOf(if (prefs.getInt(KEY, 100) == 0) 0 else 100) }

    /** All or nothing is kept across the end of the process; a share between lives as long as the process. */
    var level: Int
        get() = kept.intValue
        set(v) {
            if (v !in LEVELS || v == kept.intValue) return
            kept.intValue = v
            if (v != 50) prefs.edit().putInt(KEY, v).apply()
            changed?.invoke()
        }

    /** Called when the level changes: the screen shows what the file will be (Stage). */
    var changed: (() -> Unit)? = null

    /** The switch of «Ещё». */
    var on: Boolean
        get() = level > 0
        set(v) { level = if (v) 100 else 0 }

    /**
     * Gives [picture] the brightness layer of [photo] at [level] percent of its stops. [grey]: the film is black-and-white,
     * and a layer in colour would tint its highlights, so it goes in as one channel. False when the photo has no layer or
     * it could not be taken; the picture is then an ordinary one. The photo's own layer is not touched: the picture gets a copy.
     */
    fun carry(photo: Bitmap, picture: Bitmap, level: Int, grey: Boolean): Boolean = try {
        val from = if (level > 0 && !photo.isRecycled && photo.hasGainmap()) photo.gainmap else null
        val contents = from?.gainmapContents
        val config = contents?.config
        if (from == null || contents == null || config == null) false else {
            val mix = grey && config != Bitmap.Config.ALPHA_8
            val own = if (mix) greyOf(contents) else contents.copy(config, false)
            if (own == null) false else {
                val k = level / 100f
                fun three(v: FloatArray, ratios: Boolean) = (if (mix) asOne(v, ratios) else v).let { if (ratios) stops(it, k) else it }
                picture.gainmap = Gainmap(own).apply {
                    three(from.ratioMin, true).let { setRatioMin(it[0], it[1], it[2]) }
                    three(from.ratioMax, true).let { setRatioMax(it[0], it[1], it[2]) }
                    three(from.gamma, false).let { setGamma(it[0], it[1], it[2]) }
                    three(from.epsilonSdr, false).let { setEpsilonSdr(it[0], it[1], it[2]) }
                    three(from.epsilonHdr, false).let { setEpsilonHdr(it[0], it[1], it[2]) }
                    // the screen needs as much less headroom to show all of it as there is less to show
                    minDisplayRatioForHdrTransition = from.minDisplayRatioForHdrTransition.pow(k).coerceAtLeast(1f)
                    displayRatioForFullHdr = from.displayRatioForFullHdr.pow(k).coerceAtLeast(1f)
                }
                true
            }
        }
    } catch (e: RuntimeException) {                  // the photo was closed meanwhile, or the layer holds numbers the platform refuses
        Log.w("darkslide", "the brightness layer of the photo was left behind", e)
        false
    }

    private fun greyOf(contents: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(contents.width, contents.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(contents, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) })
        return out
    }
}
