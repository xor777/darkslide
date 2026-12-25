package app.darkslide.shell

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.feel.Feel
import app.darkslide.feel.Signal
import app.darkslide.stage.Loop
import app.darkslide.stage.Proba
import app.darkslide.stage.Stage
import app.darkslide.views.Kadry
import kotlin.math.abs

/**
 * The drawer: the interface has two rests, shown and away, and one measure between them, [away]. The rows stand lower
 * (higher, when wide: further right) by their size times it, the stage puts the photo between its two places, the dot is
 * as visible as it says. A tap runs it from rest to rest; a finger that drags the panel, or the dot, holds it.
 */
object Drawer {
    /** 0: the interface is shown, 1: it is away. Compose state; bus event 'away' (Float) on every change. */
    var away by mutableFloatStateOf(0f)
        private set
    /** The rest it is at or goes to is "away". Compose state. [Page.hidden] says that it has arrived there. */
    var out by mutableStateOf(false)
        private set
    /** A finger holds it. Compose state. */
    var held by mutableStateOf(false)
        private set
    private var pinned = false                           // by the debug command

    /** Before the modules: the interface may have been away when the process ended. */
    internal fun boot() {
        out = State.ui.hidden
        away = if (out) 1f else 0f
        Back.on(40, { held }) { drop(); go(out) }
        UI.on("layout") { if (held) { drop(); go(away >= .5f) } }           // the way has another length now
        // drawer <0..1> holds it there · drawer end lets it go to the nearer rest · drawer: one line to the log
        Debug.on("drawer") { a ->
            when (a.firstOrNull()) {
                null -> Log.i("darkslide", "drawer away $away out $out held $held hidden ${Page.hidden}")
                "end" -> { pinned = false; go(away >= .5f) }
                else -> { Loop.stop(NAME); pinned = true; move(a[0].toFloat()) }
            }
        }
    }

    private fun move(to: Float) {
        val k = to.coerceIn(0f, 1f)
        if (k != away) {
            away = k
            Snapshot.sendApplyNotifications()             // the rows are drawn in the frame in which the photo moves
            UI.emit("away", k)
        }
        // «hidden» is a rest: a finger that has come to the end of the way still holds the panel
        val gone = k == 1f && (Page.hidden || !held && !pinned)
        if (gone != Page.hidden) { State.ui.hidden = gone; UI.emit("hidden", gone) }
    }

    /**
     * To a rest: the whole way in the time the photo's padding takes, a part of it in its share. [latch]: the hand that let
     * it go feels it come to rest there.
     */
    fun go(on: Boolean, latch: Boolean = false) {
        drop()
        pinned = false
        val back = out && !on
        out = on
        val from = away
        val to = if (on) 1f else 0f
        Loop.tween(NAME, if (from == to) 0f else maxOf(MIN_MS, Ease.PAD * abs(to - from)), Loop.STD, { k -> move(from + (to - from) * k) }) {
            move(to)
            if (latch) Feel.play(Signal.LATCH)
            if (back && taps >= 2 && Edge.hint("drawer")) taps = 0
        }
    }

    private var taps = 0
    /** The interface goes away by a tap: whoever does that twice may like to hear of the drag. */
    internal fun tapped() { taps++ }

    // ---- The finger. Heard at the root of the page before anything below it; positions are px of the window.

    private const val NAME = "drawer"
    private const val MIN_MS = 120f
    private const val ALONG = 10f
    private const val ACROSS = 8f
    /** The speed, dp/s, that decides alone, and the share of the way that is enough without it. */
    private const val FLING = 150f
    private const val ENOUGH = .12f
    private const val HANDLE_LONG = 80f
    private const val HANDLE_DEEP = 28f

    private class Finger(val id: PointerId, val at: Offset, val handle: Boolean) {
        val speed = VelocityTracker()
        var taken = false
        var over = false                                  // not ours, or no longer
        var from = 0f                                     // [away] when it took the drawer
        var rest = false                                  // the rest it left, or was leaving: "away"
        var zero = 0f                                     // the travel counted as none, px
    }
    private var finger: Finger? = null

    private fun drop() {
        finger?.over = true
        held = false
    }

    /** Something is open over the rows or in their place. */
    private val blocked get() = Kadry.on || Panel.mode == "keypad" || Proba.isOpen || Sheets.name != null || !Page.layout.wide && Sheets.shown != null

    /** How far the panel goes, dp. */
    private fun way(L: Layout) = if (L.wide) L.col + L.inset.right else L.panel + L.inset.bottom

    /** The middle of the dot, dp of the window. */
    internal fun dot(L: Layout): Offset {
        val w = L.W + L.inset.left + L.inset.right
        val h = L.H + L.inset.top + L.inset.bottom
        return if (L.wide) Offset(w - L.inset.right - 20f, h / 2) else Offset(w / 2, h - L.inset.bottom - 23f)
    }

