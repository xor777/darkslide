package app.darkslide.stage

import android.os.SystemClock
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
import app.darkslide.feel.Feel
import app.darkslide.feel.Signal
import app.darkslide.films.Lenta
import app.darkslide.ruler.Grip
import app.darkslide.ruler.Ruler
import app.darkslide.shell.Back
import app.darkslide.shell.DragEvent
import app.darkslide.shell.Edge
import app.darkslide.shell.Page
import app.darkslide.shell.Panel
import app.darkslide.shell.Sheets
import app.darkslide.shell.main
import kotlin.math.abs

/**
 * One finger sideways on the photo turns the selected control (native only). The tape's controls go through the ruler's
 * grip, with all its rules; films and papers go by steps, as their strips move: to the left is the next one. In the full
 * view the small tape on the photo's top edge shows it ([SmallTape]).
 */
internal object Turn {
    /** Films and papers: dp of travel for one step. */
    const val STEP = 56f
    private const val TAPE_STAYS = 600L

    private var grip: Grip? = null
    private var steps: Steps? = null
    /** Steps are under way: Back takes them back (a grip has the ruler's own link). Compose state. */
    private var stepping by mutableStateOf(false)
    private var on = false
    /** Back or another frame has ended the grip while the finger still rests on the glass: the tape goes as after a lift. */
    private var lost = false

    // for the hint
    private var elsewhere = 0
    private var endedAt = -1_000L

    fun init() {
        Back.on(40, { stepping }) { Gestures.drop() }
        UI.on("value") { tell() }
        UI.on("hidden") { if (it == false) Stage.band(false) else tell() }  // a turn may begin while the rows are still leaving
        UI.on("drag") { if (!(it as DragEvent).on && grip != null) lose() }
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
        lost = false
        SmallTape.begin()
        State.hintDone("turn")                                   // found without being told
        tell()
        return true
    }

    /** [dx]: dp from where the turn began. */
    fun move(dx: Float) {
        grip?.move(dx)
        steps?.let { val met = it.move(dx); SmallTape.slide(it.way, met) }
    }

    fun end() {
        val from = SmallTape.place()
        letGo()?.end()
        steps?.end()
        SmallTape.seat(from)
        over()
        if (!Page.hidden && State.frame.film != UI.NONE) Edge.hint("choose")        // at «Оригинал» there is nothing to choose
    }

    /** What stood before returns. */
    fun cancel() {
        val from = SmallTape.place()
        letGo()?.cancel()
        steps?.rewind()
        SmallTape.seat(from)
        over()
    }

    /** The grip, to be ended here: what it tells then is not a loss. */
    private fun letGo(): Grip? = grip.also { grip = null }

    private fun lose() {
        grip = null
        lost = true
        main.postDelayed(quiet, TAPE_STAYS)
    }

    private fun over() {
        if (!on) return
        tell()
        on = false
        steps = null
        stepping = false
        endedAt = SystemClock.uptimeMillis()
        if (!lost) main.postDelayed(quiet, TAPE_STAYS)
    }

    // ---- The small tape of the full view

    private val quiet = Runnable { if ((!on || lost) && !SmallTape.roll) Stage.band(false) }

    private fun tell() {
        if (!on || lost || !Page.hidden) return
        main.removeCallbacks(quiet)
        SmallTape.of(State.frame.sel.control)
        Stage.band(true)
    }

    // ---- Films and papers

    /** The finger's way over a strip, counted in steps. */
    internal class Travel {
        private var at = 0f
        private var stopped = 0
        /** Since the last step, dp. */
        var way = 0f
            private set

        /** [dx]: dp from where it began. [step]: goes one entry (−1 or 1), says what was met there and whether it moved. Returns what the hand is told, if anything. */
        fun move(dx: Float, step: (Int) -> Pair<Signal, Boolean>): Signal? {
            var met: Signal? = null                              // several steps in one sample of a fast finger are one signal
            while (abs(dx - at) >= STEP) {
                val dir = if (dx > at) -1 else 1
                val (told, moved) = step(dir)
                if (told != Signal.WALL || stopped != dir) met = maxOf(met ?: told, told)
                stopped = if (told == Signal.WALL) dir else 0    // told once, however far the finger goes on
                if (!moved) { at = dx; break }
                at -= dir * STEP
            }
            if ((dx - at) * stopped < 0) at = dx                 // on against the end of the strip: the way back starts at once
            way = dx - at
            return met
        }
    }

    /** Every step is the strip's own; when the finger lifts they become one step of the history. */
    private class Steps(val films: Boolean) {
        private val mark = State.mark()
        private val before: Frame = UI.frameCopy(State.frame)
        private val first = now()
        private var taken = 0
        private val travel = Travel()
        /** The finger's way since the last step, dp. */
        val way get() = travel.way

        private fun now(): String? = if (films) State.applied() else State.paper()?.id

        /** What the hand was told, if anything. */
        fun move(dx: Float): Signal? {
            val met = travel.move(dx) { dir ->
                val was = now()
                val told = if (!films) Lenta.stepPaper(dir) else if (Lenta.stepFilm(dir)) Signal.TOOTH else Signal.WALL
                val moved = now() != was
                if (moved) taken++
                // «Оригинал» keeps no value: from it the way goes on as from where it began
                if (moved && films && was == UI.NONE && first != was) now().let { State.restore(mark); if (it != first) State.applyFilm(it) }
                told to moved
            }
            met?.let { Feel.play(it) }
            return met
        }

        /** The history too stands as it stood: nothing to redo that was not there before, and what was there still is. */
        fun rewind() {
            if (taken > 0) State.restore(mark)
            taken = 0
        }

        private fun apply(id: String?) { if (films) State.applyFilm(id) else State.setPaper(id) }

        fun end() {
            if (taken < 2) return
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
