package app.darkslide.stage

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.label
import app.darkslide.feel.Feel
import app.darkslide.feel.Track
import app.darkslide.feel.Weight
import app.darkslide.shell.Back
import app.darkslide.shell.Layout
import app.darkslide.shell.T
import app.darkslide.shell.Type
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One finger up or down on the photo: the ruler turned upright (native only). Every control of the deck in the rail's
 * order rides with the finger under a fixed hairline; the one under it is selected when the finger lifts.
 */
internal object Choose {
    private const val ROW = 30f

    /** [head]: the place's name, over its first control. */
    private class Row(val place: String, val id: String, val name: String, val head: String?)

    private class Drawn(val name: TextLayoutResult, val head: TextLayoutResult?)

    private var rows by mutableStateOf<List<Row>>(emptyList())
    /** What stands under the hairline, in rows. */
    private var at by mutableFloatStateOf(0f)
    /** Compose state. */
    var isOpen by mutableStateOf(false)
        private set
    private var from = 0f                        // the row under the hairline where [last] was counted
    private var origin = 0f
    /** The list is a ruler stood upright: a row passes where the one under the hairline changes, and it has two ends. */
    private var track: Track? = null
    private var lastDy = 0f

    fun init() {
        Back.on(40, { isOpen }) { Gestures.drop() }
        // the deck or the ground under the list changed
        // («hidden» is not among them: a choice may begin while the rows are still leaving)
        for (type in listOf("frame", "look", "layout", "sheet")) UI.on(type) { if (isOpen) Gestures.drop() }
    }

    fun begin(): Boolean {
        if (State.frame.film == UI.NONE) return false            // there is one control
        val film = State.film()
        val list = State.places().flatMap { p ->
            p.controls.mapIndexed { i, id -> Row(p.id, id, UI.label(id, film), if (i == 0) p.label.uppercase() else null) }
        }
        val i = list.indexOfFirst { it.id == State.frame.sel.control }
        if (i < 0) return false
        rows = list
        from = i.toFloat()
        origin = 0f
        at = from
        lastDy = 0f
        track = Feel.track(List(list.size - 1) { (it + .5) * ROW }, -1.0, 0.0, (list.size - 1.0) * ROW, i * ROW.toDouble())
        isOpen = true
        return true
    }

    /** [dy]: dp from where the choice began; up brings the later controls. */
    fun move(dy: Float) {
        if (!isOpen) return
        val want = from - (dy - origin) / ROW
        at = want.coerceIn(0f, rows.size - 1f)
        if (at != want) { from = at; origin = dy }               // past an end: the way back starts at once
        val met = track?.move(at * ROW.toDouble(), (lastDy - dy).toDouble(), Feel.time)
        lastDy = dy
        if (met != null) Feel.play(met, if (rows[at.roundToInt()].head != null) Weight.FULL else Weight.LIGHT)
    }

    fun end() {
        if (!isOpen) return
        val row = rows[at.roundToInt()]
        isOpen = false
        State.hintDone("choose")
        State.select(row.place, row.id)
    }

    fun cancel() { isOpen = false }

    @Composable
    fun Layer(L: Layout) {
        val seen by fading(isOpen, 100)
        val list = rows
        val measurer = rememberTextMeasurer(0)
        val nameStyle = Type.word.bound()
        val headStyle = Type.code.at(minOf(L.ts, 1.15f))
        val drawn = remember(list, nameStyle, headStyle, L.density) {
            list.map { r -> Drawn(measurer.measure(r.name, nameStyle, softWrap = false, maxLines = 1), r.head?.let { measurer.measure(it, headStyle, softWrap = false, maxLines = 1) }) }
        }
        val widest = drawn.maxOfOrNull { it.name.size.width } ?: 0
        val headed = drawn.maxOfOrNull { it.head?.size?.width ?: 0 } ?: 0
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = seen }) {
            if (seen == 0f || drawn.isEmpty()) return@Canvas
            val d = density
            val f = Stage.free
            val free = RectF(f.left * d, f.top * d, size.width - f.right * d, size.height - f.bottom * d)
            val photo = Stage.hairRect
            drawRect(T.field, Offset(photo.left, photo.top), Size(photo.width(), photo.height()), VEIL)
            // held sideways the free rectangle is narrow: the list may use the margins beside it, and moves over for the places' names
            val lo = minOf(free.left, Stage.vis.left)
            val hi = maxOf(free.right, size.width - Stage.vis.right)
            val need = headed + 20 * d + widest / 2f
            val cx = free.centerX().let { if (it - need >= lo) it else maxOf(it, minOf(lo + 4 * d + need, hi - 4 * d - widest / 2f)) }
            val cy = free.centerY()
            val row = ROW * d
            clipRect(lo, free.top, hi, free.bottom) {
                var near = 0f                                    // where the place's name nearest to the hairline begins
                var line = 1f                                    // how much of the hairline is seen there
                drawn.forEachIndexed { i, r ->
                    val y = cy + (i - at) * row
                    val a = strength((y - cy) / row)
                    if (a > 0f) drawText(r.name, if (i == at.roundToInt()) T.ink else T.ink2, Offset(cx - r.name.size.width / 2f, y - r.name.size.height / 2f), a)
                    val h = r.head ?: return@forEachIndexed
                    val hy = y - row / 2                         // between its first control and the place before
                    val ha = strength((hy - cy) / row)
                    val hx = cx - widest / 2f - 20 * d - h.size.width
                    val clear = ((abs(hy - cy) - h.size.height / 2f) / (row / 2 - h.size.height / 2f)).coerceIn(0f, 1f)
                    if (clear < line) { line = clear; near = hx - 6 * d }
                    if (ha > 0f) drawText(h, T.ink2, Offset(hx, hy - h.size.height / 2f), ha)
                }
                // the hairline leaves the name free, and fades where a place's name passes through it
                val gap = widest / 2f + 10 * d
                fun hair(x0: Float, x1: Float, a: Float) { if (x1 > x0) drawRect(T.safe, Offset(x0, cy - d / 2), Size(x1 - x0, d), a) }
                val end = cx - gap
                if (line == 1f) hair(lo, end, 1f) else {
                    hair(lo, near, 1f)
                    hair(maxOf(lo, near), end, line)
                }
                hair(cx + gap, hi, 1f)
            }
        }
    }

    private const val VEIL = .8f
    /** About seven rows in view, the outer ones fading. */
    private fun strength(rows: Float) = ((3.9f - abs(rows)) / 2.6f).coerceIn(0f, 1f)
}
