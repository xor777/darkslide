package app.darkslide.shell

import android.os.Handler
import android.os.Looper
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role as SemRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.darkslide.core.UI
import app.darkslide.views.Kadry

internal val main = Handler(Looper.getMainLooper())

/** Fingers on the page (UI.pointers); bus event 'pointers' with the count. Counted before anyone below hears of them. */
object Pointers {
    var n = 0
        private set
    internal val pressing = ArrayList<() -> Unit>()

    internal fun set(count: Int) {
        if (count == n) return
        n = count
        if (n > 1) pressing.toList().forEach { it() }        // a second finger ends every press in progress
        UI.emit("pointers", n)
    }
}

/** «Проверка»: three counters; bus event 'check' with the Counts. */
object Check {
    data class Counts(val cancelled: Int = 0, val undone: Int = 0, val savetouch: Int = 0)
    var counts by mutableStateOf(Counts())
        private set

    /** kind: "cancelled", "undone" or "savetouch". A gesture of your own that is cancelled counts itself. */
    fun count(kind: String) {
        counts = when (kind) {
            "cancelled" -> counts.copy(cancelled = counts.cancelled + 1)
            "undone" -> counts.copy(undone = counts.undone + 1)
            "savetouch" -> counts.copy(savetouch = counts.savetouch + 1)
            else -> return
        }
        UI.emit("check", counts)
    }
}

/**
 * Back and Escape: the links are asked from the highest order down, the first that is open is closed and ends it.
 * Orders: 50 what is open on the sheet «Кадры», 40 a drag in progress, 30 the keypad, 20 «Проба», 15 a page over the first one of a view, 12 a view opened from «Ещё», 10 the open view, 5 the
 * interface that is away, 4 an enlarged photo, 3 a second face or «Сила», 0 the editor itself, whose way back is the sheet. While the sheet is on the
 * screen only its own links count: from there Back leaves the app. [isOpen] must read Compose state, so that the system
 * knows whether Back belongs to the app.
 */
object Back {
    private class Link(val order: Int, val isOpen: () -> Boolean, val close: () -> Unit)
    private val links = mutableStateListOf<Link>()
    private fun open() = links.firstOrNull { (it.order >= SHEET || !Kadry.on) && it.isOpen() }
    val any: Boolean get() = open() != null

    fun on(order: Int, isOpen: () -> Boolean, close: () -> Unit) {
        links.add(Link(order, isOpen, close))
        links.sortByDescending { it.order }
    }
    fun run(): Boolean = open()?.let { it.close(); true } ?: false
    private const val SHEET = 50
}

/**
 * One tap and hold detector for every button (UI.press of the mockup): a tap went down on the element, moved less than
 * 8 dp and came up with no other finger down. Use it with the modifier [press]:
 *     val p = rememberPress()
 *     Box(Modifier.press(p, label = …, hold = …, release = …) { tap }) { Txt(text, style, p.ink()) }
 */
class Press {
    /** The finger is on it. */
    var down by mutableStateOf(false)
        private set
    /** Where the finger is, px of the element. */
    var at: Offset = Offset.Zero
        private set

    internal class Options(
        val inert: Boolean, val holdMs: Long, val slop: Float, val solo: Boolean, val scroll: Boolean,
        val hold: (() -> Unit)?, val release: ((Boolean) -> Unit)?, val onDown: (() -> Unit)?, val tap: (() -> Unit)?,
    )
    internal lateinit var o: Options
    private var id: PointerId? = null
    private var from = Offset.Zero
    private var held = false
    private var pressed: Options? = null
    private val timer = Runnable {
        if (id != null) { held = true; pressed?.hold?.invoke() }
    }
    private val second: () -> Unit = { if (pressed?.solo == true) end(SECOND) }

    private fun begin(c: PointerInputChange) {
        at = c.position
        o.onDown?.invoke()
        if (id != null || o.inert) return
        if (o.solo && Pointers.n > 1) { Check.count("cancelled"); return }
        id = c.id
        from = c.position
        held = false
        pressed = o
        down = true
        Pointers.pressing.add(second)
        if (o.hold != null) main.postDelayed(timer, o.holdMs)
    }

