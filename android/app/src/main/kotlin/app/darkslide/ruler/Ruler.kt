package app.darkslide.ruler

import android.animation.ValueAnimator
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.KeyEvent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import app.darkslide.core.Gear
import app.darkslide.core.RangeText
import app.darkslide.core.Scale
import app.darkslide.core.SettingEvent
import app.darkslide.core.State
import app.darkslide.core.Tick
import app.darkslide.core.UI
import app.darkslide.core.ValueEvent
import app.darkslide.core.control
import app.darkslide.core.scale
import app.darkslide.core.t
import app.darkslide.feel.Feel
import app.darkslide.feel.Signal
import app.darkslide.feel.Stops
import app.darkslide.feel.Track
import app.darkslide.feel.Weight
import app.darkslide.films.Lenta
import app.darkslide.shell.Back
import app.darkslide.shell.Check
import app.darkslide.shell.Debug
import app.darkslide.shell.DragEvent
import app.darkslide.shell.Edge
import app.darkslide.shell.Keys
import app.darkslide.shell.Layout
import app.darkslide.shell.Page
import app.darkslide.shell.Panel
import app.darkslide.shell.Perf
import app.darkslide.shell.Pointers
import app.darkslide.shell.Press
import app.darkslide.shell.SheetEvent
import app.darkslide.shell.main
import app.darkslide.shell.press
import app.darkslide.stage.Stage
import kotlin.math.abs
import kotlin.math.hypot

/** A drag of the tape held from elsewhere: see [Ruler.remote]. */
interface Grip {
    /** [dx]: the finger's whole travel in dp since the grip was taken, not since the last move. Positive: the value grows. */
    fun move(dx: Float)
    /** The finger lifted: a named scale glides to its stop, one step of the history if the value changed. */
    fun end()
    /** The start value returns, nothing is written. */
    fun cancel()
}

/** What the hand is told of a step: nothing (it was not on the glass), every step, or only the click-stops passed. */
enum class Felt { NOT, STEPS, STOPS }

/**
 * The instrument (js/ruler.js): a tape under a fixed red hairline sets every number. This file holds its
 * state, the drag, the glides, the steps and the keypad's rules; Tape.kt draws the band, KeypadView.kt the keypad.
 *
 * With d the default, u = p(v) − p(d) and F the half width of the flat spot, the unfolded coordinate is s = u + F·sgn(u).
 * The finger adds its travel divided by the gear to s, clamped to the ends (the way back starts at once). The tape is
 * drawn at the unrounded position, so it moves with the finger pixel for pixel and rests inside the flat spot; the
 * model gets the value on the grid. On release the tape seats on the committed value in 80 ms.
 *
 * A finger on the tape or on the number is one way to drag; [remote] hands the same drag to a finger elsewhere.
 *
 * Nothing here is Compose state but what a composable must follow: [redraw] for the drawing, [dragging], [typed].
 */
object Ruler {
    private const val DOUBLE_MS = 280L
    private const val DOUBLE_DP = 32f
    private val EASE_RESET = CubicBezierEasing(.2f, .7f, .2f, 1f)

    // ---- What the tape shows (read by Tape.kt while drawing)

    /** Raised for every new drawing of the tape. */
    internal var redraw by mutableIntStateOf(0)
        private set
    internal var id = ""
        private set
    internal var scale: Scale? = null
        private set
    /** Positions on the 640 px range: of the default, and of what stands under the hairline. */
    internal var pd = 0.0
        private set
    internal var pos = 0.0
        private set
    internal var coarse: List<Tick> = emptyList()
        private set
    internal var defLabel = ""
        private set
    /** The magnified drawing of the fine gear, 0…1. */
    internal var mag = 0f
        private set
    /** Uptime until which the hairline and the end tick flash. */
    internal var hairUntil = 0L
        private set
    internal var endUntil = 0L
        private set
    internal var endP = 0.0
        private set
    internal val needle get() = State.settings.ruler == "needle"

    private var magTo = 0f
    private var magAt = 0L
    private var looping = false

