package app.darkslide.views

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.darkslide.core.UI
import app.darkslide.core.t
import app.darkslide.shell.Ico
import app.darkslide.shell.Page
import app.darkslide.shell.Sheets
import app.darkslide.shell.SheetVoice
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.ink
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress

/* The sheets that are read («О плёнке», the texts of «Ещё»): one head of 56 with a hairline, then the text at the full width. */

/** The head of a text: 56 high, more only when large text asks for it. */
@Composable
internal fun TextHead(back: (() -> Unit)? = null, title: @Composable ColumnScope.() -> Unit) {
    val wide = Page.layout.wide
    Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).drawBehind { drawRect(T.line, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx())) }) {
        if (back != null) {
            val p = rememberPress()
            Box(Modifier.align(Alignment.CenterStart).size(48.dp).press(p, UI.t("more.back"), tap = back), contentAlignment = Alignment.Center) {
                val ink = p.ink()
                Ico("back", { ink.value })
            }
        }
        // the title reaches 10 dp into the empty side of the close box
        Column(Modifier.align(Alignment.CenterStart).fillMaxWidth().padding(if (back != null) 44.dp else 16.dp, 4.dp, 42.dp, 4.dp), content = title)
        // in the column the close button is a back arrow too: beside another one it would say the same thing twice
        if (back == null || !wide) {
            val p = rememberPress()
            Box(Modifier.align(Alignment.CenterEnd).padding(end = 4.dp).size(48.dp).press(p, UI.t("sheet.close")) { Sheets.close() }, contentAlignment = Alignment.Center) {
                val ink = p.ink()
                Ico(if (wide) "back" else "close", { ink.value })
            }
        }
    }
}

/** A title on one line: the title role, smaller only as far as a long name needs it. */
@Composable
internal fun Title(text: String) {
    val style = Type.title.free()
    BasicText(text, Modifier.fillMaxWidth().semantics { heading() }, style, softWrap = false, maxLines = 1, color = { T.ink },
        autoSize = TextAutoSize.StepBased(15.sp, style.fontSize, .25.sp))
}

/**
 * The text under such a head: as high as it is, scrolling when the room ends. On the phone it runs on under the strip where
 * the system takes swipes, and its end stops above it. A higher strip than that holds the navigation buttons: not under them.
 */
@Composable
internal fun ColumnScope.TextScroller(scroll: ScrollState, content: @Composable ColumnScope.() -> Unit) {
    val L = Page.layout
    val strip = if (L.wide || L.inset.bottom >= 48f) 0f else L.inset.bottom
    Column(
        Modifier.fillMaxWidth().weight(1f, false).into(strip.dp).verticalScroll(scroll)
            .padding(start = 16.dp, end = 16.dp, bottom = (if (strip > 0f) maxOf(24f, strip) else 8f).dp),
        content = content,
    )
}

/** Drawn [below] longer than it says it is: into the padding that the sheet keeps under its views. */
private fun Modifier.into(below: Dp): Modifier = layout { m, c ->
    val more = below.roundToPx()
    val p = m.measure(if (c.hasBoundedHeight) c.copy(maxHeight = c.maxHeight + more) else c)
    layout(p.width, maxOf(c.minHeight, p.height - more)) { p.place(0, 0) }
}

/** The standard head of a view (shell/Sheets.kt), for a view that shows it on some of its pages only. */
@Composable
internal fun ListHead(title: String) {
    val wide = Page.layout.wide
    val h = if (wide) 40.dp else 44.dp
    Row(Modifier.fillMaxWidth().height(h).padding(start = 16.dp).zIndex(1f), verticalAlignment = Alignment.CenterVertically) {
        SheetVoice { Txt(title, Type.head.free(), T.ink) }
        val p = rememberPress()
        Box(Modifier.size(48.dp, h)) {
            // 48 dp high: it hangs over the head, in the column over the body
            Box(Modifier.offset(y = if (wide) 4.dp else 0.dp).align(Alignment.Center).requiredSize(48.dp).press(p, UI.t("sheet.close")) { Sheets.close() },
                contentAlignment = Alignment.Center) {
                val ink = p.ink()
                Ico(if (wide) "back" else "close", { ink.value }, Modifier.offset(y = if (wide) (-4).dp else 0.dp))
            }
        }
    }
}
