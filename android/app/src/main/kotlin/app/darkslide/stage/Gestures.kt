package app.darkslide.stage

import android.os.SystemClock
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.geometry.Offset
import app.darkslide.core.UI
import app.darkslide.shell.Check
import app.darkslide.shell.Edge
import app.darkslide.shell.Page
import app.darkslide.shell.Pointers
import app.darkslide.shell.Sheets
import app.darkslide.shell.main
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The gestures on the photo, rows 1 to 6 of spec 6.1 (js/stage.js), and one more of the app's own: on a photo at fit one
 * finger is the instrument, sideways it turns the selected control ([Turn]), up and down it chooses one ([Choose]).
 * Which of the two is decided once, after 10 dp of travel. Positions are px of the window.
 */
internal object Gestures {
    private const val TWICE = 280L
    private const val HOLD = 250L

    private class P(var x: Float, var y: Float)
    private sealed interface G
    private class Down(val x0: Float, val y0: Float, val t0: Long, val second: Boolean, val guard: Boolean) : G {
        var held = false
        /** Too far for a tap or a hold: one finger's drag on a photo at fit, not yet decided. */
        var moved = false
        /** Where the finger is, and where it was when the hold was last put off. */
        var x = x0
        var y = y0
        private var xr = x0
        private var yr = y0
        val timer: Runnable = Runnable { if (g === this) rest() }

        /** 250 ms are over: a hold, unless the finger is creeping, which is the slow beginning of a turn or a choice. */
        private fun rest() {
            if (Pull.behind) { moved = true; g = Dead; return }      // the engine has the frame before
            if (hypot(x - xr, y - yr) >= 3 * Page.layout.density && instrument(this)) {
                xr = x; yr = y
                main.postDelayed(timer, HOLD)
            } else { held = true; Stage.hold("was", felt = true) }
        }
    }
    private data object Pan : G
    private data object Pinch : G
    /** Two fingers on the whole photo, before it is known what they do. [gap], [x], [y]: where they came down. */
    private class Two(val gap: Float, val x: Float, val y: Float, val speed: Speed) : G
    /** They pull the film ([Pull]). [x0]: their middle where that was decided. */
    private class Pulling(val x0: Float, val speed: Speed) : G
    /** How fast the middle of two fingers goes: its way over the last 80 ms. Two samples are enough: a throw may have no more. */
    internal class Speed {
        private val list = ArrayDeque<Pair<Long, Float>>()
        fun at(t: Long, x: Float) {
            list.addLast(t to x)
            while (list.size > 2 && t - list.first().first > 80) list.removeFirst()
        }
        /** Px/s for fingers that go up at [t]; none if they had stood still before. */
        fun now(t: Long): Float {
            val (t1, x1) = list.lastOrNull() ?: return 0f
            val (t0, x0) = list.first()
            return if (t1 == t0 || t - t1 > 60) 0f else (x1 - x0) / (t1 - t0) * 1000
        }
    }
    /** [x0], [y0]: where the drag was decided; the travel counts from there, nothing jumps by the threshold. */
    private class Turning(val x0: Float) : G
    private class Choosing(val y0: Float) : G
    private data object Dead : G

    private val fingers = LinkedHashMap<Long, P>()
    private var g: G? = null
    /** Of the event at hand. */
    private var time = 0L
    /** The last tap, while it waits for a second one. */
    private var tap: Triple<Long, Float, Float>? = null
    private val tapActs = Runnable {
        tap = null
        when {
            Proba.isOpen -> Proba.shut()
            !Page.layout.wide && Sheets.name != null -> Sheets.close()
            else -> Stage.hide()
        }
    }
    /** The latest press on the page went down on the photo. */
    private var mine = false

    fun init() {
        // A tap on the photo waits only to see whether a second one follows it there: a press anywhere else drops it.
        // The fingers are counted before anyone hears of the press, so whose it was is known a moment later.
        var n = 0
        UI.on("pointers") {
            val more = it as Int > n
            n = it
            if (!more) return@on
            mine = false
            main.post { if (!mine) dropTap() }
        }
    }

    fun dropTap() {
        main.removeCallbacks(tapActs)
        tap = null
    }

    fun event(e: PointerEvent) {
        val moved = ArrayList<Triple<Long, Float, Float>>(2)
        for (c in e.changes) {
            val id = c.id.value
            if (c.changedToDownIgnoreConsumed()) {
                if (!c.isConsumed) down(id, c.position.x, c.position.y, c.uptimeMillis)
            } else if (c.changedToUpIgnoreConsumed()) {
                // a cancelled pointer arrives as a consumed "up"
                if (c.isConsumed) cancel(id) else up(id, c.position.x, c.position.y, c.uptimeMillis)
            } else if (c.pressed) {
                moved.add(Triple(id, c.position.x, c.position.y))
            }
            c.consume()
        }
        time = e.changes.maxOfOrNull { it.uptimeMillis } ?: 0
        if (moved.isNotEmpty()) move(moved)
    }

