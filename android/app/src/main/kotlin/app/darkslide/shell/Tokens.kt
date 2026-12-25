package app.darkslide.shell

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.darkslide.R

/*
 * The mockup's tokens (index.html, css/app.css): colours, type roles, easing, times. Read-only for the modules.
 * Sizes of the rows are in Layout.
 */

/** Colours. */
object T {
    val field = Color(0xFF111111)
    val raise = Color(0xFF1B1B1B)
    val line = Color(0xFF2C2C2C)
    val tick = Color(0xFF5A5A5A)
    val ink3 = Color(0xFF7A7A7A)
    val ink2 = Color(0xFFA3A3A3)
    val ink = Color(0xFFEDEDED)
    val safe = Color(0xFFE8472B)
    val veil = Color(0x9E000000)
    val sel = Color(0xFF3A3A3A)
    /** The histogram only. */
    val dataR = Color(0xFFD9534A)
    val dataG = Color(0xFF5DAA5F)
    val dataB = Color(0xFF5B84D6)
}

/** Easing and times, ms. */
object Ease {
    val std = CubicBezierEasing(.2f, .8f, .2f, 1f)
    const val PRESS_BACK = 120
    const val EDGE = 160
    const val FADE = 200
    const val PAD = 300
    const val SHEET_IN = 280
    const val SHEET_OUT = 220
}

@OptIn(ExperimentalTextApi::class)
object Fonts {
    private fun golos(w: Int) = Font(R.font.golos_text, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
    private fun martian(w: Int, wdth: Float) =
        Font(R.font.martian_mono, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w), FontVariation.width(wdth)))

    val text = FontFamily(golos(400), golos(500), golos(600))
    /** Martian Mono at 75 %: values, codes, numerals. */
    val mono = FontFamily(martian(400, 75f), martian(500, 75f))
    /** Martian Mono at 87.5 %: the readout. */
    val monoRead = FontFamily(martian(500, 87.5f))
}

/**
 * A type role. Sizes are the mockup's px and stand for dp: inside the app's content the system font scale is taken out
 * of the density, so 1.sp is 1.dp. Colour is given where the text is drawn (Txt).
 *   free()   grows with «Шрифт» (sheets, the readout)
 *   bound()  stops at 115 % (rail, cells, top strip, «Было», keypad)
 *   fixed()  never scales (edge line, frame labels, group tabs, tape numerals)
 */
class Role(val family: FontFamily, val weight: Int, val size: Float, val line: Float, val tracking: Float = 0f, private val tight: Float = 0f) {
    fun at(k: Float): TextStyle = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight(weight),
        fontSize = (size * k).sp,
        lineHeight = (line * k).sp,
        letterSpacing = (tracking + (1f - k) * tight).em,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        textMotion = TextMotion.Animated,           // advances in fractions of a pixel, as in the browser
    )
    private val cache = HashMap<Float, TextStyle>(3)
    private fun of(k: Float) = cache.getOrPut(k) { at(k) }
    /** Reads the text scale: call it in composition. */
    fun free(): TextStyle = of(Page.layout.ts)
    /** The same for a text of a few lines: they come out about even, without a last line of one short word. */
    fun even(): TextStyle = free().copy(lineBreak = EVEN)
    fun bound(): TextStyle = of(minOf(Page.layout.ts, 1.15f))
    fun fixed(): TextStyle = of(1f)
}

private val EVEN = LineBreak(LineBreak.Strategy.Balanced, LineBreak.Strictness.Strict, LineBreak.WordBreak.Default)

/** The type roles of spec 2.1 and the slots of app.css that set their own line height or tracking. */
object Type {
    val word = Role(Fonts.text, 500, 15f, 20f)
    /** The title of a view. */
    val head = Role(Fonts.text, 600, 15f, 20f)
    val name = Role(Fonts.text, 500, 13f, 16f)
    val nameOn = Role(Fonts.text, 600, 13f, 16f)
    val label = Role(Fonts.text, 500, 12f, 16f)
    val msg = Role(Fonts.text, 500, 13f, 16f)
    val body = Role(Fonts.text, 400, 15f, 22f)
    val title = Role(Fonts.text, 600, 20f, 24f)
    val read = Role(Fonts.monoRead, 500, 16f, 20f)
    val value = Role(Fonts.mono, 500, 13f, 16f)
    /** Capitals: write them so, Compose has no text-transform. */
    val code = Role(Fonts.mono, 400, 12f, 14f, tracking = .04f)
    /** Frame labels: the code role with no tracking. */
    val codeTight = Role(Fonts.mono, 400, 12f, 14f)

    // slots of the shell
    val top = Role(Fonts.text, 500, 15f, 15f, tight = .42f)
    val was = Role(Fonts.text, 500, 15f, 15f)
    val formula = Role(Fonts.mono, 400, 12f, 14f, tracking = -.01f)
    val roLabel = Role(Fonts.text, 500, 12f, 15f)
    val roNum = Role(Fonts.monoRead, 500, 16f, 18.4f)
    val roWord = Role(Fonts.text, 400, 13f, 18.4f)
    val roRange = Role(Fonts.text, 500, 13f, 18.4f)
    val winFilm = Role(Fonts.text, 500, 13f, 13f)
    val winFilmNum = Role(Fonts.mono, 500, 13f, 13f)
    val cellLabel = Role(Fonts.text, 500, 12f, 15f)
    val cellValue = Role(Fonts.mono, 500, 13f, 14.95f, tight = .24f)
    val rail = Role(Fonts.text, 500, 13f, 13f, tight = .24f)
    val railOn = Role(Fonts.text, 600, 13f, 13f, tight = .24f)
    val keys = Role(Fonts.text, 500, 12f, 12f)
}
