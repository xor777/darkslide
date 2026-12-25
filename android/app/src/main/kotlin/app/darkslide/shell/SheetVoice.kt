package app.darkslide.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * On the phone an open sheet lies over the edge line, yet most of what that line says is caused inside sheets: a note,
 * message or failure that came after the view opened stands in its head in place of the title, the action word before
 * the close button (js/sheets.js, speak()). [title] is drawn when there is nothing to say.
 */
@Composable
internal fun RowScope.SheetVoice(title: @Composable () -> Unit) {
    val before = remember { Edge.line }                 // what stood before the view opened is not repeated
    val line = Edge.line?.takeIf { it !== before && it.grade != Edge.Grade.HINT && !Page.layout.wide }
    if (line == null) { Box(Modifier.weight(1f)) { title() }; return }
    val color = if (line.grade >= Edge.Grade.MESSAGE) T.ink else T.ink2
    val p = rememberPress()
    Row(
        Modifier.weight(1f).fillMaxHeight().press(p, inert = line.grade < Edge.Grade.MESSAGE) { Edge.tap() }.fadeEnd()
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (line.grade == Edge.Grade.FAIL) { Dot(size = 6.dp); Spacer(Modifier.width(8.dp)) }
        for (part in line.parts) {
            val icon = part.icon
            if (icon != null) Ico(icon, { color }, Modifier.padding(horizontal = 5.dp)) else Txt(part.text.orEmpty(), Type.msg.free(), color)
        }
    }
    if (line.action != null) {
        val a = rememberPress()
        Box(Modifier.widthIn(min = 72.dp).requiredHeight(48.dp).press(a) { Edge.act() }.padding(start = 8.dp, end = 4.dp), contentAlignment = Alignment.CenterEnd) {
            val style = Type.msg.free()
            Txt(line.action, style, T.ink, Modifier.drawBehind {
                val y = size.height
                drawLine(T.ink, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            })
        }
    }
}