    private class Glide(val reset: Boolean, val felt: Boolean, val id: String, val from: Double, val to: Double, val t0: Long, val dur: Int)
    private var glide: Glide? = null

    private fun now() = SystemClock.uptimeMillis()
    private fun still() = !ValueAnimator.areAnimatorsEnabled()
    /** The tape is on screen: glides are worth their frames. */
    private val shown get() = Panel.mode == "tape" && !Page.hidden
    private fun selected() = State.frame.sel.control
    private fun invalidate() { redraw++ }
    private fun later(ms: Long) { main.postDelayed(::invalidate, ms) }

    // ---- «Засечка» and the ends: seen always, told to the hand (and by [Feel] to the ear) when it was on the glass

    private fun notch(felt: Boolean = true) {
        hairUntil = now() + 90
        later(100)
        if (felt) Feel.play(Signal.NOTCH)
        invalidate()
    }

    private fun stop(dir: Int, felt: Boolean = true) {
        val s = scale ?: return
        endP = s.p(if (dir < 0) s.min else s.max)
        endUntil = now() + 200
        later(210)
        if (felt) Feel.play(Signal.WALL)
        invalidate()
    }

    // ---- Frames: a glide, the crossfade of the gears

    private fun animate() {
        invalidate()
        if (looping) return
        looping = true
        Choreographer.getInstance().postFrameCallback(::frame)
    }

    private fun frame(@Suppress("UNUSED_PARAMETER") nanos: Long) {
        looping = false
        val t = now()
        glide?.let { step(it, t) }
        if (mag != magTo) {
            val d = (t - magAt) / 120f
            magAt = t
            mag = if (magTo > mag) minOf(magTo, mag + d) else maxOf(magTo, mag - d)
        }
        if (glide != null || mag != magTo) animate() else invalidate()
    }

    private fun step(g: Glide, t: Long) {
        val k = ((t - g.t0).toFloat() / g.dur).coerceIn(0f, 1f)
        if (!g.reset) {
            pos = g.from + (g.to - g.from) * (1 - (1 - k) * (1 - k) * (1 - k))
            if (k >= 1f) { glide = null; pos = g.to }
        } else if (k >= 1f) {
            endReset()
        } else {
            // the picture follows every frame; the model joins them into one step at the end
            pos = g.from + (g.to - g.from) * EASE_RESET.transform(k)
            scale?.let { State.set(g.id, it.round(it.v(pos), Gear.FINE), live = true) }
        }
    }

    /** The tape seats on a value: 80 ms. */
    private fun settle(to: Double) {
        if (still() || !shown || abs(to - pos) < .02) { glide = null; pos = to; invalidate(); return }
        glide = Glide(false, false, id, pos, to, now(), 80)
        animate()
    }

    private val resetting get() = glide?.reset == true

    private fun endReset() {
        val g = glide?.takeIf { it.reset } ?: return
        glide = null
        pos = pd
        State.reset(g.id)
        notch(g.felt)
    }

    private val fineOff = Runnable { setMag(0f) }
    private fun setMag(to: Float, instant: Boolean = false) {
        main.removeCallbacks(fineOff)
        magTo = to
        magAt = now()
        if (instant || still()) mag = to
        if (mag != magTo) animate() else invalidate()
    }
    /** The magnified tape stays 600 ms after the release. */
    private fun fineLater() { main.removeCallbacks(fineOff); main.postDelayed(fineOff, 600) }

    // ---- Following the model

    private fun aim(gliding: Boolean) {
        val now = selected()
        val s = UI.scale(now, State.film())
        val same = s != null && s === scale && now == id
        id = now
        scale = s
        if (s == null) { glide = null; coarse = emptyList(); invalidate(); return }
        if (!same) {
            pd = s.p(s.def)
            coarse = s.ticks(Gear.COARSE)
            defLabel = UI.fmt.cell(now, s.def, State.film()).uppercase()
            setMag(0f, instant = true)
        }
        val to = s.p(State.num(now))
        if (same && gliding) settle(to) else { glide = null; pos = to; invalidate() }
    }

