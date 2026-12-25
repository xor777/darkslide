package app.darkslide.stage

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.inspector.WindowInspector
import androidx.compose.ui.geometry.Offset
import app.darkslide.core.State
import app.darkslide.roll.Roll
import app.darkslide.shell.Debug
import app.darkslide.shell.Page
import app.darkslide.shell.Shell
import app.darkslide.shell.main
import java.io.File

/**
 * Tests without a hand: made-up touches go into the window as the system's own would (hit testing, the count of fingers
 * and the gesture code are the real ones), two fingers included. Positions are dp of the window.
 *     touch x0 y0 x1 y1 ms             one finger
 *     touch2 ax0 ay0 bx0 by0 ax1 ay1 bx1 by1 ms   two fingers, each on a straight line
 *     pinch x y from to [ms]           two fingers about a point, their distance going from .. to
 *     pan2 x y dx dy [ms]              two fingers 120 dp apart, moving together
 *     join x y dx dy ex ey [late]      one finger goes dx, dy; then a second comes 80 dp beside it and both go on, apart by
 *                                      ex, ey more each; with "late" the first has rested 200 ms before
 *     pull dx [ms] [y]                 two fingers pull the film by dx dp, stand still 100 ms, and lift
 *     pull hold dx [ms] [y] · pull go [dx] a pull that stays under the fingers, and its end after dx more
 *     throw dx [ms] [y]                the same without standing still
 *     close size [ms] · close hold size · pull go    two fingers close the whole photo to a share of its size
 *     pull time                        the log says how long the engine took after the lift
 *     tap x y · tap2 x y · hold x y ms
 *     proba [i] · zoom [x y] · fit · was · peek kind arg ms · stage
 *     tier 2|1.5|1 (the render scale of the next drags) · trace [off] (every drawn frame to the log)
 *     open name                        an own photo from the app's external files folder
 */
internal object StageDebug {
    fun init() {
        Debug.on("touch") { a -> val v = a.map(String::toFloat); one(v[0], v[1], v[2], v[3], v.getOrElse(4) { 300f }.toLong()) }
        Debug.on("touch2") { a -> val v = a.map(String::toFloat); two(v.take(4), v.subList(4, 8), v.getOrElse(8) { 400f }.toLong()) }
        Debug.on("pinch") { a ->
            val v = a.map(String::toFloat)
            fun at(gap: Float) = (gap / 2 * .8f to gap / 2 * .6f).let { (x, y) -> listOf(v[0] - x, v[1] - y, v[0] + x, v[1] + y) }
            two(at(v[2]), at(v[3]), v.getOrElse(4) { 400f }.toLong())
        }
        Debug.on("pan2") { a ->
            val v = a.map(String::toFloat)
            val from = listOf(v[0] - 60, v[1], v[0] + 60, v[1])
            two(from, from.mapIndexed { i, p -> p + if (i % 2 == 0) v[2] else v[3] }, v.getOrElse(4) { 400f }.toLong())
        }
        Debug.on("pull") { a ->
            when (a.firstOrNull()) {
                "time" -> Pull.timing = true
                "hold" -> film(a[1].toFloat(), a.getOrElse(2) { "400" }.toLong(), a.getOrElse(3) { "300" }.toFloat(), null)
                "go" -> going?.also { going = null }?.invoke(a.getOrElse(1) { "0" }.toFloat())
                else -> film(a[0].toFloat(), a.getOrElse(1) { "400" }.toLong(), a.getOrElse(2) { "300" }.toFloat(), 100)
            }
        }
        Debug.on("throw") { a -> film(a[0].toFloat(), a.getOrElse(1) { "100" }.toLong(), a.getOrElse(2) { "300" }.toFloat(), 0) }
        Debug.on("close") { a -> if (a[0] == "hold") close(a[1].toFloat(), 400, true) else close(a[0].toFloat(), a.getOrElse(1) { "400" }.toLong(), false) }
        Debug.on("join") { a -> val v = a.mapNotNull(String::toFloatOrNull); join(v[0], v[1], v[2], v[3], v[4], v[5], a.last() == "late") }
        Debug.on("tap") { a -> val v = a.map(String::toFloat); one(v[0], v[1], v[0], v[1], 40) }
        Debug.on("tap2") { a ->
            val v = a.map(String::toFloat)
            one(v[0], v[1], v[0], v[1], 40)
            main.postDelayed({ one(v[0] + 5, v[1] + 5, v[0] + 5, v[1] + 5, 40) }, 160)
        }
        Debug.on("hold") { a -> val v = a.map(String::toFloat); one(v[0], v[1], v[0], v[1], v[2].toLong()) }
        Debug.on("proba") { a -> if (a.isNotEmpty()) Proba.take(a[0].toInt()) else if (Proba.isOpen) Proba.close() else Proba.open() }
        Debug.on("zoom") { a -> Stage.zoomToggle(if (a.size < 2) null else Page.layout.density.let { Offset(a[0].toFloat() * it, a[1].toFloat() * it) }) }
        Debug.on("fit") { Stage.fit() }
        Debug.on("was") { Stage.was(700) }
        Debug.on("peek") { a -> if (Stage.hold(a[0], a.getOrElse(1) { "" })) main.postDelayed({ Stage.release() }, a.getOrElse(2) { "1500" }.toLong()) }
        Debug.on("open") { a -> Roll.take(listOf(Uri.fromFile(File(Shell.app.getExternalFilesDir(null), a[0])))) }
        Debug.on("tier") { a -> Stage.ownTier = a[0].toFloat() }
        Debug.on("trace") { a -> Stage.trace = a.firstOrNull() != "off" }
        Debug.on("stage") { Log.i("darkslide", "stage ${Stage.report()}") }
    }