    /** Is the point, dp of the window, on the dot's handle? Never in the strip where the system takes swipes. */
    internal fun onHandle(L: Layout, x: Float, y: Float): Boolean {
        val d = dot(L)
        val dx = abs(x - d.x)
        val dy = abs(y - d.y)
        return if (L.wide) dy <= HANDLE_LONG && dx <= HANDLE_DEEP else dx <= HANDLE_LONG && dy <= HANDLE_DEEP && y < floor(L)
    }
    private fun floor(L: Layout) = L.H + L.inset.top + L.inset.bottom - maxOf(L.inset.bottom, L.zone)

    /**
     * Is the point on the panel, dp of the window, as it stands at [away]? In the column not on the rows that are dragged
     * sideways themselves: the readout, the tape and the tiles, the strip.
     */
    internal fun onPanel(L: Layout, x: Float, y: Float, away: Float, strip: Boolean): Boolean {
        if (!L.wide) return y >= L.H + L.inset.top + L.inset.bottom - way(L) * (1 - away) && y < floor(L)
        if (x < L.W + L.inset.left + L.inset.right - way(L) * (1 - away)) return false
        val rail = L.inset.top + L.H - L.keys - L.rail
        return y !in rail - L.cells - L.band - L.win..(if (strip) rail else rail - L.cells)
    }

    private fun down(c: PointerInputChange) {
        val f = finger
        if (f != null) { if (!f.taken) f.over = true; return }           // a second finger: no drag of ours begins
        val L = Page.layout
        val x = c.position.x / L.density
        val y = c.position.y / L.density
        val moving = away > 0f && away < 1f
        val handle = away == 1f && onHandle(L, x, y)
        val panel = away < 1f && onPanel(L, x, y, away, Panel.mode == "strip")
        // the photo does not hear of a finger on the dot, nor a button of one that comes while the rows move
        if (handle || moving && (panel || !L.wide && y < (L.top + L.inset.top) * (1 - away))) c.consume()
        if (!handle && !panel || Pointers.n > 1 || blocked) return
        finger = Finger(c.id, c.position, handle).also { it.speed.addPointerInputChange(c) }
    }

    private fun drag(f: Finger, c: PointerInputChange) {
        val L = Page.layout
        val d = c.position - f.at
        val along = if (L.wide) d.x else d.y                             // positive: away
        if (!f.taken) {
            if (f.over || app.darkslide.stage.Stage.holding != null && !f.handle) { f.over = true; return }
            val a = abs(along) / L.density / ALONG
            val b = abs(if (L.wide) d.y else d.x) / L.density / ACROSS
            if (a < 1f && b < 1f) return
            val right = if (away == 0f) along > 0 else if (away == 1f) along < 0 else true
            if (a <= b || !right || blocked) { f.over = true; return }
            Loop.stop(NAME)
            f.taken = true
            f.from = away
            f.rest = if (away == 0f) false else if (away == 1f) true else !out
            f.zero = if (along > 0) ALONG * L.density else -ALONG * L.density       // nothing jumps by the threshold
            pinned = false
            held = true
            State.hintDone("drawer")                                    // who drags it need not be told
        }
        // what the finger went down on hears of a consumed move: it lets go
        c.consume()
        if (!f.over) move(f.from + (along - f.zero) / (way(L) * L.density))
    }

    private fun up(f: Finger, c: PointerInputChange) {
        finger = null
        val cancelled = c.isConsumed
        if (f.taken) c.consume()
        if (f.over) return
        if (!f.taken) {
            if (f.handle && !cancelled) app.darkslide.stage.Stage.hide(false)
            return
        }
        held = false
        if (cancelled || blocked) { go(out && !blocked); return }
        val L = Page.layout
        val v = f.speed.calculateVelocity().let { if (L.wide) it.x else it.y } / L.density
        val on = lands(f.rest, away, v)
        go(on, latch = on != f.rest)                                    // back where it came from is no landing
    }

    /**
     * Is "away" the rest it goes to when the finger lets go at [at] with [v] dp/s (positive: away)? A short pull is enough,
     * as long as the finger was not taking it back. [rest]: where it came from.
     */
    internal fun lands(rest: Boolean, at: Float, v: Float): Boolean {
        val on = if (rest) -v else v
        val gone = if (rest) 1 - at else at
        return if (on > FLING || gone >= ENOUGH && on >= -FLING) !rest else rest
    }

    internal fun event(e: PointerEvent) {
        for (c in e.changes) {
            if (c.changedToDownIgnoreConsumed()) { down(c); continue }
            val f = finger ?: continue
            if (c.id != f.id) continue
            f.speed.addPointerInputChange(c)
            if (c.changedToUpIgnoreConsumed()) up(f, c) else drag(f, c)
        }
    }
}

/** At the root of the page: the finger that drags the drawer. */
internal fun Modifier.drawer(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope { while (true) Drawer.event(awaitPointerEvent(PointerEventPass.Initial)) }
}
