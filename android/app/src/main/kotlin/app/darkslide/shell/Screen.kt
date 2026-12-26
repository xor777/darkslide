package app.darkslide.shell

import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.t
import app.darkslide.io.Io
import app.darkslide.roll.Roll
import app.darkslide.stage.Stage
import app.darkslide.views.Kadry
import app.darkslide.views.KadryView

/**
 * The page: the stage under everything, then the rows. Coordinates are the window's; the rows keep inside the insets,
 * their field colour runs under the system bars.
 */
@Composable
fun Screen() {
    val L = Page.layout
    // text sizes are dp: the system font scale only chooses the first «Шрифт»
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
        BackHandler(Back.any) { Back.run() }
        SystemBars()
        Box(Modifier.fillMaxSize().countPointers()) {
            Editor {
                Stage.Layer(L)
                if (L.wide) WidePage(L) else PhonePage(L)
            }
            KadryView.Layer()
        }
        Io.Host()
    }
}

/** The editor. Under the sheet of all frames it is out of sight, so a screen reader is not told about it either. */
@Composable
private fun Editor(content: @Composable BoxScope.() -> Unit) {
    val covered = Kadry.on && Kadry.flight == null
    Box(Modifier.fillMaxSize().drawer().then(if (covered) Modifier.clearAndSetSemantics {} else Modifier), content = content)
}

/**
 * The system bars are away while the interface is hidden. A swipe from their edge brings them back; with this behaviour
 * the Back and Home gestures work at the first swipe. The layout does not change: Page measures as if they were there.
 */
@Composable
private fun SystemBars() {
    val window = LocalActivity.current?.window ?: return
    val hidden = Page.hidden && !Kadry.on
    val focused = LocalWindowInfo.current.isWindowFocused          // the system shows them again after Home or the shade
    LaunchedEffect(window, hidden, focused) {
        val c = window.insetsController ?: return@LaunchedEffect
        c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_DEFAULT
        if (hidden) c.hide(WindowInsets.Type.systemBars()) else c.show(WindowInsets.Type.systemBars())
    }
}

/** Rows that leave with the drawer, by their whole size times [x], [y]; when it is away they are gone, keeping what they hold. */
private fun Modifier.leaving(x: Int, y: Int): Modifier = this
    .graphicsLayer { translationX = x * Drawer.away * size.width; translationY = y * Drawer.away * size.height }
    .unplaced { Drawer.away == 1f }

/** On the way the top row passes under the lower edge of the status bar as under a lid: never through the clock. Its ground goes on. */
private fun Modifier.underLid(top: Float): Modifier = drawWithContent {
    val k = Drawer.away
    if (k == 0f || k == 1f) drawContent()
    else clipRect(top = top.dp.toPx() + k * size.height, bottom = 2 * size.height) { this@drawWithContent.drawContent() }
}

@Composable
private fun BoxScope.PhonePage(L: Layout) {
    val sides = Modifier.padding(start = L.inset.left.dp, end = L.inset.right.dp)
    Box(sides.fillMaxWidth().leaving(0, -1).background(T.field).solid().underLid(L.inset.top).padding(top = L.inset.top.dp).height(L.top.dp), contentAlignment = Alignment.TopCenter) {
        TopRow(L, Modifier.widthIn(max = L.cap.dp))
    }
    Column(sides.align(Alignment.BottomCenter).leaving(0, 1)) {
        EdgeRow(L)
        PanelRows(L)
        Spacer(Modifier.fillMaxWidth().height(L.inset.bottom.dp).background(T.field).solid())
    }
    PhoneSheet(L)
}

/**
 * #top: «Кадры», on the phone ↶ ↷, then ⋯ and the plate. In a row lower than 48 dp the 48 dp buttons hang over what lies
 * below. At 320 dp the icons give way, not the words. While there is no own frame and no access to the photos of the phone
 * a filled plate «Мои фото» stands in the place of the word, and there is nothing to save.
 */