    /**
     * Two fingers, dp since they came down: their middle went [mx], [my], their distance changed by [gap]. True: they pull
     * the film; false: anything else is a pinch, up and down too; null: too early to say.
     */
    internal fun told(mx: Float, my: Float, gap: Float): Boolean? {
        val way = hypot(mx, my)
        if (way < 12 && abs(gap) < 12) return null
        return way > abs(gap) && abs(mx) > abs(my)
    }

    private fun down(id: Long, x: Float, y: Float, t: Long) {
        mine = true
        if (fingers.size >= 2 || id in fingers) return
        // a finger that rests elsewhere on the page (a tape drag): the photo ignores this one
        if (fingers.isEmpty() && Pointers.n > 1) { Check.count("cancelled"); return }
        fingers[id] = P(x, y)
        Loop.stop("zoom")
        if (fingers.size == 2) {
            // a second finger ends a hold, takes a turn or a choice back, drops the tap and starts a pinch
            endOwn(false)
            (g as? Down)?.let {
                main.removeCallbacks(it.timer)
                if (it.held) endHold()
            }
            dropTap()
            Stage.pinchStart()
            // on an enlarged photo, or with something open over it, two fingers do what they always did
            g = if (!Stage.zoomed && Turn.may() && Stage.engine.hasSource()) {
                Pull.touch()
                val (a, b) = fingers.values.toList()
                val x0 = (a.x + b.x) / 2
                Two(hypot(a.x - b.x, a.y - b.y), x0, (a.y + b.y) / 2, Speed().also { it.at(t, x0) })
            } else Pinch
            return
        }
        val d = Page.layout.density
        val second = tap?.let { (t1, x1, y1) -> t - t1 <= TWICE && hypot(x - x1, y - y1) <= 32 * d } ?: false
        if (second) main.removeCallbacks(tapActs)              // the first tap will not act: nothing fades
        val press = Down(x, y, t, second, guard = Page.layout.back.let { x >= it.left * d && x <= Stage.cw - it.right * d })
        g = press
        main.postDelayed(press.timer, HOLD)
    }

    private fun move(list: List<Triple<Long, Float, Float>>) {
        val now = g ?: return
        val d = Page.layout.density
        if (now is Two || now is Pulling) {
            if (fingers.size < 2) return
            for ((id, x, y) in list) fingers[id]?.let { it.x = x; it.y = y }
            val (a, b) = fingers.values.toList()
            val x = (a.x + b.x) / 2
            (if (now is Two) now.speed else (now as Pulling).speed).at(time, x)
            if (now is Two) {
                val mx = (x - now.x) / d
                val my = ((a.y + b.y) / 2 - now.y) / d
                g = when (told(mx, my, (hypot(a.x - b.x, a.y - b.y) - now.gap) / d)) {
                    null -> return
                    true -> { Pull.begin(x - now.x); Pulling(x, now.speed) }
                    false -> { Pull.pinch(now.gap / hypot(a.x - b.x, a.y - b.y).coerceAtLeast(1f)); Pinch }        // from here on: nothing jumps by the threshold
                }
                return
            }
            now as Pulling
            Pull.move(x - now.x0)
            return
        }
        if (now === Pinch) {
            val (a, b) = fingers.values.toList().also { if (it.size < 2) return }
            val d0 = hypot(a.x - b.x, a.y - b.y)
            val mx = (a.x + b.x) / 2
            val my = (a.y + b.y) / 2
            for ((id, x, y) in list) fingers[id]?.let { it.x = x; it.y = y }
            val d1 = hypot(a.x - b.x, a.y - b.y)
            val nx = (a.x + b.x) / 2
            val ny = (a.y + b.y) / 2
            Stage.pinchBy(mx, my, nx, ny, if (d0 > d && d1 > d) d1 / d0 else 1f)
            return
        }
        for ((id, x, y) in list) {
            val p = fingers[id] ?: continue
            when (val s = g) {
                is Down -> {
                    s.x = x; s.y = y
                    val far = hypot(x - s.x0, y - s.y0) / d
                    val canPan = Stage.zoomed && s.guard
                    // an engaged hold on a photo at fit ignores travel, like every hold of the page
                    if (s.held && !canPan) continue
                    if (!canPan && (s.moved || far >= 8)) {
                        if (!s.moved) {
                            main.removeCallbacks(s.timer)
                            s.moved = true
                            if (!instrument(s)) { Check.count("cancelled"); g = Dead }
                        }
                        if (g === s && far >= 10) decide(s, x, y)
                        p.x = x; p.y = y
                    } else if (far >= 6 && canPan && !s.held || far >= 8) {
                        main.removeCallbacks(s.timer)
                        // on an enlarged photo 8 dp of travel ends the hold and the gesture goes on as a pan
                        if (s.held) endHold()
                        g = Pan
                        p.x = x; p.y = y                         // the pan starts here: nothing jumps by the threshold
                    }
                }
                Pan -> {
                    if (x != p.x || y != p.y) Stage.panBy(x - p.x, y - p.y)
                    p.x = x; p.y = y
                }
                else -> {
                    p.x = x; p.y = y
                    if (s is Turning) Turn.move((x - s.x0) / d) else if (s is Choosing) Choose.move((y - s.y0) / d)
                }
            }
        }
    }