    private fun end(how: Int) {
        if (id == null) return
        val was = held
        val p = pressed!!
        id = null
        held = false
        pressed = null
        down = false
        main.removeCallbacks(timer)
        Pointers.pressing.remove(second)
        if (was) p.release?.invoke(how != UP)
        else if (how == UP) p.tap?.invoke()
        else if (how != SCROLL) Check.count("cancelled")
    }

    internal suspend fun run(scope: PointerInputScope) = with(scope) {
        try {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent()
                    for (c in e.changes) {
                        if (c.changedToDownIgnoreConsumed()) {
                            if (c.isConsumed) continue
                            begin(c)
                            if (!o.scroll) c.consume()
                        } else if (c.id != id) {
                            continue
                        } else if (c.changedToUpIgnoreConsumed()) {
                            // a cancelled pointer arrives as a consumed "up"
                            end(if (!c.isConsumed) UP else if (o.scroll) SCROLL else CANCEL)
                            c.consume()
                        } else if (c.isConsumed) {
                            end(if (o.scroll) SCROLL else MOVED)         // the drawer took the finger
                        } else {
                            at = c.position
                            val s = o.slop * density
                            if ((c.position - from).getDistanceSquared() >= s * s) end(if (o.scroll) SCROLL else MOVED)
                        }
                    }
                }
            }
        } finally {
            end(if (o.scroll) SCROLL else CANCEL)            // the element left the screen under the finger
        }
    }

    private companion object {
        const val UP = 0
        const val CANCEL = 1
        const val MOVED = 2
        const val SECOND = 3
        const val SCROLL = 4
    }
}

@Composable
fun rememberPress(): Press = remember { Press() }

/**
 * Makes an element a button. [label] is its content description (null: its own text is read). [hold] is called after
 * [holdMs] without moving, then no tap follows and [release] ends it (true: cancelled). [inert]: drawn, not operable.
 * [scroll]: true inside a scroller, so that a scroll that takes the finger over is not counted as a cancelled gesture.
 */
fun Modifier.press(
    p: Press,
    label: String? = null,
    inert: Boolean = false,
    selected: Boolean? = null,
    holdMs: Long = 350,
    slop: Float = 8f,
    solo: Boolean = true,
    scroll: Boolean = false,
    hold: (() -> Unit)? = null,
    release: ((cancelled: Boolean) -> Unit)? = null,
    onDown: (() -> Unit)? = null,
    tap: (() -> Unit)?,
): Modifier {
    p.o = Press.Options(inert, holdMs, slop, solo, scroll, hold, release, onDown, tap)
    return this
        .hit()
        .semantics(mergeDescendants = true) {
            role = SemRole.Button
            if (label != null) contentDescription = label
            if (selected != null) this.selected = selected
            if (inert) disabled() else {
                if (tap != null) onClick { tap(); true }
                if (hold != null && release == null) onLongClick { hold(); true }
            }
        }
        .pointerInput(p) { p.run(this) }
}

/** The colour of a pressed text or icon: --ink at once, back in 120 ms. */
@Composable
fun Press.ink(rest: Color = T.ink2, inert: Boolean = false): State<Color> = animateColorAsState(
    if (inert) T.tick else if (down) T.ink else rest,
    if (down) snap() else tween(Ease.PRESS_BACK, easing = LinearEasing),
    label = "ink",
)

/** Outlined while «Проверка» is on: for hit boxes that are not made with [press]. */
fun Modifier.hit(): Modifier = drawWithContent {
    drawContent()
    if (Page.check) drawRect(T.safe, Offset(.5f, .5f), Size(size.width - 1f, size.height - 1f), style = Stroke(1.dp.toPx()))
}

/** Opaque for fingers: what lies under it does not hear of them. */
fun Modifier.solid(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent() }
}

/** A finger on this row puts the edge line back to the formula. */
fun Modifier.clearsEdge(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) if (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.changedToDownIgnoreConsumed() }) Edge.clear()
    }
}

/** At the root of the page: counts the fingers. */
internal fun Modifier.countPointers(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (e.changes.any { it.changedToDownIgnoreConsumed() }) Shell.touched()
            Pointers.set(e.changes.count { it.pressed })
        }
    }
}
