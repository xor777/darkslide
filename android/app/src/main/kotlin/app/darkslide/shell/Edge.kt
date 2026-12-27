package app.darkslide.shell

import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.darkslide.core.Part
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.has
import app.darkslide.core.t
import app.darkslide.roll.Roll
import app.darkslide.views.Kadry

/**
 * The edge line «кромка», the one line that speaks (UI.edge in js/panel.js): four grades over the formula. Text is a string
 * or the parts UI.undoLine and UI.stepLabel give.
 */
object Edge {
    private const val NOTE_MS = 2600L
    private const val HINT_MS = 4000L
    private const val MESSAGE_MS = 5000L
    private const val HINT_GAP = 8000L

    enum class Grade { NOTE, HINT, MESSAGE, FAIL }
    internal class Line(val grade: Grade, val parts: List<Part>, val ms: Long, action: String?, fn: (() -> Unit)?) {
        val action = if (fn == null) null else action
        val fn = if (action == null) null else fn
    }

    /** What stands above the formula, or null. */
    internal var line by mutableStateOf<Line?>(null)
        private set
    private var parked: Line? = null                 // a message waiting under a failure
    private var lastHint = -1_000_000L
    private val over = Runnable { set(null) }

    private fun set(want: Line?) {
        var next = want
        main.removeCallbacks(over)
        if (next == null && parked != null) { next = parked; parked = null }
        line = next
        if (next != null && next.ms > 0) main.postDelayed(over, next.ms)
    }

    /** 2,6 s; replaces a note or a hint; false (dropped) under a message or a failure. */
    fun note(text: String): Boolean = note(listOf(Part(text)))
    fun note(parts: List<Part>): Boolean {
        if (line.let { it != null && it.grade >= Grade.MESSAGE }) return false
        set(Line(Grade.NOTE, parts, NOTE_MS, null, null))
        return true
    }

    /**
     * The hint 'hint.<id>' for 4 s, once ever, only while the formula shows and not within 8 s of another one. Call it
     * right after the user's own action. ids: hold, fine, reset, all, face.grain, face.halation, peek, cell, turn, choose, drawer, pull, sheet.
     */
    fun hint(id: String): Boolean {
        if (Page.hidden || Drawer.out || Kadry.on) return false       // the line is out of sight or leaving: said there, a hint would be lost
        val seen = id.substringBefore('.')            // «face» is one hint with two wordings
        val t = SystemClock.uptimeMillis()
        if (line != null || State.hintSeen(seen) || t - lastHint < HINT_GAP || !UI.has("hint.$id")) return false
        lastHint = t
        State.hintDone(seen)
        set(Line(Grade.HINT, listOf(Part(UI.t("hint.$id"))), HINT_MS, null, null))
        return true
    }

    /** 5 s; replaces a note, a hint or an older message; waits under a failure. A tap on [action] runs [fn]. */
    fun message(text: String, action: String? = null, fn: (() -> Unit)? = null) = message(listOf(Part(text)), action, fn)
    fun message(parts: List<Part>, action: String? = null, fn: (() -> Unit)? = null) {
        val m = Line(Grade.MESSAGE, parts, MESSAGE_MS, action, fn)
        if (line?.grade == Grade.FAIL) parked = m else set(m)
    }

    /** At once over anything; stays until it is touched. A message it covers comes back afterwards. */
    fun fail(text: String, action: String? = null, fn: (() -> Unit)? = null) {
        line?.let { if (it.grade == Grade.MESSAGE) parked = it }
        set(Line(Grade.FAIL, listOf(Part(text)), 0, action, fn))
    }

    /** Dismisses a note, a hint or a message; with [all] a failure too. */
    fun clear(all: Boolean = false) {
        if (all) { parked = null; if (line != null) set(null) }
        else if (line.let { it != null && it.grade != Grade.FAIL }) set(null)
    }

    internal fun tap() {
        if (line.let { it != null && it.grade >= Grade.MESSAGE }) set(null) else Sheets.open("recipe")
    }
    internal fun act() {
        val fn = line?.fn ?: return
        set(null)
        fn()
    }
}

/** The row is its own tap target. */
@Composable
internal fun EdgeRow(L: Layout) {
    Box(Modifier.fillMaxWidth().height(L.edge.dp).background(T.field).solid()) {
        Row(Modifier.widthIn(max = L.cap.dp).fillMaxSize().align(Alignment.Center)) {
            val line = Edge.line
            val p = rememberPress()
            Box(Modifier.weight(1f).fillMaxHeight().press(p) { Edge.tap() }) {
                Crossfade(line, Modifier.fillMaxSize(), tween(Ease.EDGE, easing = LinearEasing), label = "edge") { EdgeText(it) }
            }
            if (line?.action != null) {
                val a = rememberPress()
                Box(
                    Modifier.widthIn(min = 88.dp).fillMaxHeight().press(a) { Edge.act() }.padding(start = 8.dp, end = 12.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    // underlined, 1 dp thick, 3 dp under the baseline (13 dp text in a 16 dp line: baseline at 12,5)
                    Txt(line.action, Type.msg.fixed(), T.ink, Modifier.drawBehind {
                        val y = 16.dp.toPx()
                        drawLine(T.ink, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    })
                }
            }
        }
    }
}

/** The recipe, and at the end the place of an own frame in its shoot: a long recipe fades before it. */
@Composable
private fun FormulaText() {
    val place = settled { Roll.current?.let(Roll::where) }?.let { "${it[0]}/${it[1]}" }
    Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).fillMaxHeight().fadeEnd(), verticalAlignment = Alignment.CenterVertically) {
            Txt(live { State.formula().text }.uppercase(), Type.formula.fixed(), T.ink2)
        }
        if (place != null) Txt(place, Type.formula.fixed(), T.ink2, Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun EdgeText(line: Edge.Line?) {
    if (line == null) return FormulaText()
    Row(
        Modifier.fillMaxSize().padding(horizontal = 12.dp).fadeEnd().semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = if (line.grade >= Edge.Grade.MESSAGE) T.ink else T.ink2
        if (line.grade == Edge.Grade.FAIL) { Dot(size = 6.dp); Spacer(Modifier.width(8.dp)) }
        for (part in line.parts) {
            val icon = part.icon
            if (icon != null) Ico(icon, { color }, Modifier.padding(horizontal = 5.dp)) else Txt(part.text.orEmpty(), Type.msg.fixed(), color)
        }
    }
}