    /**
     * May this press become a turn or a choice: the photo is at fit, nothing is open, and it began in the free rectangle,
     * beside a photo that does not fill it too, clear of the strips where the system takes swipes.
     */
    private fun instrument(s: Down): Boolean {
        val L = Page.layout
        val clear = s.guard && s.y0 >= L.inset.top * L.density && s.y0 <= Stage.ch - L.inset.bottom * L.density
        val f = Stage.free
        val free = s.x0 >= f.left * L.density && s.x0 <= Stage.cw - f.right * L.density && s.y0 >= f.top * L.density && s.y0 <= Stage.ch - f.bottom * L.density
        return clear && free && !Pull.behind && !Stage.zoomed && Turn.may() && Stage.engine.hasSource()
    }

    private fun decide(s: Down, x: Float, y: Float) {
        dropTap()
        g = if (abs(x - s.x0) >= abs(y - s.y0)) { if (Turn.begin()) Turning(x) else Dead } else if (Choose.begin()) Choosing(y) else Dead
    }

    /** The end of a turn or a choice in progress; without [keep] what stood before returns. False when there was none. */
    private fun endOwn(keep: Boolean): Boolean {
        when (g) {
            is Turning -> if (keep) Turn.end() else Turn.cancel()
            is Choosing -> if (keep) Choose.end() else Choose.cancel()
            is Pulling -> Pull.cancel()                           // the lift of the fingers is told in up()
            else -> return false
        }
        if (!keep) Check.count("cancelled")
        return true
    }

    /** Back, or a page that changed under the finger: a turn by steps or a choice is taken back, the finger does nothing more. */
    fun drop() { if (endOwn(false)) g = Dead }

    private fun up(id: Long, x: Float, y: Float, t: Long) {
        if (fingers.remove(id) == null) return
        val was = g
        val d = Page.layout.density
        if (was is Pulling) {
            Pull.end(was.speed.now(t))
            g = if (fingers.isEmpty()) null else Dead
            return
        }
        if (was is Turning) Turn.move((x - was.x0) / d) else if (was is Choosing) Choose.move((y - was.y0) / d)
        endOwn(true)
        // after a pinch the finger that stays pans on
        g = if (fingers.isEmpty()) null else if (Stage.zoomed) Pan else Dead
        if (was === Pinch || was is Two) { val shrunk = Pull.shrunk; Pull.closed(); Stage.pinched(shrunk) }
        if (was !is Down) return
        main.removeCallbacks(was.timer)
        if (was.held) return endHold()                           // the release of a hold does nothing else
        if (was.moved) return Check.count("cancelled")
        if (t - was.t0 >= HOLD) return
        if (was.second) {
            tap = null
            Stage.zoomToggle(Offset(x, y))
        } else {
            // acts 280 ms later, unless a second tap has begun: a double tap never flashes the interface
            tap = Triple(t, x, y)
            main.removeCallbacks(tapActs)
            main.postDelayed(tapActs, maxOf(0, TWICE - (SystemClock.uptimeMillis() - t)))
        }
    }

    private fun cancel(id: Long) {
        if (fingers.remove(id) == null) return
        val was = g
        val own = endOwn(false)
        if (was === Pinch || was is Two) Pull.closed(cancelled = true)
        g = if (fingers.isEmpty()) null else Dead
        if (was is Down) {
            main.removeCallbacks(was.timer)
            if (was.held) Stage.release()
        }
        if (!own) Check.count("cancelled")
    }

    /** The photo left the screen under the fingers. */
    fun gone() { for (id in fingers.keys.toList()) cancel(id) }

    private fun endHold() {
        Stage.release()
        Edge.hint("cell")                                        // after the user's own first hold; once ever
    }
}
