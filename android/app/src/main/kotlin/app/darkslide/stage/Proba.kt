package app.darkslide.stage

import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.frameWith
import app.darkslide.core.probaSteps
import app.darkslide.core.t
import app.darkslide.core.toEngine
import app.darkslide.film.ViewPart
import app.darkslide.shell.Back
import app.darkslide.shell.BusyEvent
import app.darkslide.shell.Dot
import app.darkslide.shell.Layout
import app.darkslide.shell.Page
import app.darkslide.shell.Pointers
import app.darkslide.shell.Shell
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.main
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.toParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import app.darkslide.film.Proba as Places

/**
 * The test strip «Проба» (js/proba.js): five values of the selected control side by side on the photo itself,
 * each band its own part of the frame; for «Виньетка» five small whole prints. The engine draws the pieces aside
 * (renderView), so neither the screen nor its settings are touched, and a compare still in force cannot get in.
 */
object Proba {
    private const val FADE = 120
    private const val STAGGER = 24
    private const val CAP = 24f
    private const val TWICE = 300L

    /** [box]: px of the window; [left], [width]: the tile of the caption, px. */
    internal class Part(val v: Double, val box: Rect, val picture: ImageBitmap, val left: Float, val width: Float, val text: String, val now: Boolean)
    /** [field]: painted under the prints. */
    internal class Strip(val id: String, val parts: List<Part>, val prints: Boolean, val field: RectF)

    /** Compose state. */
    var isOpen by mutableStateOf(false)
        private set
    /** On screen; stays for the fade after closing. */
    internal var strip by mutableStateOf<Strip?>(null)
        private set
    /** From the tap to the pictures, for the latest opening. */
    var ms = 0L
        private set
    private var job: Job? = null
    private var mine = false
    /** The press that is on closed the strip: if it is the button «Проба», its tap must not open it again. */
    private var swallow = false
    /** The press that is on began within [TWICE] of the opening: the second of two quick taps on «Проба» does nothing. */
    private var hasty = false
    private var openedAt = 0L
    /** «Формат»: the photo is on its way to the scale the strip is shown at. */
    private var coming = false

    fun init() {
        Back.on(20, { isOpen }) { shut() }
        // whatever changes the picture or its place makes the copies untrue
        for (type in listOf("frame", "look", "value", "select", "history", "layout", "sheet", "hidden", "engine")) UI.on(type) { shut() }
        UI.on("view") { if (!coming) shut() }
        // any press elsewhere closes it unchanged; whose the press was is known a moment later (see Gestures)
        var n = 0
        UI.on("pointers") {
            val more = it as Int > n
            n = it
            if (more) {
                mine = false
                hasty = isOpen && SystemClock.uptimeMillis() - openedAt < TWICE
                main.post { if (isOpen && !mine && !hasty) { shut(); swallow = true } }
            } else if (n == 0) main.post { swallow = false; hasty = false }
        }
    }

    /** False when the selected control has no test strip, a finger is down or there is no picture. */
    fun open(): Boolean {
        if (isOpen) return true
        val engine = Stage.engine
        if (swallow || Pointers.n > 0 || engine.isLost() || !engine.hasSource()) return false
        val id = State.frame.sel.control
        val film = State.film()
        val frame = State.frame
        val now = State.get(id) as? Double ?: return false
        val values = UI.probaSteps(id, now, film) ?: return false
        val t0 = SystemClock.uptimeMillis()
        // a hold or «Проявление» may have view-only values in the engine, the interface may still be on its way back:
        // the photo stands where it will stay before it is measured
        val close = id == Stage.FORMAT
        if (close) Stage.probe(true)
        Stage.settle()
        Stage.pad()

        val d = Page.layout.density
        val f = Stage.free
        val free = RectF(f.left * d, f.top * d, Stage.cw - f.right * d, Stage.ch - f.bottom * d)
        val looks = values.map { UI.toEngine(UI.frameWith(frame, id, it)) }
        val prints = id == "vignette"
        val pads = if (prints) Places.prints(Stage.cw.toInt(), Stage.ch.toInt(), free, d) else emptyList()
        fun parts(): List<ViewPart>? {
            val bands = if (prints) emptyList() else Places.bands(engine.imageRect(), free, d)
            if (pads.isEmpty() && bands.isEmpty()) return null
            return looks.mapIndexed { i, l ->
                if (prints) ViewPart(padding = pads[i], params = l.toParams(), strength = l.strength.toFloat())
                else ViewPart(rect = bands[i], params = l.toParams(), strength = l.strength.toFloat())
            }
        }
        val ready = if (close) null else parts() ?: return false
        coming = close

        isOpen = true
        openedAt = SystemClock.uptimeMillis()
        UI.emit("busy", BusyEvent(true, "proba"))
        Stage.tag(UI.t("tag.proba", "CODE" to UI.fmt.name(id, film)))
        job = Shell.scope.launch {
            try {
                if (close) Stage.arrived()
                coming = false
                val got = engine.renderView(ready ?: parts() ?: return@launch shut())
                val L = Page.layout
                strip = Strip(
                    id,
                    got.mapIndexed { i, p ->
                        val left = if (prints) pads[i].left else p.rect.left.toFloat()
                        val width = if (prints) Stage.cw - pads[i].right - left else p.rect.width().toFloat()
                        Part(values[i], p.rect, p.bitmap.asImageBitmap(), left, width, UI.fmt.cell(id, values[i], film).uppercase(), Math.abs(values[i] - now) < 1e-9)
                    },
                    prints,
                    // all of the stage that is seen: a zoomed photo reaches past the free rectangle
                    RectF(0f, 0f, Stage.cw - if (L.wide && !Page.hidden) (L.col + L.inset.right) * d else 0f, Stage.ch),
                )
                ms = SystemClock.uptimeMillis() - t0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Shell.fail("no test strip", e)
                shut()
            }
        }
        return true
    }