    /** Something else changed the frame under the ruler: a gesture, a glide or the keypad has lost its ground. */
    private fun retarget() {
        dropTap()
        turn?.let { d ->                                           // the model has already ended it as a commit
            gesture?.state = DEAD
            turn = null
            if (d.fine) fineLater()
            drag(false, d.id)
        }
        if (resetting) glide = null
        closeKeypad()
        aim(true)
    }

    private fun onValue(e: ValueEvent) {
        val s = scale
        if (e.id != id || s == null || dragging || resetting) return
        settle(s.p(e.v))
    }

    // ---- The drag, whoever holds it: a finger on the tape or a [Grip]. One at a time.

    private class Drag(val id: String, val fine: Boolean, var s: Double, val lo: Double, val hi: Double, lines: List<Double>) {
        val f = if (fine) Flat.FINE else Flat.COARSE
        val gear = if (fine) 10.0 else 1.0
        /** What the hand meets, in dp of its own travel. */
        val track: Track = Feel.track(lines.map { it * gear }, f * gear, lo * gear, hi * gear, s * gear)
    }
    private var turn: Drag? = null
    /** Compose state: Back belongs to the drag while it is on. */
    internal var dragging by mutableStateOf(false)
        private set

    private fun drag(on: Boolean, id: String) {
        dragging = on
        UI.emit("drag", DragEvent(on, id))
    }

    private fun begin(fine: Boolean): Drag? {
        val s = scale
        if (s == null || turn != null) return null
        glide?.let { pos = it.to }          // still seating: from the value, not from where the tape is on its way to it
        glide = null
        val f = if (fine) Flat.FINE else Flat.COARSE
        fun at(p: Double) = Flat.unfold(p - pd, f)
        val lines = Stops.of(s, if (fine) Gear.FINE else Gear.COARSE, Feel.apart)
        val d = Drag(id, fine, at(pos), at(s.p(s.min)), at(s.p(s.max)), lines.map(::at))
        turn = d
        if (fine) setMag(1f) else setMag(0f, instant = true)
        drag(true, d.id)
        return d
    }

    /** The finger travelled [by] dp more; positive: towards the larger values. */
    private fun travel(d: Drag, by: Double) {
        val s = scale
        if (turn !== d || s == null || by == 0.0) return
        d.s = Flat.travel(d.s, by, d.gear, d.lo, d.hi)
        val u = Flat.fold(d.s, d.f)
        pos = pd + u
        val inFlat = u == 0.0
        val v = if (inFlat) s.def else s.v(pos).let { if (s.named && !d.fine) s.snap(it) else s.round(it, if (d.fine) Gear.FINE else Gear.COARSE) }
        State.set(d.id, v, live = true)
        when (d.track.move(d.s * d.gear, by, Feel.time)) {
            Signal.NOTCH -> notch()
            Signal.WALL -> stop(if (by < 0) -1 else 1)
            // the fine gear is a finer thread: always light
            Signal.TOOTH -> Feel.play(Signal.TOOTH, if (d.fine) Weight.LIGHT else Weight.PACE)
            else -> Unit
        }
        invalidate()
    }

    /** The release: one step if the value changed. Otherwise ([keep] false) the start value returns and nothing is written. */
    private fun finish(d: Drag, keep: Boolean) {
        if (turn !== d) return
        turn = null
        if (d.fine) fineLater()
        dragging = false                    // before the commit: its 'value' seats the tape
        if (keep) State.commit() else State.cancel()
        settleNow()
        UI.emit("drag", DragEvent(false, d.id))
    }

    /** A drag that ended where the model did not change tells nothing: the tape seats all the same. */
    private fun settleNow() { scale?.let { if (glide == null) settle(it.p(State.num(id))) } }

