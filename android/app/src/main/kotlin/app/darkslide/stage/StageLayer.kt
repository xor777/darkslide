package app.darkslide.stage

import android.graphics.PixelFormat
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.darkslide.core.UI
import app.darkslide.core.t
import app.darkslide.film.Histogram
import app.darkslide.shell.Dot
import app.darkslide.shell.Drawer
import app.darkslide.shell.Ease
import app.darkslide.shell.Layout
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.ink
import app.darkslide.shell.main
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress

/** The view the engine draws into. After Back and a new start the old page leaves after the new one has come: it must not take the engine along. */
private var attached: SurfaceView? = null

/** What the photo looks like on screen (css/stage.css): the SurfaceView and, over it, everything that lies on the photo. */
@Composable
internal fun StageLayer(L: Layout) {
    AndroidView({ context ->
        SurfaceView(context).also {
            it.holder.setFormat(PixelFormat.RGBA_8888)      // the default is RGB_565, which shows bands
            Stage.engine.attach(it)
            attached = it
            it.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) = Unit
                override fun surfaceDestroyed(h: SurfaceHolder) = Unit
                // the engine has clamped its view to the new size: the stage gives it its own again
                override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, ht: Int) { main.post { Stage.pad() } }
            })
        }
    }, Modifier.fillMaxSize(), onRelease = { if (attached === it) { attached = null; Stage.engine.detach() } })

    val view = LocalView.current
    DisposableEffect(view) {
        val tick: (Int) -> Unit = { view.performHapticFeedback(it) }
        Turn.haptic = tick
        onDispose { if (Turn.haptic === tick) Turn.haptic = null }
    }
    Box(Modifier.fillMaxSize()
        .semantics { contentDescription = UI.t("top.frame"); onClick { Stage.hide(); true } }
        .pointerInput(Unit) {
            try { awaitPointerEventScope { while (true) Gestures.event(awaitPointerEvent()) } } finally { Gestures.gone() }
        }) {
        val hair by fading(Stage.hairOn, 120)
        Canvas(Modifier.fillMaxSize()) {                     // 1 dp outside the photo (spec 6.5)
            if (hair == 0f) return@Canvas
            val r = Stage.hairRect
            val w = 1.dp.toPx()
            drawRect(T.line, Offset(r.left - w / 2, r.top - w / 2), Size(r.width() + w, r.height() + w), hair, Stroke(w))
        }
        val f = Stage.free
        Stage.plateText?.let {
            Box(Modifier.fillMaxSize().padding(f.left.dp, f.top.dp, f.right.dp, f.bottom.dp), Alignment.Center) {
                Txt(it, Type.msg.free(), T.ink2, Modifier.background(T.veil).padding(8.dp, 4.dp))       // the photo before may be under it
            }
        }
    }
    Box(Modifier.fillMaxSize()) { HistogramPlate(Modifier.align(Alignment.BottomEnd)) }       // under the test strip and its values
    Choose.Layer(L)
    Proba.Layer(L)

    Box(Modifier.fillMaxSize()) {
        val top = riding(Stage.pic.top, Stage.picAway.top)
        val left = riding(Stage.pic.left, Stage.picAway.left)
        val seen by fading(Stage.tagOn, 100)
        Box(Modifier.offset { IntOffset((left() + 8.dp.toPx()).toInt(), (top() + 8.dp.toPx()).toInt()) }
            .graphicsLayer { alpha = seen }.background(T.veil).padding(8.dp, 4.dp)) { Txt(Stage.tagText, Type.code.fixed(), T.ink) }

        ZoomTag(Modifier.align(Alignment.TopEnd))

        // the handle of the drawer: its finger is heard in shell/Drawer.kt
        val dot = Drawer.dot(L)
        Dot(Modifier.offset((dot.x - 3f).dp, (dot.y - 3f).dp).graphicsLayer { alpha = Drawer.away }, T.safe, 6.dp)
    }
}

/** The part of a full-size pixel on screen; a tap goes back to the whole photo. The target is 48 dp high, the plate less. */
@Composable
private fun ZoomTag(modifier: Modifier) {
    val top = riding(Stage.vis.top, Stage.visAway.top)
    val right = riding(Stage.vis.right, Stage.visAway.right)
    val seen by fading(Stage.zoomOn, 100)
    val p = rememberPress()
    Box(modifier.offset { IntOffset(-(right() + 8.dp.toPx()).toInt(), (top() + 8.dp.toPx()).toInt()) }
        .graphicsLayer { alpha = seen }
        .then(if (Stage.zoomOn) Modifier.press(p, UI.t("aria.zoom")) { Stage.fit() } else Modifier)
        .sizeIn(minWidth = 48.dp, minHeight = 48.dp), Alignment.TopEnd) {
        Box(Modifier.background(T.veil).padding(8.dp, 4.dp)) { Txt(Stage.zoomText, Type.code.fixed(), p.ink(T.ink2)) }
    }
}

@Composable
private fun HistogramPlate(modifier: Modifier) {
    val h = Stage.hist ?: return
    val bottom = riding(Stage.pic.bottom, Stage.picAway.bottom)
    val right = riding(Stage.pic.right, Stage.picAway.right)
    Canvas(modifier.offset { IntOffset(-(right() + 8.dp.toPx()).toInt(), -(bottom() + 8.dp.toPx()).toInt()) }
        .size(112.dp, 48.dp).background(T.veil)) { histogram(h) }
}

private fun DrawScope.histogram(h: Histogram) {
    val d = density
    val base = 38f
    val top = 2f
    // the scale ignores the two end bins: a clipped frame must not flatten the rest
    var peak = 1
    for (list in listOf(h.l, h.r, h.g, h.b)) for (i in 1 until 63) if (list[i] > peak) peak = list[i]
    fun x(i: Int) = (i + .5f) * 112 / 64 * d
    fun y(n: Int) = (base - minOf(1f, n.toFloat() / peak) * (base - top)) * d
    val light = Path().apply {
        moveTo(0f, base * d)
        for (i in 0 until 64) lineTo(x(i), y(h.l[i]))
        lineTo(size.width, base * d)
        close()
    }
    drawPath(light, T.ink3, .6f)
    for ((list, color) in listOf(h.r to T.dataR, h.g to T.dataG, h.b to T.dataB)) {
        val line = Path().apply { for (i in 0 until 64) if (i == 0) moveTo(x(i), y(list[i])) else lineTo(x(i), y(list[i])) }
        drawPath(line, color, style = Stroke(d))
    }
    // two lamps at the ends: the first or last bin holds more than 0,5 % of the frame
    val total = h.l.sum()
    for ((at, n) in listOf(3f to h.l[0], 109f to h.l[63])) drawCircle(if (n > total * .005f) T.safe else T.tick, 3 * d, Offset(at * d, 44 * d))
}

@Composable
internal fun fading(on: Boolean, ms: Int): State<Float> =
    animateFloatAsState(if (on) 1f else 0f, if (Loop.still) snap() else tween(ms, easing = LinearEasing), label = "stage")

@Composable
private fun gliding(px: Float): State<Float> =
    animateFloatAsState(px, if (Loop.still) snap() else tween(Ease.PAD, easing = Ease.std), label = "stage")

/** A distance, px, that glides when a sheet changes it and goes with the drawer from [shown] to [away]. Read it while placing. */
@Composable
private fun riding(shown: Float, away: Float): () -> Float {
    val a = gliding(shown)
    val b = gliding(away)
    return { a.value + (b.value - a.value) * Drawer.away }
}
