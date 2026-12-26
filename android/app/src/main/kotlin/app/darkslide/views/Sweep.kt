package app.darkslide.views

import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.darkslide.core.FilmLab
import app.darkslide.core.State
import app.darkslide.feel.Feel
import app.darkslide.feel.Signal
import app.darkslide.films.Lenta
import app.darkslide.roll.Loaded
import app.darkslide.roll.Looks
import app.darkslide.shell.Page
import app.darkslide.shell.T
import app.darkslide.shell.Type
import app.darkslide.shell.main
import app.darkslide.stage.Turn
import app.darkslide.stage.fading
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One finger sideways over the sheet «Кадры»: it steps the loaded film, to the left is the next one, and every untouched
 * frame follows. The way of it is decided once: up and down is the list's own from the system's threshold on, sideways it
 * is ours after 16 dp. Positions are px of the window.
 */
internal object Sweep {
    /** The system's strips at the sides, dp. */
    private const val SIDE = 30f
    private const val DECIDE = 16f
    private const val STAYS = 600L

    /** The band is seen. Compose state. */
    var on by mutableStateOf(false)
        private set
    /** Counts the gestures that are over: the pictures come at their full size then. Compose state. */
    var rests by mutableIntStateOf(0)
        private set
    /** The finger's way since the last step, dp; after it lifted, what is left of it. */
    private var way by mutableFloatStateOf(0f)
    private var endUntil = 0L
    private var redraw by mutableIntStateOf(0)
    private var seating: ValueAnimator? = null

    private var id: PointerId? = null
    private var x0 = 0f
    private var y0 = 0f
    private var over = false
    private var travel: Turn.Travel? = null
    /** This gesture has met an end of the strip: it is told once, also when the finger goes back a film and comes again. */
    private var walled = false
    private val quiet = Runnable { if (travel == null) on = false }

    fun event(e: PointerEvent, slop: Float) {
        for (c in e.changes) {
            if (c.changedToDownIgnoreConsumed()) {
                if (id != null) { finish(); over = true; continue }          // a second finger ends it; what was stepped stays
                id = c.id
                down(c.position.x, c.position.y)
            } else if (c.id == id) {
                if (c.changedToUpIgnoreConsumed()) {
                    if (travel != null) c.consume()
                    id = null
                    finish()
                } else if (move(c.position.x, c.position.y, slop)) c.consume()
            }
        }
    }

    fun gone() { id = null; finish() }

    private fun down(x: Float, y: Float) {
        val d = Page.layout.density
        val i = Page.layout.inset
        val right = (Page.layout.W + i.left + i.right) * d
        x0 = x
        y0 = y
        over = x < SIDE * d || x > right - SIDE * d || !Kadry.follows
    }

    /** True: the finger is ours, or the menu's, and the list and the cells hear no more of it. */
    private fun move(x: Float, y: Float, slop: Float): Boolean {
        if (Kadry.held != null) { over = true; return true }
        val d = Page.layout.density
        travel?.let { t ->
            val met = t.move((x - x0) / d) { dir -> if (Loaded.step(dir)) Signal.TOOTH to true else Signal.WALL to false }
            way = t.way
            if (met != null) {
                val again = met == Signal.WALL && walled
                if (!again) Feel.play(met)
                if (met == Signal.WALL && !again) { walled = true; endUntil = System.nanoTime() + 200_000_000; main.postDelayed({ redraw++ }, 210) }
            }
            return true
        }
        if (over) return false
        val dx = x - x0
        val dy = y - y0
        if (abs(dy) >= slop) { over = true; return false }                   // the list has it
        if (hypot(dx, dy) < DECIDE * d) return false
        x0 = x                                                               // nothing jumps by the threshold
        seating?.cancel()
        way = 0f
        endUntil = 0L
        travel = Turn.Travel()
        walled = false
        Looks.moving = true
        main.removeCallbacks(quiet)
        on = true
        State.hintDone("film")                                               // found without being told
        Kadry.told()
        return true
    }

    private fun finish() {
        if (travel == null) return
        travel = null
        Looks.moving = false
        rests++
        seating = ValueAnimator.ofFloat(way, 0f).apply {
            duration = 80
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { way = it.animatedValue as Float }
            start()
        }
        main.postDelayed(quiet, STAYS)
    }