    /**
     * The drag of the tape for a finger that is somewhere else. Travel counts from this call. Null when the tape does not
     * rule the selection (the film strip, the paper tiles), while the keypad is open and while another drag or a finger on
     * the tape is on. Whoever takes it must end or cancel it. It dies by itself when the frame changes under it or Back
     * takes it; its calls do nothing then.
     */
    fun remote(fine: Boolean = false): Grip? {
        if (gesture != null || turn != null || typed != null || selected() == "film" || selected() == "paper") return null
        dropTap()
        if (resetting) endReset()
        val d = begin(fine) ?: return null
        return object : Grip {
            private var last = 0f
            override fun move(dx: Float) { travel(d, (dx - last).toDouble()); last = dx }
            override fun end() = finish(d, keep = true)
            override fun cancel() = finish(d, keep = false)
        }
    }

    // ---- The finger on the tape and on the number

    private const val ARMED = 0
    private const val DRAG = 1
    private const val DEAD = 2

    /** x, y are dp of the element. [tapReads]: a tap here counts as a tap on the number. */
    private class Gesture(val pointer: PointerId, val read: Boolean, val tapReads: Boolean, val x0: Float, val y0: Float, val second: Boolean) {
        var state = ARMED
        var multi = false
        var far = 0f
        var last = 0f           // where the travel was last counted
        var drag: Drag? = null
    }
    private var gesture: Gesture? = null

    private class Tap(val t: Long, val x: Float, val y: Float, val read: Boolean)
    private var lastTap: Tap? = null
    /** The last tap as the present press found it: any press drops it, only one on the ruler may still take it up. */
    private var carried: Tap? = null
    private val tapTimer = Runnable { keypad(true) }

    // A tap on the number waits only to see whether a second one follows. Any other press, or a view that opens, drops
    // it: the keypad must not open over what was pressed next.
    private fun dropTap() {
        main.removeCallbacks(tapTimer)
        lastTap = null
        carried = null
    }

    /** The gestures of the tape ([read] false: coarse) and of the number ([read] true: fine). [tapReads]: see [Gesture]. */
    internal fun Modifier.ruling(read: Boolean, tapReads: (Offset) -> Boolean = { read }): Modifier =
        pointerInput(read) { listen(read, tapReads) }

