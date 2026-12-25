package app.darkslide.stage

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.darkslide.core.CommitEvent
import app.darkslide.core.EngineLook
import app.darkslide.core.Frame
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.frameCopy
import app.darkslide.core.frameWithFilm
import app.darkslide.core.frameWithOwn
import app.darkslide.core.label
import app.darkslide.core.toEngine
import app.darkslide.films.Lenta
import app.darkslide.ruler.Grip
import app.darkslide.ruler.Ruler
import app.darkslide.shell.Back
import app.darkslide.shell.Edge
import app.darkslide.shell.Page
import app.darkslide.shell.Panel
import app.darkslide.shell.Sheets
import app.darkslide.shell.main
import kotlin.math.abs

/**
 * One finger sideways on the photo turns the selected control (native only). The tape's controls go through the ruler's
 * grip, with all its rules; films and papers go by steps, as their strips move: to the left is the next one. In the full
 * view the stage's tag names the control and its value.
 */
internal object Turn {
    /** Films and papers: dp of travel for one step. */
    private const val STEP = 56f
    private const val TAG_STAYS = 600L

    private var grip: Grip? = null
    private var steps: Steps? = null
    /** Steps are under way: Back takes them back (a grip has the ruler's own link). Compose state. */
    private var stepping by mutableStateOf(false)
    private var on = false

    /** The view that ticks, given by the layer while it is on screen. */
    var haptic: ((Int) -> Unit)? = null
    fun tick() { haptic?.invoke(HapticFeedbackConstants.CLOCK_TICK) }

    // for the hint
    private var elsewhere = 0
    private var endedAt = -1_000L

    fun init() {
        Back.on(40, { stepping }) { Gestures.drop() }
        UI.on("value") { tell() }
        UI.on("hidden") { if (it == false) quiet.run() else tell() }       // a turn may begin while the rows are still leaving
        UI.on<CommitEvent> {
            // a step of one control has an id, films and whole recipes have a text
            if (mine() || it.step.label.id == null || Page.hidden) return@on
            if (++elsewhere >= 5) Edge.hint("turn")
        }
    }

    /** A change of now comes from the photo: the hints about the tape have nothing to say to it. */
    fun mine() = on || SystemClock.uptimeMillis() - endedAt < 60

    /** Nothing is open that the finger would work behind. */
    fun may() = !Proba.isOpen && Panel.mode != "keypad" && Sheets.name == null

    /** False: nothing here can be turned now. */
    fun begin(): Boolean {
        val id = State.frame.sel.control
        if (id == "film" || id == "paper") { steps = Steps(id == "film"); stepping = true } else grip = Ruler.remote() ?: return false
        on = true
        State.hintDone("turn")                                   // found without being told
        tell()
        return true
    }

    /** [dx]: dp from where the turn began. */
    fun move(dx: Float) {
        grip?.move(dx)
        steps?.let { it.move(dx); tell() }
    }

    fun end() {
        grip?.end()
        steps?.end()
        over()
        if (!Page.hidden) Edge.hint("choose")
    }

    /** What stood before returns. */
    fun cancel() {
        grip?.cancel()
        steps?.rewind()
        over()
    }

    private fun over() {
        if (!on) return
        tell()
        on = false
        grip = null
        steps = null
        stepping = false
        endedAt = SystemClock.uptimeMillis()
        main.postDelayed(quiet, TAG_STAYS)
    }

    // ---- The tag of the full view

    private val quiet = Runnable { if (!on) Stage.tell(null) }

    /** «ЭКСПОЗИЦИЯ +0,35»; for the films the name alone. */
    private fun tell() {
        if (!on || !Page.hidden) return
        main.removeCallbacks(quiet)
        val id = State.frame.sel.control
        Stage.tell((if (id == "film") Lenta.name(State.applied()) else UI.label(id, State.film()) + " " + State.cell(id)).uppercase())
    }

    // ---- Films and papers

    /** Every step is the strip's own; when the finger lifts they become one step of the history. */
    private class Steps(val films: Boolean) {
        private val before: Frame = UI.frameCopy(State.frame)
        private val first = now()
        private var written = 0
        private var at = 0f
        private var stopped = 0

        private fun now(): String? = if (films) State.applied() else State.paper()?.id

        fun move(dx: Float) {
            while (abs(dx - at) >= STEP) {
                val right = dx > at
                val dir = if (right) -1 else 1
                val was = now()
                val i = State.history().i
                if (films) Lenta.stepFilm(dir) else Lenta.stepPaper(dir)
                if (now() == was) {                              // the end of the strip: the way back starts at once
                    if (stopped != dir) haptic?.invoke(HapticFeedbackConstants.CONTEXT_CLICK)
                    stopped = dir
                    at = dx
                    return
                }
                // a film change is always a step of its own, papers in quick succession are one
                written += if (films) 1 else State.history().i - i
                stopped = 0
                at += if (right) STEP else -STEP
                tick()
            }
        }

        fun rewind() {
            if (written > 0) State.jump(State.history().i - written)
            written = 0
            if (now() != first) apply(first)
        }

        private fun apply(id: String?) { if (films) State.applyFilm(id) else State.setPaper(id) }

        fun end() {
            if (written < 2) return
            val last = now()
            if (last == first) return rewind()
            // one step only where the straight way gives the same picture: a recipe or a paper on the way may have left its values
            if (!films || straight(last)?.same(UI.toEngine(State.frame)) == true) { rewind(); apply(last) }
        }

        private fun straight(entry: String?): EngineLook? {
            val own = Lenta.own(entry ?: return null)
            val f = if (own != null) UI.frameWithOwn(before, own) else UI.frameWithFilm(before, entry)
            return UI.toEngine(f)
        }

        private fun EngineLook.same(o: EngineLook) =
            film?.id == o.film?.id && paper?.id == o.paper?.id && strength == o.strength && params == o.params
    }
}