    /** Tests: a finger that goes [dx] dp sideways in [ms], from the middle of the sheet. */
    fun pretend(dx: Float, ms: Long) {
        val L = Page.layout
        val x = (L.inset.left + L.W / 2) * L.density
        val steps = max(1, (ms / 8).toInt())
        down(x, 0f)
        for (i in 1..steps) main.postDelayed({ move(x + dx * L.density * i / steps, 0f, 8 * L.density) }, ms * i / steps)
        main.postDelayed({ finish() }, ms + 8)
    }

    // ---- The band: the names of the strip as a tape under the red hairline, in the manner of stage/SmallTape.kt

    const val BAND = 34f
    private const val TEXT = 18f
    private const val TAPE = 12f
    private const val APART = 18f

    /** The strip laid out: the middle of every name along the tape, px, and whether it begins a group. */
    private class Tape(val of: List<String>, val names: List<TextLayoutResult>, val at: FloatArray, val first: BooleanArray)

    @Composable
    fun Band(modifier: Modifier) {
        val seen = fading(on, 100)
        val measurer = rememberTextMeasurer(0)
        val style = Type.code.fixed()
        val density = Page.layout.density
        val entries = Loaded.strip()
        val tape = remember(entries, density, style) {
            val names = entries.map { measurer.measure(Lenta.name(it).uppercase(), style, softWrap = false, maxLines = 1) }
            val at = FloatArray(names.size)
            for (i in 1 until at.size) at[i] = at[i - 1] + (names[i - 1].size.width + names[i].size.width) / 2f + APART * density
            val kinds = entries.map { if (it.startsWith("own:")) "own" else FilmLab.filmById(it)?.group }
            Tape(entries, names, at, BooleanArray(at.size) { it == 0 || kinds[it] != kinds[it - 1] })
        }
        Canvas(modifier.graphicsLayer { alpha = seen.value }) {
            if (seen.value == 0f || tape.at.isEmpty()) return@Canvas
            Loaded.stamp; redraw
            val r = density
            fun px(v: Float) = (v * r).roundToInt().toFloat()
            drawRect(T.field)
            val i = Loaded.at()
            if (i !in tape.at.indices) return@Canvas
            val k = way / Turn.STEP
            // the finger to the right: the one before comes under the hairline
            val next = (if (k > 0) i - 1 else i + 1).coerceIn(tape.at.indices)
            val pos = tape.at[i] + (tape.at[next] - tape.at[i]) * min(1f, abs(k))
            fun x(n: Int) = size.width / 2 + tape.at[n] - pos
            val one = max(1f, px(1f))
            val bottom = px(TEXT + TAPE) - px(1.5f)
            val b0 = max(0f, x(0))
            val b1 = min(size.width, x(tape.at.size - 1))
            if (b1 > b0) drawRect(T.line, Offset(b0, bottom - one), Size(b1 - b0, one))
            for (n in tape.at.indices) {
                val m = tape.names[n]
                val at = x(n)
                if (at + m.size.width < 0 || at - m.size.width > size.width) continue
                drawText(m, if (n == i) T.ink else T.ink3, Offset((at - m.size.width / 2f).roundToInt().toFloat(), px((TEXT - 14f) / 2)))
                val h = px(if (tape.first[n]) 9f else 6f)
                drawRect(T.ink3, Offset((at - one / 2).roundToInt().toFloat(), bottom - h), Size(one, h))
            }
            val thick = max(1f, px(1.5f))
            drawRect(T.safe, Offset(((size.width - thick) / 2).roundToInt().toFloat(), px(TEXT)), Size(thick, px(TAPE)))
            if (System.nanoTime() < endUntil) drawRect(T.ink, Offset((x(i) - one).roundToInt().toFloat(), bottom - px(9f)), Size(2 * one, px(9f)))
        }
    }
}

/** On the sheet, before its list and its cells hear of the finger. */
internal fun Modifier.sweep(): Modifier = pointerInput(Unit) {
    try { awaitPointerEventScope { while (true) Sweep.event(awaitPointerEvent(PointerEventPass.Initial), viewConfiguration.touchSlop) } } finally { Sweep.gone() }
}
