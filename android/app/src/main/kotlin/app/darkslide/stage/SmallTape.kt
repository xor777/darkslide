package app.darkslide.stage

import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.animation.DecelerateInterpolator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.darkslide.core.FilmLab
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.label
import app.darkslide.core.papersOf
import app.darkslide.feel.Signal
import app.darkslide.films.Lenta
import app.darkslide.roll.Roll
import app.darkslide.ruler.Ruler
import app.darkslide.shell.Layout
import app.darkslide.shell.Live
import app.darkslide.shell.Sheets
import app.darkslide.shell.T
import app.darkslide.shell.Type
import app.darkslide.shell.main
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The small tape: the ruler in miniature along the top edge of the photo while a finger turns a control in the full view,
 * the name and the value over its hairline (native only). [Turn] says when, [Stage.bandOn] whether it is seen; what it
 * shows it reads from the [Ruler] and the model while drawing, so a move of the finger composes nothing. For films and
 * papers it shows their strip, one mark for each step of the finger.
 */
internal object SmallTape {
    /** The band, dp: a row for the text, a row for the tape, air. */
    const val HEIGHT = 32f
    private const val TEXT = 16f
    private const val TAPE = 12f
    /** Over the photo: the least distance from the top inset. */
    private const val DOWN = 8f
    /** The length of every scale, dp (ruler/Tape.kt). */
    private const val LENGTH = 640f
    /** The drawing with the moving needle keeps this much free at each side, as the big tape does. */
    private const val MARGIN = 12f
    /** From one frame of the roll to the next, dp. */
    const val FRAME = 9f

    /** Is there room for the band above the photo? dp. */
    fun above(photoTop: Float, inset: Float) = photoTop - inset >= HEIGHT

    /**
     * The top of the band where it does not fit above the photo, dp. If the text at least does, it stands in the dark field
     * and the tape alone on the photo; else both lie on the photo. The photo's edge never runs through the text.
     */
    fun over(photoTop: Float, inset: Float) = if (photoTop - inset >= TEXT) photoTop - TEXT else max(photoTop, inset + DOWN)

    /**
     * What stands under the hairline of a strip, dp from its first mark: entry [i] of [n], the finger [slide] dp on its way
     * to another one (to the left, negative, is the next). The strip does not go beyond its ends.
     */
    fun under(i: Int, n: Int, slide: Float): Float = (i * Turn.STEP - slide).coerceIn(min(0f, i * Turn.STEP), max(0f, (n - 1) * Turn.STEP))

    // ---- What a turn tells

    /** The control the band was shown for: with another one selected there is nothing left to draw. Compose state: the next turn may find the band still up. */
    private var id by mutableStateOf("")
    /** Raised for a drawing that nothing else asks for: a flash that is over. */
    private var redraw by mutableIntStateOf(0)
    /** Films and papers: the finger's way since the last step, dp. */
    private var slide by mutableFloatStateOf(0f)
    /** After the release: how far the tape still is from where it comes to rest, dp. */
    private var rest by mutableFloatStateOf(0f)
    private var seating: ValueAnimator? = null
    private var hairUntil = 0L
    private var endUntil = 0L

    fun of(id: String) { this.id = id }

    /** The band shows the roll instead: two fingers pull the film ([Pull]). Compose state. */
    var roll by mutableStateOf(false)
        private set

    fun film() { roll = true }

    fun begin() {
        roll = false
        seating?.cancel()
        rest = 0f
        slide = 0f
        hairUntil = 0L
        endUntil = 0L
    }

    /** The strip under the finger. [met]: what the hand was told; the hairline and the end answer as the ruler's do. */
    fun slide(dx: Float, met: Signal?) {
        slide = dx
        val t = SystemClock.uptimeMillis()
        val ms = when (met) {
            Signal.NOTCH -> 90L.also { hairUntil = t + it }
            Signal.WALL -> 200L.also { endUntil = t + it }
            else -> return
        }
        main.postDelayed({ redraw++ }, ms + 10)
    }

    /** What stands under the hairline now, dp along the scale or the strip. */
    fun place(): Float = strip()?.let { under(it.at, it.n, slide) } ?: Ruler.pos.toFloat()

    /** The finger is up and the value stands: the tape comes from [from] to it in 80 ms, as the big one does. */
    fun seat(from: Float) {
        slide = 0f
        val way = from - place()
        if (!Stage.bandOn || abs(way) < .02f) return
        rest = way
        seating = ValueAnimator.ofFloat(way, 0f).apply {
            duration = 80
            interpolator = DecelerateInterpolator(1.5f)            // 1 − (1 − k)³
            addUpdateListener { rest = it.animatedValue as Float }
            start()
        }
    }

