package app.darkslide.roll

import android.content.Context
import android.util.Log
import app.darkslide.core.FilmLab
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
import app.darkslide.core.frameNew
import app.darkslide.core.frameNormal
import app.darkslide.core.frameWithOwn
import app.darkslide.shell.Debug
import app.darkslide.shell.Shell

/**
 * The loaded recipe: the recipe (everything but light) last changed by hand. It is put on no frame by itself: it stands on
 * the strip as «Прошлая» (films/Lenta.kt). Looking at a frame never loads its recipe, and «Оригинал» is none. Kept across
 * the end of the process. Main thread.
 */
object Loaded {
    private var hand = Hand(State.frame)
    /** The recipe as a frame with neutral light and a film. Read only. */
    val frame: Frame get() = hand.frame
    private val prefs get() = Shell.app.getSharedPreferences("roll", Context.MODE_PRIVATE)

    internal fun init() {
        val kept = runCatching { prefs.getString("loaded", null)?.let { UI.frameNormal(Json.parse(it)) } }.getOrNull()
        // the first launch: the demo frame in hand; after a version without the loaded recipe: the own photo that was open
        hand = Hand(listOf(kept, UI.frameNormal(State.storedOwn()?.get("frame")), State.frame).firstOrNull { it != null && it.film != UI.NONE } ?: UI.frameNew(FilmLab.films[0])!!)
        hand.named(State.own())
        hand.arrived(State.frame, State.history().i, State.history().steps.size)
        if (kept == null) keep()
        UI.on<FrameEvent> { State.history().let { h -> hand.arrived(State.frame, h.i, h.steps.size) } }
        UI.on<HistoryEvent> { if (hand.stepped(State.frame, it.i, it.n, it.kind)) keep() }
        UI.on<OwnEvent> {
            hand.arrived(State.frame, State.history().i, State.history().steps.size)      // a name came or went: no step of the hand
            if (hand.named(State.own(), it.id.takeIf { _ -> it.kind != "deleted" })) keep()
        }
        // "loaded"
        Debug.on("loaded") { Log.i("darkslide", "loaded ${UI.formula(hand.frame).text.uppercase()} | ${Json.stringify(recipeOf(hand.frame))}") }
    }

    private fun keep() = prefs.edit().putString("loaded", Json.stringify(recipeOf(hand.frame))).apply()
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

    /** Another frame is in hand, or this one was given another name: nothing is loaded. */
    fun arrived(f: Frame, i: Int, n: Int) { seen = recipeOf(f); this.i = i; this.n = n; trail.clear() }

    /** A step was written, undone, redone or jumped to ([kind] of the event). True when the loaded recipe has changed: a step of the light and one to «Оригинал» change none. */
    fun stepped(f: Frame, i: Int, n: Int, kind: String): Boolean {
        val now = recipeOf(f)
        val was = Was(this.i, seen, frame)
        // a sweep over the strip that was taken back: its steps are gone from the history, as if nothing had happened
        val undone = kind == "jump" && n != this.n
        this.i = i
        this.n = n
        if (undone) {
            val at = trail.indexOfLast { it.i == i && it.seen == now }
            if (at >= 0) {
                seen = now
                frame = trail[at].loaded
                while (trail.size > at) trail.removeLast()
                return recipeOf(frame) != recipeOf(was.loaded)
            }
        }
        if (now == seen) return false
        seen = now
        trail.addLast(was)
        if (trail.size > 100) trail.removeFirst()
        if (f.film == UI.NONE) return false
        frame = neutral(f)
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

/** A frame counts as developed when it has a film, or when it was saved. */
internal fun untouched(f: Frame, m: Mark?) = f.film == UI.NONE && (m == null || m.saved == 0)