    private fun one(x0: Float, y0: Float, x1: Float, y1: Float, ms: Long) = play(listOf(x0, y0), listOf(x1, y1), ms)
    private fun two(from: List<Float>, to: List<Float>, ms: Long) = play(from, to, ms)

    /** Ends a gesture that was left under the fingers. */
    private var going: ((Float) -> Unit)? = null

    /** Two fingers 80 dp apart pull by [dx] beyond the 12 dp in which that is decided. [wait]: before the lift, ms; null: it waits for «pull go». */
    private fun film(dx: Float, ms: Long, y: Float, wait: Long?) {
        val t0 = SystemClock.uptimeMillis()
        val x = if (dx < 0) 200f else 40f
        fun at(by: Float) = listOf(x + by, y, x + 80 + by, y + 40)
        val all = dx + if (dx < 0) -12 else 12
        fun lift(by: Float) {
            send(t0, MotionEvent.ACTION_POINTER_UP or SECOND, 2, at(by))
            send(t0, MotionEvent.ACTION_UP, 1, at(by))
            Log.i("darkslide", "touch done: ${Stage.report()}")
        }
        send(t0, MotionEvent.ACTION_DOWN, 1, at(0f))
        send(t0, MotionEvent.ACTION_POINTER_DOWN or SECOND, 2, at(0f))
        frames(ms, { k -> send(t0, MotionEvent.ACTION_MOVE, 2, at(all * k)) }) {
            if (wait == null) going = { more ->
                if (more == 0f) lift(all) else frames(150, { k -> send(t0, MotionEvent.ACTION_MOVE, 2, at(all + more * k)) }) { main.postDelayed({ lift(all + more) }, 100) }
            } else if (wait > 0) main.postDelayed({ lift(all) }, wait) else lift(all)
        }
    }

    /** Two fingers 200 dp apart close until the photo has [size] of its size. */
    private fun close(size: Float, ms: Long, hold: Boolean) {
        val t0 = SystemClock.uptimeMillis()
        fun at(gap: Float) = listOf(160 - gap * .3f, 260 - gap * .4f, 160 + gap * .3f, 260 + gap * .4f)
        val to = 188 * size
        fun lift() {
            send(t0, MotionEvent.ACTION_POINTER_UP or SECOND, 2, at(to))
            send(t0, MotionEvent.ACTION_UP, 1, at(to))
            Log.i("darkslide", "touch done: ${Stage.report()}")
        }
        send(t0, MotionEvent.ACTION_DOWN, 1, at(200f))
        send(t0, MotionEvent.ACTION_POINTER_DOWN or SECOND, 2, at(200f))
        var decided = false
        frames(ms, { k ->
            // the size counts from where the pinch was decided, at 12 dp
            val gap = if (!decided && 200 + (to - 200) * k <= 188) { decided = true; 188f } else 200 + (to - 200) * k
            send(t0, MotionEvent.ACTION_MOVE, 2, at(gap))
        }) { if (hold) going = { lift() } else lift() }
    }