    // ---- The strips

    /** The [entries] of a strip; [marks]: does one begin a group; [usual]: the film's own paper, −1 for the films. */
    private class Row(val of: Any, val entries: List<String>, val marks: List<Boolean>, val usual: Int)
    /** [at]: the entry in hand. */
    private class Strip(val row: Row, val at: Int) { val n get() = row.entries.size }
    private var row: Row? = null
    /** Read in every frame, so built only when the strip is another one ([key]: its list, or the film whose papers they are). */
    private inline fun row(key: Any, build: () -> Row) = row?.takeIf { it.of === key || it.of == key } ?: build().also { row = it }

    /** Null for a control with a scale. */
    private fun strip(): Strip? = when (State.frame.sel.control) {
        "film" -> Lenta.list.let { list ->
            val r = row(list) {
                val kinds = list.map { if (it.startsWith("own:")) "own" else FilmLab.filmById(it)?.group }
                Row(list, list, kinds.mapIndexed { i, k -> i == 0 || k != kinds[i - 1] }, -1)
            }
            Strip(r, r.entries.indexOf(State.applied()))
        }
        "paper" -> State.film().let { film ->
            val r = row(film.id) {
                val list = UI.papersOf(film).map { it.id }
                Row(film.id, list, list.indices.map { it == 0 }, list.indexOf(film.paper))
            }
            Strip(r, r.entries.indexOf(State.paper()?.id))
        }
        else -> null
    }

    // ---- The drawing

    /** [y]: the top edge of the photo, px, on its way too. */
    @Composable
    fun Layer(L: Layout, y: () -> Float) {
        val seen = fading(Stage.bandOn, 100)
        val measurer = rememberTextMeasurer(0)
        val style = Type.code.fixed()
        val words = remember(measurer, style, L.density) { Words(measurer, style) }
        if (roll) return Film(L, words) { seen.value }
        val photo = floor(Stage.picAway.top) / L.density
        val above = above(photo, L.inset.top)
        val top = if (above) 0f else over(photo, L.inset.top)        // of the band in the canvas
        val field = above || photo - L.inset.top >= TEXT             // the text stands in the dark field
        Canvas(
            Modifier.offset { IntOffset(0, if (above) floor(y()).toInt() - HEIGHT.dp.roundToPx() else 0) }
                .fillMaxWidth().height((top + HEIGHT).dp).graphicsLayer { alpha = seen.value },
        ) {
            if (seen.value == 0f) return@Canvas
            Live.value; Ruler.redraw; redraw
            // a view that opens moves the photo away from under the band
            if (State.frame.sel.control != id || Sheets.name != null) return@Canvas
            val film = id == "film"
            words(words, top, if (field) Inks.FIELD else Inks.PHOTO,
                if (film) "" else UI.label(id, State.film()).uppercase(), (if (film) Lenta.name(State.applied()) else State.cell(id)).uppercase())
            if (!above) tape(top + TEXT, Inks.PHOTO, rim = true)
            tape(top + TEXT, if (above) Inks.FIELD else Inks.PHOTO)
        }
    }