    private suspend fun PointerInputScope.listen(read: Boolean, tapReads: (Offset) -> Boolean) {
        var mine: Gesture? = null
        try {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent()
                    for (c in e.changes) {
                        if (c.changedToDownIgnoreConsumed()) {
                            if (!c.isConsumed) onDown(c, read, tapReads)?.let { mine = it }
                            continue
                        }
                        val g = mine ?: continue
                        if (c.id != g.pointer || gesture !== g) continue
                        val x = c.position.x / density
                        if (c.changedToUpIgnoreConsumed()) {
                            mine = null
                            // a cancelled pointer arrives as a consumed "up"
                            if (c.isConsumed) cancelGesture(keep = false) else onUp(g, x, c.position.y / density)
                        } else if (c.isConsumed) {
                            mine = null                               // the drawer took the finger
                            cancelGesture(keep = false)
                        } else onMove(g, x, c.position.y / density, e.keyboardModifiers.isShiftPressed)
                    }
                }
            }
        } finally {
            if (mine != null && gesture === mine) cancelGesture(keep = false)      // the element left the screen under the finger
        }
    }

    private fun PointerInputScope.onDown(c: PointerInputChange, read: Boolean, tapReads: (Offset) -> Boolean): Gesture? {
        val before = carried
        carried = null
        gesture?.let { it.multi = true; return null }              // a second pointer is ignored
        if (turn != null || typed != null || Pointers.n > 1 || selected() == "film" || selected() == "paper") return null
        if (resetting) endReset()
        val x = c.position.x / density
        val y = c.position.y / density
        val at = Offset(x, y)
        val reads = tapReads(at)
        val near = before != null && now() - before.t <= DOUBLE_MS && hypot(x - before.x, y - before.y) <= DOUBLE_DP
        return Gesture(c.id, read, reads, x, y, near).also { gesture = it }
    }

    private fun onMove(g: Gesture, x: Float, y: Float, shift: Boolean) {
        if (g.state == ARMED) {
            val dx = abs(x - g.x0)
            val dy = abs(y - g.y0)
            g.far = maxOf(g.far, hypot(dx, dy))
            // 6 dp sideways before 10 dp vertically, or the gesture is dropped
            if (dx >= 6 && dx / 6 >= dy / 10 && scale != null) beginDrag(g, x, g.read || shift)
            else if (dy >= 10 || dx >= 6) g.state = DEAD
        } else if (g.state == DRAG) moveDrag(g, x)
    }

    private fun beginDrag(g: Gesture, x: Float, fine: Boolean) {
        g.drag = begin(fine)
        g.state = if (g.drag == null) DEAD else DRAG
        g.last = x                          // travel counts from here: the tape does not jump by the threshold
    }

    private fun moveDrag(g: Gesture, x: Float) {
        val dx = (x - g.last).toDouble()
        g.last = x
        // the tape follows the finger, pulling left brings larger numbers; in the second drawing right is more
        g.drag?.let { travel(it, if (needle) dx else -dx) }
    }

    private fun onUp(g: Gesture, x: Float, y: Float) {
        gesture = null
        if (g.state == DRAG) {
            moveDrag(g, x)
            g.drag?.let { finish(it, keep = true) }
            return
        }
        if (g.state != ARMED || g.far >= 8 || g.multi) return
        // a tap: two of them reset; one on the number opens the keypad after the double-tap window; one on the tape does nothing
        if (g.second) { reset(); return }
        lastTap = Tap(now(), x, y, g.read)
        if (g.tapReads) main.postDelayed(tapTimer, DOUBLE_MS)
    }

    // The start value returns and nothing is written. keep: the finger is still down (Back), so the gesture stays dead until it lifts.
    private fun cancelGesture(keep: Boolean) {
        val g = gesture ?: return
        val was = g.state
        if (keep) g.state = DEAD else gesture = null
        if (was == DRAG) g.drag?.let { finish(it, keep = false) }
        if (was != DEAD) Check.count("cancelled")
    }

    private fun back() {
        if (gesture != null) { cancelGesture(keep = true); return }
        turn?.let { finish(it, keep = false); Check.count("cancelled") }
    }

    // ---- The keypad

    private class Pad(val id: String, val scale: Scale, val range: RangeText, val ungrab: () -> Unit)
    private var pad: Pad? = null
    /** The typed text while the keypad is open, else null. Compose state. */
    internal var typed by mutableStateOf<String?>(null)
        private set
    internal val range get() = pad?.range?.let { UI.t("kp.range", "min" to it.min, "max" to it.max) } ?: ""
    /** Whole-unit controls take no comma, one-sided ranges no sign. */
    internal val takesComma get() = pad.let { it != null && it.scale.fine < 1 }
    internal val takesSign get() = pad.let { it != null && it.scale.min < 0 }

    private fun showEntry(text: String) { typed = text; Panel.entry(text, range) }

    private fun openKeypad(): Boolean {
        if (pad != null) return true
        val id = selected()
        val s = UI.scale(id, State.film())
        if (s == null || UI.control(id, State.film())?.keypad != true || gesture != null || turn != null) return false
        if (Page.hidden) Stage.hide(false)                         // opened by a key: the interface returns
        if (resetting) endReset()
        dropTap()
        pad = Pad(id, s, UI.fmt.range(id, State.film()), Keys.grab(::onKey))
        Panel.keypad(true)
        showEntry("")
        return true
    }

    internal fun closeKeypad() {
        val p = pad ?: return
        pad = null
        typed = null
        p.ungrab()
        Panel.keypad(false)
    }

    internal fun type(key: String) {
        if (pad == null) return
        showEntry(Typing.type(typed ?: "", key, takesComma, takesSign))
    }

    /** «Готово»: clamps to the range (and says so), rounds to the fine step, writes one step. */
    internal fun done(felt: Boolean = true) {
        val p = pad ?: return
        val v = Typing.number(typed ?: "")
        closeKeypad()
        if (v == null) return
        val s = p.scale
        val was = State.num(p.id)
        val got = State.set(p.id, s.round(v, Gear.FINE), live = true)
        State.commit()
        if (v > s.max) Edge.note(UI.t("limit", "v" to p.range.max))
        else if (v < s.min) Edge.note(UI.t("limit", "v" to p.range.min))
        if (got == s.def && was != got) notch(felt)
        else if (v > s.max || v < s.min) stop(if (v < s.min) -1 else 1, felt)
    }

    // Everything the page would act on is taken and dropped, so that nothing changes under the typed number; Escape goes on to Back.
    private fun onKey(e: KeyEvent): Boolean {
        if (pad == null) return false
        val k = e.keyCode
        if (k == KeyEvent.KEYCODE_ESCAPE || k == KeyEvent.KEYCODE_TAB || k in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12) return false
        if (e.isCtrlPressed || e.isMetaPressed || e.isAltPressed) return k == KeyEvent.KEYCODE_Z || k == KeyEvent.KEYCODE_Y
        val ch = e.unicodeChar.toChar()
        when {
            ch in '0'..'9' -> type(ch.toString())
            ch == ',' || ch == '.' -> type(",")
            ch == '-' || ch == Typing.MINUS -> type("sign")
            k == KeyEvent.KEYCODE_DEL -> type("back")
            k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER -> if (e.repeatCount == 0) done(felt = false)
            else -> return !e.isSystem
        }
        return true
    }

    // ---- Public: what the rest of the app calls

    fun init() {
        aim(false)
        Back.on(40, { dragging }) { back() }
        Back.on(30, { typed != null }) { closeKeypad() }
        UI.on("select") { retarget() }
        UI.on("frame") { retarget() }
        UI.on("look") { retarget() }
        UI.on("history") { if (pad != null) closeKeypad() }
        UI.on<ValueEvent> { onValue(it) }
        UI.on("sheet") { if ((it as SheetEvent).name != null) { dropTap(); closeKeypad() } }
        UI.on("hidden") { dropTap() }
        UI.on("pointers") {
            // heard before any element below hears of the press
            if (it == 1) { val tap = lastTap; dropTap(); carried = tap }
            if (it as Int > 1) { gesture?.multi = true; dropTap() }
        }
        UI.on<SettingEvent> {
            if (it.key == "ruler") invalidate()
            if (it.key == "click") { if (State.settings.click) Click.ready() else Click.release() }
        }
        if (State.settings.click) Click.ready()
        // ruler remote [hold|cancel] [fine] <dx> …: a grip through these travels, then ended, left open or cancelled;
        //     while one is held: remote <dx> … · remote cancel <dx> … go on with it and end it, remote end ends it
        // ruler step <±1> [fine|major] · reset · keypad · key <digit , sign back> · done · perf (frame times of the last drags to the log)
        Debug.on("ruler") { a ->
            when (a.getOrNull(0)) {
                "step" -> step(a[1].toInt(), a.getOrNull(2) ?: "coarse")
                "reset" -> reset(felt = false)
                "keypad" -> keypad(true)
                "key" -> a.drop(1).forEach(::type)
                "done" -> done(felt = false)
                "remote" -> remoteCommand(a.drop(1))
                "perf" -> Log.i("darkslide", "ruler ${Perf.report()}")
            }
        }
    }

    private var held: Grip? = null
    private fun remoteCommand(a: List<String>) {
        val g = held ?: remote("fine" in a)
        held = null
        if (g == null) { Log.i("darkslide", "ruler remote refused"); return }
        val from = State.read(id).num
        val way = a.mapNotNull { it.toFloatOrNull() }.map { g.move(it); "$it: ${State.read(id).num}" }
        val how = if ("hold" in a) "held" else if ("cancel" in a) "cancelled" else "ended"
        when (how) { "held" -> held = g; "cancelled" -> g.cancel(); else -> g.end() }
        Log.i("darkslide", "ruler remote $id from $from | $way | $how ${State.read(id).num} raw ${State.num(id)} modified ${State.isModified(id)}" +
            " | drag $dragging | step ${State.history().i} of ${State.history().steps.size - 1}")
    }

    /**
     * gear: "coarse", "fine" or "major" (one major graduation). For the paper: the next tile; for the film: the next frame.
     * false: there is no way on, whether this step came to the end or was refused there. A default that is itself an end
     * is home first: only the step after it is refused.
     */
    fun step(dir: Int, gear: String = "coarse", felt: Felt = Felt.NOT): Boolean {
        val d = if (dir < 0) -1 else 1
        if (pad != null || dragging) return false
        dropTap()
        val id = selected()
        if (id == "paper") return Lenta.stepPaper(d).also { if (felt != Felt.NOT) Feel.play(it) } != Signal.WALL
        if (id == "film") return Lenta.stepFilm(d)
        val s = UI.scale(id, State.film()) ?: return false
        if (resetting) endReset()
        val v = State.num(id)
        val to = if (gear == "major") s.page(v, d) else s.step(v, d, gear)
        if (to == v) { stop(d, felt != Felt.NOT); return false }
        val got = State.set(id, to)
        if (got == s.def) { notch(felt != Felt.NOT); return true }
        if (got == s.min || got == s.max) { stop(d, felt != Felt.NOT); return false }
        if (felt == Felt.STEPS || felt == Felt.STOPS && Stops.passed(Stops.of(s, Gear.COARSE, Feel.apart), s.p(v), s.p(to))) Feel.play(Signal.TOOTH)
        return true
    }

    /** The selected control glides to its default in 260 ms; one step. For the paper the usual one returns. [felt]: by a finger. */
    fun reset(felt: Boolean = true) {
        val id = selected()
        closeKeypad()
        if (id == "film" || dragging || resetting) return
        val s = scale
        if (id != this.id || s == null) {
            val was = State.get(id)
            State.reset(id)
            if (felt && State.get(id) != was) Feel.play(Signal.NOTCH)
            return
        }
        if (still() || !shown || abs(pos - pd) < .5) {
            val moved = State.num(id) != s.def
            State.reset(id)
            if (moved) notch(felt)
            return
        }
        glide = Glide(true, felt, id, pos, pd, now(), 260)
        animate()
    }

    /**
     * A tap on the arrow ↺. It puts the control in hand back to what the film gives; where that one is there already
     * (the arrow stands while anything is changed), the line says what a hold does.
     */
    fun arrowTap() {
        val id = selected()
        if (id == "film" || !State.isModified(id)) { Edge.note(UI.t("hint.all")); return }
        reset()
        if (!Edge.hint("reset")) Edge.hint("all")
    }

    /** A hold on the arrow ↺: every correction goes in one step, and the line offers the way back. */
    fun arrowHold() {
        closeKeypad()
        if (dragging || State.resetAll() == null) return
        Feel.play(Signal.LATCH)
        Edge.message(UI.t("reset.all"), UI.t("act.undo")) { State.undo() }
    }

    /** Opens or closes the keypad; false when the control has none. */
    fun keypad(open: Boolean): Boolean = if (open) openKeypad() else { closeKeypad(); true }

    /** The gestures of the number: a fine drag, a tap for the keypad, a double tap for the default. [p] drives its pressed look. */
    fun readout(p: Press): Modifier = Modifier
        .press(p, slop = 1e4f, solo = false, scroll = true, tap = null)
        .semantics { onClick { keypad(true) } }
        .ruling(read = true)

    /** The band: its row is L.cap × L.band at most. [tiles] goes in the middle while Panel.mode is "tiles". */
    @Composable
    fun Band(L: Layout, tiles: @Composable () -> Unit) = BandRow(L, tiles)

    /** Shown while Panel.mode is "keypad", in place of the band, the cells and the rail. */
    @Composable
    fun Keypad(L: Layout) = KeypadBox(L)
}
