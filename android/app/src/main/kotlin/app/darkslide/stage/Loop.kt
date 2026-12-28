package app.darkslide.stage

import android.animation.ValueAnimator
import android.view.Choreographer
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import app.darkslide.shell.Ease

/**
 * The stage's own frame loop with its named tweens (js/stage.js, "The frame loop"). Nothing is posted while nothing
 * changes; every tween of a frame has moved before [draw] is called once.
 */
internal object Loop {
    private class Tween(val name: String, val t0: Long, val ms: Float, val ease: Easing, val step: (Float) -> Unit, val done: (() -> Unit)?)

    lateinit var draw: () -> Unit
    private val list = ArrayList<Tween>()
    private var posted = false
    private var dirty = false
    private var drawn = 0L
    /** Nothing is on its way to the screen. */
    val quiet get() = !posted && System.nanoTime() - drawn > 40_000_000
    private val callback = Choreographer.FrameCallback(::frame)

    /** The system's «remove animations». */
    val still get() = !ValueAnimator.areAnimatorsEnabled()

    /** One drawn frame soon. */
    fun request() { dirty = true; kick() }

    private fun kick() {
        if (posted) return
        posted = true
        Choreographer.getInstance().postFrameCallback(callback)
    }

    private fun frame(t: Long) {
        posted = false
        for (a in list.toList()) {
            if (a !in list) continue                         // stopped by an earlier one in this frame
            val k = ((t - a.t0) / 1e6f / a.ms).coerceIn(0f, 1f)
            a.step(a.ease.transform(k))
            dirty = true
            if (k >= 1f) { list.remove(a); a.done?.invoke() }
        }
        if (dirty) { dirty = false; drawn = System.nanoTime(); draw() }
        if (list.isNotEmpty()) kick()
    }

    fun runs(name: String) = list.any { it.name == name }

    fun stop(name: String) { list.removeAll { it.name == name } }

    /** Replaces a tween of the same name; over at once without a duration or with animations removed. */
    fun tween(name: String, ms: Float, ease: Easing, step: (Float) -> Unit, done: (() -> Unit)? = null) {
        stop(name)
        if (still || ms <= 0f) {
            step(1f)
            done?.invoke()
            request()
            return
        }
        list.add(Tween(name, System.nanoTime(), ms, ease, step, done))
        kick()
    }

    val STD: Easing = Ease.std
    /** The easing of «Проявление». */
    val DEVELOP: Easing = CubicBezierEasing(.5f, 0f, .15f, 1f)
}