    /** The roll while the film is pulled: the band stands to each frame as above, and goes from one place to the other with the pull. */
    @Composable
    private fun Film(L: Layout, words: Words, seen: () -> Float) = Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = seen() }) {
        if (seen() == 0f || Sheets.name != null) return@Canvas
        val (a, b, k) = Pull.tops()
        fun at(photo: Float) = (photo / density).let { if (above(it, L.inset.top)) it - HEIGHT else over(it, L.inset.top) }
        val top = floor((at(a) + (at(b) - at(a)) * k) * density) / density
        fun dark(room: (Float) -> Boolean) = room(a / density) && (k == 0f || room(b / density) && abs(a - b) <= density)
        val clear = dark { above(it, L.inset.top) }
        words(words, top, if (dark { it - L.inset.top >= TEXT }) Inks.FIELD else Inks.PHOTO, "", Pull.said())
        if (!clear) film(top + TEXT, Inks.PHOTO, rim = true)
        film(top + TEXT, if (clear) Inks.FIELD else Inks.PHOTO)
    }

    /** In the dark field the colours of the big tape. On the photo nothing lies under the marks (the owner asked for a scale that does not cover it): a step lighter there, and with a dark [RIM]; the text stands on the plate the tag has. */
    private class Inks(val word: Color, val line: Color, val minor: Color, val mark: Color, val notch: Color, val exposed: Color) {
        companion object {
            val FIELD = Inks(T.ink2, T.line, T.tick, T.ink3, T.ink2, T.ink2)
            private val LIGHT = lerp(T.ink2, T.ink, .5f)
            val PHOTO = Inks(T.ink, T.ink2, LIGHT, LIGHT, LIGHT, T.ink)
        }
    }

    private val RIM = Color.Black.copy(alpha = .45f)
    /** All rims of one drawing: where two of them meet they are no darker. */
    private val rims = Path()

    /** The line of text, laid out again only when it says something else. */
    private class Words(private val measurer: TextMeasurer, private val style: TextStyle) {
        private var key = ""
        private var wide = 0
        private var done: TextLayoutResult? = null
        fun of(name: String, value: String, ink: Color, width: Int): TextLayoutResult {
            val k = "$name|$value|${ink.value}"
            done?.let { if (k == key && width == wide) return it }
            val text = buildAnnotatedString {
                if (name.isNotEmpty()) withStyle(SpanStyle(ink)) { append(name); append(' ') }
                append(value)
            }
            key = k
            wide = width
            return measurer.measure(text, style, TextOverflow.Ellipsis, softWrap = false, maxLines = 1, constraints = Constraints(maxWidth = width)).also { done = it }
        }
    }

    /** «ЭКСПОЗИЦИЯ +0,35»; for the films the name alone, for the roll the place of the frame. */
    private fun DrawScope.words(words: Words, top: Float, inks: Inks, name: String, value: String) {
        if (value.isEmpty()) return
        val m = words.of(name, value, inks.word, (size.width - 16 * density).toInt())
        // the tracking after the last letter is not part of what is centred
        val x = (size.width - (m.size.width - .48f * density)) / 2
        val y = (top * density + (TEXT * density - m.size.height) / 2).roundToInt().toFloat()
        if (inks === Inks.PHOTO) {                           // on the photo: the plate of the stage's tags, no wider than the words need
            val side = (8 * density).roundToInt().toFloat()
            val over = (2 * density).roundToInt().toFloat()
            val y0 = (top * density).roundToInt().toFloat() - over
            drawRect(T.veil, Offset(x.roundToInt() - side, y0), Size(m.size.width - .48f * density + 2 * side, (TEXT * density).roundToInt() + over))                     // down to the tape's row and no further: the marks stand clear of it
        }
        drawText(m, T.ink, Offset(x.roundToInt().toFloat(), y))
    }

    /** The roll as a scale, drawn like [tape]: a tick for each frame of the view in sight, tall for a developed one. */
    private fun DrawScope.film(top: Float, inks: Inks, rim: Boolean = false) {
        val list = Roll.shown
        val pos = Pull.place() ?: return
        if (list.isEmpty()) return
        val r = density
        val one = max(1, r.roundToInt()).toFloat()
        val half = (one.toInt() shr 1).toFloat()
        val thick = max(1, (1.5f * r).roundToInt()).toFloat()
        fun px(v: Float) = (v * r).roundToInt().toFloat()
        val bottom = px(top + TAPE) - px(1.5f)
        val edge = max(1f, half)
        fun bar(color: Color, x: Float, y: Float, w: Float, h: Float) =
            if (rim) rims.addRect(Rect(x - edge, y - edge, x + w + edge, y + h + edge)) else drawRect(color, Offset(x, y), Size(w, h))
        if (rim) rims.rewind()
        val W = size.width / r
        fun at(i: Int) = W / 2 + (i - pos) * FRAME
        val b0 = max(0f, px(at(0)) - half)
        val b1 = min(size.width, px(at(list.size - 1)) - half + one)
        if (b1 > b0) bar(inks.line, b0, bottom - one, b1 - b0, one)
        val marks = Roll.marks
        for (i in seen(pos, W, list.size)) {
            val tall = list[i].key in marks
            val len = px(if (tall) 9f else 4f)
            bar(if (tall) inks.mark else inks.minor, px(at(i)) - half, bottom - len, one, len)
        }
        bar(T.safe, (W / 2 * r - thick / 2).roundToInt().toFloat(), px(top), thick, px(top + TAPE) - px(top))
        if (rim) drawPath(rims, RIM)
    }

    /** The frames of a roll of [n] whose ticks lie in a window of [width] dp with [pos] in the middle. */
    fun seen(pos: Float, width: Float, n: Int): IntRange =
        max(0, floor(pos - width / 2 / FRAME).toInt())..min(n - 1, ceil(pos + width / 2 / FRAME).toInt())

    /** The big tape's marks at half their height, on whole pixels; [top]: of the row, dp. [rim]: only what goes under them on a photo, one step wider and dark. */
    private fun DrawScope.tape(top: Float, inks: Inks, rim: Boolean = false) {
        val r = density
        val W = size.width / r
        val t = SystemClock.uptimeMillis()
        val one = max(1, r.roundToInt()).toFloat()
        val half = (one.toInt() shr 1).toFloat()
        val thick = max(1, (1.5f * r).roundToInt()).toFloat()
        fun px(v: Float) = (v * r).roundToInt().toFloat()
        val yTop = px(top)
        val yEnd = px(top + TAPE)
        val bottom = yEnd - px(1.5f)
        val edge = max(1f, half)
        fun bar(color: Color, x: Float, y: Float, w: Float, h: Float) =
            if (rim) rims.addRect(Rect(x - edge, y - edge, x + w + edge, y + h + edge)) else drawRect(color, Offset(x, y), Size(w, h))
        if (rim) rims.rewind()
        fun tick(x: Float, len: Float, color: Color) { if (x > -8 && x < W + 8) bar(color, px(x) - half, bottom - px(len), one, px(len)) }
        fun base(x0: Float, x1: Float) {
            val b0 = max(0f, px(x0) - half)
            val b1 = min(size.width, px(x1) - half + one)
            if (b1 > b0) bar(inks.line, b0, bottom - one, b1 - b0, one)
        }
        fun home(x: Float, on: Boolean) {
            if (x <= -8 || x >= W + 8) return
            val more = if (on) one else max(1f, half)                // seen on both sides of the hairline that stands on it
            bar(if (on) T.ink else inks.notch, (x * r - thick / 2).roundToInt() - more, bottom - px(9f), thick + 2 * more, px(9f))
        }

        var hx = W / 2
        var hair = Ruler.hairUntil
        var end: Float? = null                                       // the end that was run into
        val strip = strip()
        val s = Ruler.scale
        if (strip != null) {
            hair = hairUntil
            if (strip.at >= 0 || strip.row.usual < 0) {
                val pos = under(strip.at, strip.n, slide) + rest
                fun at(i: Int) = W / 2 + i * Turn.STEP - pos
                base(at(0), at(strip.n - 1))
                strip.row.marks.forEachIndexed { i, first -> tick(at(i), if (first) 9f else 6f, inks.mark) }
                if (strip.row.usual >= 0) home(at(strip.row.usual), strip.at == strip.row.usual)
                if (t < endUntil) end = at(strip.at)
            }
        } else if (s != null) {
            val fixed = Ruler.needle
            val pos = Ruler.pos.toFloat() + rest
            fun at(p: Double) = if (fixed) MARGIN + p.toFloat() * (W - 2 * MARGIN) / LENGTH else W / 2 + p.toFloat() - pos
            base(at(0.0), at(LENGTH.toDouble()))
            for (k in Ruler.coarse) when (k.kind) {
                "minor" -> if (!fixed) tick(at(k.p), 3f, inks.minor)
                "major" -> tick(at(k.p), 6f, inks.mark)
                else -> tick(at(k.p), 9f, inks.mark)
            }
            val xd = at(Ruler.pd)
            val xv = if (fixed) MARGIN + pos * (W - 2 * MARGIN) / LENGTH else W / 2
            home(xd, State.get(Ruler.id) == s.def)
            // the exposed strip: from the default to the value
            val e0 = px(min(xd, xv).coerceIn(0f, W))
            val e1 = px(max(xd, xv).coerceIn(0f, W))
            val high = max(2, (1.5f * r).roundToInt()).toFloat()
            if (e1 - e0 > .5f * r) bar(inks.exposed, e0, (bottom - one / 2 - high / 2).roundToInt().toFloat(), e1 - e0, high)
            hx = xv
            if (t < Ruler.endUntil) end = at(Ruler.endP)
        }
        bar(if (t < hair) T.ink else T.safe, (hx * r - thick / 2).roundToInt().toFloat(), yTop, thick, yEnd - yTop)
        end?.let { tick(it, 9f, T.ink) }                             // it lies under the hairline, so it goes on top
        if (rim) drawPath(rims, RIM)
    }
}
