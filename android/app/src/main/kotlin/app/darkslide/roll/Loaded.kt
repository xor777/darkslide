package app.darkslide.roll

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.darkslide.core.EngineLook
import app.darkslide.core.Frame
import app.darkslide.core.FrameEvent
import app.darkslide.core.HistoryEvent
import app.darkslide.core.Json
import app.darkslide.core.Own
import app.darkslide.core.OwnEvent
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.formula
import app.darkslide.core.frameCopy
import app.darkslide.core.frameNormal
import app.darkslide.core.frameWithFilm
import app.darkslide.core.frameWithOwn
import app.darkslide.core.toEngine
import app.darkslide.films.Lenta
import app.darkslide.shell.Debug
import app.darkslide.shell.Shell

/**
 * The loaded recipe: the recipe (everything but light) last changed by hand, on a frame or on the sheet. An untouched frame is
 * shown through it everywhere. Looking at a frame never loads its recipe. Kept across the end of the process. Main thread.
 */
object Loaded {
    /** Changes whenever the loaded recipe does, and when pictures drawn at half size may be asked for again (Compose state): whoever shows it reads this. */
    var stamp by mutableIntStateOf(0)
        private set
    private var hand = Hand(State.frame)
    private val prefs get() = Shell.app.getSharedPreferences("roll", Context.MODE_PRIVATE)

    internal fun init() {
        val kept = runCatching { prefs.getString("loaded", null)?.let { UI.frameNormal(Json.parse(it)) } }.getOrNull()
        // the first launch: the demo frame in hand; after a version without the loaded recipe: the own photo that was open
        hand = Hand(kept ?: UI.frameNormal(State.storedOwn()?.get("frame")) ?: State.frame)
        hand.named(State.own())
        hand.arrived(State.frame, State.history().i, State.history().steps.size)
        if (kept == null) keep()
        UI.on<FrameEvent> { State.history().let { h -> hand.arrived(State.frame, h.i, h.steps.size) } }
        UI.on<HistoryEvent> { if (hand.stepped(State.frame, it.i, it.n, it.kind)) changed() }
        UI.on<OwnEvent> {
            hand.arrived(State.frame, State.history().i, State.history().steps.size)      // a name came or went: no step of the hand
            if (hand.named(State.own(), it.id.takeIf { _ -> it.kind != "deleted" })) changed()
        }
        // "loaded", "loaded step 1|-1"
        Debug.on("loaded") { a ->
            if (a.firstOrNull() == "step" && !step(a.getOrNull(1)?.toInt() ?: 1)) Log.i("darkslide", "loaded: the end of the strip")
            Log.i("darkslide", "loaded ${name()} | ${at() + 1} of ${strip().size} ${entry()} | stamp $stamp | ${Json.stringify(recipeOf(hand.frame))}")
        }
    }

    private fun keep() = prefs.edit().putString("loaded", Json.stringify(recipeOf(hand.frame))).apply()
    private fun changed() { keep(); again() }
    /** The pictures through it are to be asked for once more. */
    internal fun again() { changedAt = SystemClock.uptimeMillis(); stamp++ }
    /** When that was last so, uptime ms: for the measurements. */
    internal var changedAt = 0L
        private set

    private fun entry(): String = hand.frame.let { f -> f.ownId?.let { "own:$it" } ?: f.film }

    /** The entries of the film strip (a film id or "own:<n>"), and the place of the loaded one: -1 when it is none of them. */
    fun strip(): List<String> = Lenta.list
    fun at(): Int = strip().indexOf(entry())

    /** As the edge line writes a recipe: «PORTRA 400 › ENDURA». */
    fun name(): String = UI.formula(hand.frame).text.uppercase()

    /** By hand, from the sheet: the next (1) or the previous (-1) entry of the strip is loaded. False at an end: nothing changes. */
    fun step(dir: Int): Boolean {
        val next = strip().getOrNull(at() + dir)?.takeIf { at() >= 0 } ?: return false
        hand.load(if (next.startsWith("own:")) UI.frameWithOwn(hand.frame, Lenta.own(next)) else UI.frameWithFilm(hand.frame, next))
        changed()
        return true
    }

    /**
     * The model's frame of an untouched photo: the loaded recipe with neutral light, for State.reviveOwn(mapOf("frame" to it), source).
     * The place and the control in hand stay open, as from frame to frame ever.
     */
    fun fresh(): Map<String, Any?>? = hand.frame.toJson(withSel = false) + ("sel" to State.frame.sel.toJson())

    /** Whether [f] is what [fresh] would give. */
    internal fun fits(f: Frame) = recipeOf(f) == recipeOf(hand.frame) && f.light.toMap().values.all { it == 0.0 }

    /** The same for the engine. */
    internal fun look(): EngineLook = UI.toEngine(hand.frame)
}

/** Everything of a frame but its light and what is selected. */
internal fun recipeOf(f: Frame): Map<String, Any?> = f.toJson(withSel = false) - "light"

/** Follows the steps of the frame in hand and knows the recipe that was changed by hand last. No Android here. */
internal class Hand(first: Frame) {
    /** The loaded recipe as a frame with neutral light. Read only. */
    var frame: Frame = neutral(first)
        private set
    private var seen = recipeOf(first)
    private var i = 0
    private var n = 1

    /** Before a change by hand: the place in the history, the recipe of the frame and the loaded one. */
    private class Was(val i: Int, val seen: Map<String, Any?>, val loaded: Frame)
    private val trail = ArrayDeque<Was>()

    private fun neutral(f: Frame): Frame = UI.frameCopy(f).also { c -> for (k in c.light.toMap().keys) c.light[k] = 0.0 }

    fun load(f: Frame) { frame = neutral(f) }

    /** Another frame is in hand, or this one was given another name: nothing is loaded. */
    fun arrived(f: Frame, i: Int, n: Int) { seen = recipeOf(f); this.i = i; this.n = n; trail.clear() }

    /** A step was written, undone, redone or jumped to ([kind] of the event). True when the loaded recipe has changed: a step of the light changes none. */
    fun stepped(f: Frame, i: Int, n: Int, kind: String): Boolean {
        val now = recipeOf(f)
        val was = Was(this.i, seen, frame)
        // a sweep over the strip that was taken back: its steps are gone from the history, as if nothing had happened
        val undone = kind == "jump" && n != this.n
        this.i = i
        this.n = n
        if (now == seen) return false
        seen = now
        if (undone) {
            val at = trail.indexOfLast { it.i == i && it.seen == now }
            if (at >= 0) {
                frame = trail[at].loaded
                while (trail.size > at) trail.removeLast()
                return recipeOf(frame) != recipeOf(was.loaded)
            }
        }
        trail.addLast(was)
        if (trail.size > 100) trail.removeFirst()
        load(f)
        return recipeOf(frame) != recipeOf(was.loaded)
    }

    /** The own recipes are [own] now, [came] the number of one just saved or restored. The loaded one takes that name if it equals it, and loses the name of one that is gone. True when its name has changed. */
    fun named(own: List<Own>, came: Int? = null): Boolean {
        fun held(id: Int?) = own.firstOrNull { it.id == id }?.takeIf { recipeOf(UI.frameWithOwn(frame, it)) - "ownId" == recipeOf(frame) - "ownId" }?.id
        val was = frame.ownId
        val now = held(came) ?: held(was)
        if (now == was) return false
        frame = UI.frameCopy(frame).also { it.ownId = now }
        return true
    }
}
