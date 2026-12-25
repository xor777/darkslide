package app.darkslide.ruler

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.t
import app.darkslide.shell.Ico
import app.darkslide.shell.Layout
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.ink
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.settled

/**
 * Three rows of twelve columns (spec 4.7): 1 2 3 4 5 ⌫ / 6 7 8 9 0 , / ± «Сброс» «Отмена» «Готово». On the phone the
 * typed number has no other place, so a line of it stands above them.
 */
@Composable
internal fun KeypadBox(L: Layout) {
    Box(Modifier.fillMaxSize()) {
        Outside(L)
        Column(Modifier.fillMaxSize().padding(vertical = if (L.wide && !L.short) 4.dp else 2.dp)) {
            if (!L.wide) Entry(L)
            val digit = Type.read.bound()
            Row(Modifier.weight(1f)) {
                for (d in listOf("1", "2", "3", "4", "5")) Word(2, d, digit) { Ruler.type(d) }
                val back = rememberPress()
                Box(Modifier.weight(2f).fillMaxHeight().press(back, UI.t("aria.backspace")) { Ruler.type("back") }, contentAlignment = Alignment.Center) {
                    Ico("backspace", { T.ink })
                }
            }
            Row(Modifier.weight(1f)) {
                for (d in listOf("6", "7", "8", "9", "0")) Word(2, d, digit) { Ruler.type(d) }
                Word(2, ",", digit, inert = !Ruler.takesComma) { Ruler.type(",") }
            }
            Row(Modifier.weight(1f)) {
                Word(2, "\u00B1", digit, label = UI.t("aria.sign"), inert = !Ruler.takesSign) { Ruler.type("sign") }
                Word(3, UI.t("kp.reset"), Type.word.bound(), quiet = true) { Ruler.closeKeypad(); Ruler.reset() }
                Word(3, UI.t("kp.cancel"), Type.word.bound(), quiet = true) { Ruler.closeKeypad() }
                Word(4, UI.t("kp.done"), Type.head.bound()) { Ruler.done() }
            }
        }
    }
}

/** The name of the control, and what is typed: a number with a caret, before the first key the range. */
@Composable
private fun Entry(L: Layout) {
    val text = Ruler.typed ?: ""
    Box(Modifier.fillMaxWidth().height((L.band * .5f).dp).padding(horizontal = 14.dp)) {
        Txt(settled { State.label(State.frame.sel.control) }, Type.label.bound(), T.ink2, Modifier.align(Alignment.CenterStart))
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
            Txt(text, Type.read.bound(), T.ink)
            Box(Modifier.padding(start = 1.dp).width(1.5.dp).height((16f * minOf(L.ts, 1.15f)).dp).background(T.safe))
            if (text.isEmpty()) Txt(Ruler.range, Type.msg.bound(), T.ink3, Modifier.padding(start = 5.dp))
        }
    }
}

@Composable
private fun RowScope.Word(
    columns: Int, text: String, style: TextStyle, label: String? = null, inert: Boolean = false, quiet: Boolean = false, tap: () -> Unit,
) {
    val p = rememberPress()
    Box(Modifier.weight(columns.toFloat()).fillMaxHeight().press(p, label, inert = inert, tap = tap), contentAlignment = Alignment.Center) {
        Txt(text, style, p.ink(if (quiet) T.ink2 else T.ink, inert))
    }
}

/**
 * Everything of the page that is not the keypad, invisible: a finger there puts the keypad away and does nothing else.
 * It reaches out of its parents, which do not clip, and lies over the photo, the top row and the edge line of the phone.
 */
@Composable
private fun Outside(L: Layout) = Spacer(
    Modifier
        .layout { m, _ ->
            val w = ((L.W + L.inset.left + L.inset.right) * 2 * density).toInt()
            val h = ((L.H + L.inset.top) * density).toInt()
            val p = m.measure(Constraints.fixed(w, h))
            layout(0, 0) { p.place(-w / 2, -h) }
        }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) for (c in awaitPointerEvent().changes) {
                    val down = c.changedToDownIgnoreConsumed()
                    c.consume()
                    if (down) Ruler.closeKeypad()
                }
            }
        },
)