    /** The button «Проба» and the key. */
    fun close() { if (!hasty) shut() }

    internal fun shut() {
        if (!isOpen) return
        isOpen = false
        coming = false
        job?.cancel()
        Stage.probe(false)
        Stage.tag(null)
        UI.emit("busy", BusyEvent(false, "proba"))
    }

    /** A step of its own in the history, never merged with a neighbour. */
    internal fun take(i: Int) {
        val s = strip ?: return
        val v = s.parts.getOrNull(i)?.v ?: return
        shut()
        State.set(s.id, v, live = true)
        State.commit()
    }

    private fun tap(at: Offset, d: Float) {
        val s = strip
        val i = s?.parts?.indexOfFirst {
            at.x >= it.left && at.x < it.left + it.width && at.y >= it.box.top && at.y < it.box.bottom + if (s.prints) (6 + CAP) * d else 0f
        } ?: -1
        if (i >= 0) take(i) else shut()                         // a tap beside the strip only closes it
    }

    @Composable
    internal fun Layer(L: Layout) {
        val s = strip
        if (s != null) {
            val clock = remember(s) { Animatable(0f) }
            val fade = remember(s) { Animatable(1f) }
            LaunchedEffect(s) {
                val all = FADE + 4 * STAGGER
                if (Loop.still) clock.snapTo(1e6f) else clock.animateTo(all.toFloat(), tween(all, easing = LinearEasing))
            }
            LaunchedEffect(s, isOpen) {
                if (isOpen) return@LaunchedEffect
                if (!Loop.still) fade.animateTo(0f, tween(FADE, easing = LinearEasing))
                if (strip === s && !isOpen) strip = null         // the copies go
            }
            fun seen(i: Int) = ((clock.value - i * STAGGER) / FADE).coerceIn(0f, 1f)
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }) {
                Canvas(Modifier.fillMaxSize()) {
                    s.parts.forEachIndexed { i, p ->
                        val a = seen(i)
                        if (a <= 0f) return@forEachIndexed
                        if (s.prints && i == 0) drawRect(T.field, Offset(s.field.left, s.field.top), Size(s.field.width(), s.field.height()), a)
                        if (!s.prints && i > 0) {                // the line of field before this band
                            val x = s.parts[i - 1].box.right.toFloat()
                            drawRect(T.field, Offset(x, p.box.top.toFloat()), Size(p.box.left - x, p.box.height().toFloat()), a)
                        }
                        drawImage(p.picture, Offset(p.box.left.toFloat(), p.box.top.toFloat()), a)
                    }
                }
                val d = L.density
                s.parts.forEachIndexed { i, p ->
                    val top = if (s.prints) p.box.bottom + 6 * d else p.box.bottom - CAP * d
                    Row(
                        Modifier.offset { IntOffset(p.left.toInt(), top.toInt()) }.width((p.width / d).dp).height(CAP.dp)
                            .graphicsLayer { alpha = seen(i) }
                            .background(if (s.prints) Color.Transparent else T.veil)
                            .wrapContentWidth(Alignment.CenterHorizontally, unbounded = true),
                        Arrangement.Center, Alignment.CenterVertically,
                    ) {
                        if (p.now) Dot(Modifier.padding(end = 5.dp))
                        Txt(p.text, Type.code.fixed(), T.ink)
                    }
                }
            }
        }
        if (isOpen) {
            val p = rememberPress()
            Box(Modifier.fillMaxSize().press(p, onDown = { mine = true }) { tap(p.at, L.density) })
        }
    }
}
