package app.darkslide.films

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.t
import app.darkslide.shell.Fonts
import app.darkslide.shell.Ico
import app.darkslide.shell.Role
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.ink
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.settled
import app.darkslide.stage.Stage
import kotlin.math.min

/** Sizes of a film frame, dp: a square picture, the zone of the applied bar under it, the label line. */
internal data class FrameSize(
    val side: Float, val width: Float, val top: Float, val bar: Float, val barAt: Float, val label: Float,
    /** From one frame's middle to the next: what a label may take with its air. */
    val pitch: Float,
) {
    val height get() = top + side + bar + label
    /** Ten characters («PORTRA 160») take 72 dp; in a narrow cell they close up, then shrink. */
    val name: Role = if (pitch >= 80f) Type.codeTight
        else Role(Fonts.mono, 400, min(12f, (pitch - 4f) / 5.2f), label, tracking = -.08f)
}

/**
 * A film frame of the strip or of the contact sheet. [entry]: a film id, "none", "own:<n>" or Lenta.LAST. A tap calls [tap] with whether
 * the look was the applied one when the finger came down; a hold shows the photo through it.
 */
@Composable
internal fun FilmFrame(entry: String, z: FrameSize, rank: Int, tab: String? = null, tap: (entry: String, was: Boolean) -> Unit) {
    Thumbs.Want(entry, rank)
    val on = settled(entry) { State.applied() == entry }
    val p = rememberPress()
    val was = remember { booleanArrayOf(false) }
    Column(
        Modifier.width(z.width.dp).height(z.height.dp).press(
            p, label = Lenta.fullName(entry), selected = on, scroll = true,
            onDown = { was[0] = State.applied() == entry },
            hold = { Stage.hold("film", entry, felt = true) }, release = { Stage.release() },
        ) { tap(entry, was[0]) }.padding(top = z.top.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(z.side.dp)) {
            Picture(entry)
            if (p.down) Canvas(Modifier.fillMaxSize()) {
                val w = 1.dp.toPx()
                drawRect(T.ink3, Offset(-w / 2, -w / 2), Size(size.width + w, size.height + w), style = Stroke(w))
            }
            if (tab != null) Box(Modifier.background(T.veil).height(16.dp).padding(horizontal = 3.dp), contentAlignment = Alignment.Center) {
                Txt(tab, Type.codeTight.fixed(), T.ink)
            }
        }
        Box(Modifier.size(z.side.dp, z.bar.dp).drawBehind {
            if (on) drawRect(T.ink, Offset(0f, z.barAt.dp.toPx()), Size(size.width, 2.dp.toPx()))
        })
        Txt(Lenta.name(entry).uppercase(), z.name.fixed(), p.ink(if (on) T.ink else T.ink2),
            Modifier.height(z.label.dp).wrapContentSize(unbounded = true))
    }
}

/** The plus of the strip: the look of the frame in hand becomes an own film. */
@Composable
internal fun PlusFrame(z: FrameSize) {
    val inert = settled { State.frame.film == UI.NONE }
    val p = rememberPress()
    val ink = p.ink(inert = inert)
    Column(
        Modifier.width(z.width.dp).height(z.height.dp).press(p, UI.t("films.save"), inert = inert, scroll = true) { Lenta.saveOwn() }.padding(top = z.top.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(z.side.dp).border(1.dp, T.line), contentAlignment = Alignment.Center) { Ico("plus", { ink.value }) }
        Box(Modifier.size(z.side.dp, z.bar.dp))
        Txt(UI.t("strip.add").uppercase(), z.name.fixed(), ink, Modifier.height(z.label.dp).wrapContentSize(unbounded = true))
    }
}

@Composable
private fun Picture(entry: String) {
    val pic = remember(entry) { Thumbs.picture(entry) }
    val seen = remember(entry) { Animatable(if (pic.value == null) 0f else 1f) }
    LaunchedEffect(entry, pic.value != null) { if (pic.value != null) seen.animateTo(1f, tween(120, easing = LinearEasing)) }
    Canvas(Modifier.fillMaxSize()) {
        drawRect(T.ink, alpha = .04f)
        val image = pic.value?.image ?: return@Canvas
        drawImage(image, IntOffset.Zero, IntSize(image.width, image.height), IntOffset.Zero,
            IntSize(size.width.toInt(), size.height.toInt()), alpha = seen.value, filterQuality = FilterQuality.Medium)
    }
}