@Composable
private fun TopRow(L: Layout, modifier: Modifier) {
    val h = maxOf(48f, L.top)
    val over = Modifier.height(L.top.dp).requiredHeight(h.dp).offset(y = ((h - L.top) / 2).dp)
    val low = Modifier.padding(bottom = (h - L.top).dp)
    Row(modifier.fillMaxWidth().height(L.top.dp).padding(start = 4.dp, end = 8.dp)) {
        val frame = rememberPress()
        val door = Kadry.door && !settled { State.ownPhoto() != null }
        val word = 64f
        val icon = if (L.wide) 48f else minOf(48f, (minOf(L.W, L.cap) - 12f - word - 116f) / 3)
        if (door) Box(over.press(frame) { Roll.ask { Kadry.open() } }.then(low).padding(start = 4.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.height(L.plate.dp).background(if (frame.down) T.ink2 else T.ink, RoundedCornerShape(2.dp)).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                Txt(UI.t("roll.mine"), Type.top.bound(), T.field)
            }
        } else Box(over.width(word.dp).press(frame) { Kadry.open() }.then(low), contentAlignment = Alignment.Center) {
            Txt(UI.t("roll.title"), Type.top.bound(), frame.ink())
        }
        Spacer(Modifier.weight(1f))
        if (!L.wide) {
            UndoRedo { m, content -> Box(over.width(icon.dp).then(m).then(low), contentAlignment = Alignment.Center) { content() } }
            if (!door) Spacer(Modifier.weight(1f))
        }
        val more = rememberPress()
        Box(over.width(icon.dp).press(more, UI.t("top.more")) { Sheets.toggle("more") }.then(low), contentAlignment = Alignment.Center) {
            val ink = more.ink()
            Ico("more", { ink.value })
        }
        if (!door) Box(over.width(116.dp)) { Io.SavePlate(L, low) }
    }
}

// ---- Wide: the photo on the left, a column on the right

@Composable
private fun BoxScope.WidePage(L: Layout) {
    // the dot is pulled from the side where the system takes Back
    if (Page.hidden && !Kadry.on) Box(Modifier.align(Alignment.CenterEnd).size((L.inset.right + 48f).dp, 160.dp).systemGestureExclusion())
    Box(Modifier.align(Alignment.CenterEnd).width((L.col + L.inset.right).dp).fillMaxHeight().leaving(1, 0).background(T.field).solid()) {
        Box(Modifier.padding(top = L.inset.top.dp, end = L.inset.right.dp, bottom = L.inset.bottom.dp).fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(L.top.dp).zIndex(1f)) { TopRow(L, Modifier) }
            Column(Modifier.align(Alignment.BottomCenter)) {
                EdgeRow(L)
                PanelRows(L)
                if (L.keys > 0f) KeysLine(L)
            }
            if (!L.low) Box(Modifier.padding(top = L.top.dp).fillMaxWidth().height(L.mid.dp)) { ColumnView() }
            else if (Sheets.name != null) Box(Modifier.fillMaxSize().zIndex(2f)) { ColumnView() }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(T.line))
    }
}

/** «← → значение · ↑ ↓ ручка · пробел — было»: only with a hardware keyboard. */
@Composable
private fun KeysLine(L: Layout) {
    Row(Modifier.fillMaxWidth().height(L.keys.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val style = Type.keys.free()
        Ico("keys-left", { T.ink3 }, Modifier.padding(end = 2.dp))
        Ico("keys-right", { T.ink3 }, Modifier.padding(end = 6.dp))
        Txt(UI.t("keys.value") + " · ", style, T.ink3)
        Ico("keys-up", { T.ink3 }, Modifier.padding(end = 2.dp))
        Ico("keys-down", { T.ink3 }, Modifier.padding(end = 6.dp))
        Txt(UI.t("keys.control") + " · " + UI.t("keys.was"), style, T.ink3)
    }
}
