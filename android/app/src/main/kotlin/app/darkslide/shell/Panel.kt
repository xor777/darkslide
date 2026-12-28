package app.darkslide.shell

import android.os.SystemClock
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.darkslide.core.CommitEvent
import app.darkslide.core.HistoryEvent
import app.darkslide.core.SelectEvent
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.undoLine

/** Bus event 'mode'. */
data class ModeEvent(val mode: String, val prev: String?)
/** Bus event 'drag', from the ruler: a drag of the tape or the readout passed its threshold, or ended. */
data class DragEvent(val on: Boolean, val id: String)

/**
 * Which rows the panel shows (UI.panel). Its rows are drawn from the model in PanelRows.kt.
 *   strip    the place «Плёнка» with the film selected: the strip in place of the band and the cells
 *   tiles    «Бумага» is selected: the paper tiles between «−» and «+»
 *   keypad   the ruler called keypad(true): the keypad in place of the band, the cells and the rail
 *   tape     everything else
 */
object Panel {
    class Entry(val text: String, val range: String)

    /** Compose state; bus event 'mode' { mode, prev } on every change. */
    var mode by mutableStateOf("tape")
        private set
    internal var typing by mutableStateOf<Entry?>(null)
        private set
    private var keypadOn = false
    private var drags = 0
    private var dragOn = false
    private var dragEnd = -1_000_000L

    /** The ruler opens or closes its keypad: the rows change. */
    fun keypad(on: Boolean) {
        keypadOn = on
        if (!on) typing = null
        renderMode()
    }

    /** While a number is typed: line 2 of the readout is [text] with a caret and, while it is empty, [range]. null ends it. */
    fun entry(text: String?, range: String = "") { typing = text?.let { Entry(it, range) } }

    private fun modeOf(): String {
        val sel = State.frame.sel
        return when {
            keypadOn -> "keypad"
            sel.place == "film" && sel.control == "film" -> "strip"
            sel.control == "paper" -> "tiles"
            else -> "tape"
        }
    }
    private fun renderMode() {
        val m = modeOf()
        if (m == mode) return
        val prev = mode
        mode = m
        UI.emit("mode", ModeEvent(m, prev))
    }

    /** The control Back selects: the first face behind the second one, the film behind «Сила». Places are peers, so null elsewhere. */
    private val behind by derivedStateOf {
        Live.marks
        val sel = State.frame.sel
        if (sel.control == "strength") "film" else State.place().cells.find { it.face == sel.control }?.id
    }

    internal fun init() {
        mode = modeOf()
        Back.on(3, { behind != null }) { behind?.let { State.select(State.frame.sel.place, it) } }
        UI.on("frame") { renderMode() }
        UI.on("look") { renderMode() }
        UI.on<SelectEvent> { s ->
            renderMode()
            // «Зерно» or «Ореол» selected: their second face is worth a word
            if (s.control == "grain" || s.control == "halation") Edge.hint("face." + s.control)
        }
        UI.on<HistoryEvent> { h -> if (h.kind == "undo" || h.kind == "redo") Edge.message(UI.undoLine(h.kind, h.step)) }
        UI.on("drag") { d ->
            dragOn = (d as DragEvent).on
            if (!dragOn) dragEnd = SystemClock.uptimeMillis()
        }
        UI.on<CommitEvent> { hints() }
    }

    // Hints that follow a finished gesture, one at a time.
    private fun hints() {
        if (app.darkslide.stage.Turn.mine()) return               // it has a hint of its own
        val wasDrag = dragOn || SystemClock.uptimeMillis() - dragEnd < 60
        if (wasDrag) drags++
        if (wasDrag && Edge.hint("hold")) return
        if (wasDrag && drags >= 3) Edge.hint("fine")
    }
}