    private const val SECOND = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT

    /** One touch event of [count] fingers into the window; [p]: x, y of each, dp. */
    private fun send(t0: Long, action: Int, count: Int, p: List<Float>) {
        val root = WindowInspector.getGlobalWindowViews().firstOrNull() ?: return
        val d = Page.layout.density
        val props = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(count) { i -> MotionEvent.PointerCoords().apply { x = p[2 * i] * d; y = p[2 * i + 1] * d; pressure = 1f; size = 1f } }
        val e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, count, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        root.dispatchTouchEvent(e)
        e.recycle()
    }

    /** Calls [step] once per frame with 0 .. 1 over [ms], then [done]. */
    private fun frames(ms: Long, step: (Float) -> Unit, done: () -> Unit) {
        val c = Choreographer.getInstance()
        val t0 = SystemClock.uptimeMillis()
        fun next() {
            val k = ((SystemClock.uptimeMillis() - t0).toFloat() / ms).coerceIn(0f, 1f)
            step(k)
            if (k < 1f) c.postFrameCallback { next() } else done()
        }
        c.postFrameCallback { next() }
    }

    /** One sample per frame, as a touch screen gives them. */
    private fun play(from: List<Float>, to: List<Float>, ms: Long) {
        val n = from.size / 2
        val t0 = SystemClock.uptimeMillis()
        send(t0, MotionEvent.ACTION_DOWN, 1, from)
        if (n == 2) send(t0, MotionEvent.ACTION_POINTER_DOWN or SECOND, 2, from)
        frames(ms, { k -> if (from != to) send(t0, MotionEvent.ACTION_MOVE, n, from.indices.map { from[it] + (to[it] - from[it]) * k }) }) {
            if (n == 2) send(t0, MotionEvent.ACTION_POINTER_UP or SECOND, 2, to)
            send(t0, MotionEvent.ACTION_UP, 1, to)
            Log.i("darkslide", "touch done: ${Stage.report()}")
        }
    }

    private fun join(x: Float, y: Float, dx: Float, dy: Float, ex: Float, ey: Float, late: Boolean) {
        val t0 = SystemClock.uptimeMillis()
        val x1 = x + dx
        val y1 = y + dy
        send(t0, MotionEvent.ACTION_DOWN, 1, listOf(x, y))
        frames(200, { k -> send(t0, MotionEvent.ACTION_MOVE, 1, listOf(x + dx * k, y + dy * k)) }) {
            Log.i("darkslide", "join one: ${State.frame.sel.control} ${State.cell(State.frame.sel.control)} choose ${Choose.isOpen} step ${State.history().i}")
            main.postDelayed({
                fun at(k: Float) = listOf(x1 - ex * k, y1 - ey * k, x1 + 80 + ex * k, y1 + ey * k)
                send(t0, MotionEvent.ACTION_POINTER_DOWN or SECOND, 2, at(0f))
                Log.i("darkslide", "join two: ${State.frame.sel.control} ${State.cell(State.frame.sel.control)} choose ${Choose.isOpen} step ${State.history().i}")
                frames(400, { k -> send(t0, MotionEvent.ACTION_MOVE, 2, at(k)) }) {
                    send(t0, MotionEvent.ACTION_POINTER_UP or SECOND, 2, at(1f))
                    send(t0, MotionEvent.ACTION_UP, 1, at(1f))
                    Log.i("darkslide", "touch done: ${Stage.report()}")
                }
            }, if (late) 200 else 0)
        }
    }
}
