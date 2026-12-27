package app.darkslide.views

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.darkslide.core.UI
import app.darkslide.core.t
import app.darkslide.shell.Fonts
import app.darkslide.shell.Ico
import app.darkslide.shell.Page
import app.darkslide.shell.Role
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.ink
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress

/* The parts the four views are made of (css/views.css). */

/** Values as running text: the value role on a line of 20. */
internal val ValueText = Role(Fonts.mono, 500, 13f, 20f)

/** --ink-3 on the ground of the phone's sheet is one step lighter (app.css, #mid). */
internal val ink3: Color get() = if (Page.layout.wide) T.ink3 else Color(0xFF868686)
/** The ground of a chosen tile and of the paste field: the sheet itself is --raise already. */
internal val ground: Color get() = if (Page.layout.wide) T.raise else T.field

/** The body of a view: as high as its content, scrolling when the room ends. */
@Composable
internal fun ColumnScope.Scroller(place: Place, below: Float = 8f, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().weight(1f, false).verticalScroll(place.scroll).padding(bottom = below.dp), content = content)
}

/** A row that is a button: the label at the left, optionally a state word at the right. */
@Composable
internal fun Line(label: String, word: String? = null, main: Boolean = false, inert: Boolean = false, tap: () -> Unit) {
    val p = rememberPress()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).press(p, inert = inert, scroll = true, tap = tap).padding(16.dp, 6.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Txt(label, Type.word.free(), p.ink(if (inert) ink3 else if (main) T.ink else T.ink2), Modifier.weight(1f), wrap = true)
        if (word != null) Txt(word, Type.word.free(), if (inert) ink3 else T.ink2)
    }
}

@Composable
internal fun Caption(text: String, below: Float = 10f) =
    Txt(text, Type.label.free(), ink3, Modifier.fillMaxWidth().padding(16.dp, 2.dp, 16.dp, below.dp), wrap = true)

internal class Tile(val text: String, val on: Boolean, val tap: () -> Unit)

/** A labelled group of tiles at least 48 high; at most [across] in a row, a last one alone takes the whole row. */
@Composable
internal fun Tiles(label: String, tiles: List<Tile>, main: Boolean = false, mono: Boolean = false, across: Int = 3) {
    Column(Modifier.fillMaxWidth().padding(16.dp, 6.dp, 16.dp, 10.dp)) {
        Txt(label, Type.word.free(), if (main) T.ink else T.ink2, Modifier.padding(vertical = 8.dp), wrap = true)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in tiles.chunked(across)) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (t in row) {
                    val p = rememberPress()
                    Box(
                        Modifier.weight(1f).heightIn(min = 48.dp)
                            .then(if (t.on) Modifier.background(ground) else Modifier)
                            .border(1.dp, if (t.on) T.tick else T.line)
                            .press(p, selected = t.on, scroll = true, tap = t.tap).padding(8.dp, 4.dp),
                        contentAlignment = Alignment.Center,
                    ) { Txt(t.text, if (mono) Type.value.free() else Type.name.free(), p.ink(if (t.on) T.ink else T.ink2)) }
                }
            }
        }
    }
}

/**
 * A setting with two or three short choices in one row of 48: the name at the left, the choices at the right, the chosen one in
 * ink. Where the words do not fit, the choices stand under the name.
 */
@Composable
internal fun Choice(label: String, words: List<Tile>, main: Boolean = false, mono: Boolean = false) {
    Layout({
        Txt(label, Type.word.free(), if (main) T.ink else T.ink2, wrap = true)
        Row {
            for (t in words) {
                val p = rememberPress()
                Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).press(p, selected = t.on, scroll = true, tap = t.tap).padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) { Txt(t.text, if (mono) Type.value.free() else Type.name.free(), p.ink(if (t.on) T.ink else T.ink2)) }
            }
        }
    }, Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp)) { (name, row), c ->
        val choices = row.measure(Constraints())
        val text = name.measure(Constraints(maxWidth = c.maxWidth))
        if (text.width + 6.dp.roundToPx() + choices.width <= c.maxWidth) {
            val h = maxOf(text.height, choices.height)
            layout(c.maxWidth, h) { text.place(0, (h - text.height) / 2); choices.place(c.maxWidth - choices.width, (h - choices.height) / 2) }
        } else {
            val top = 14.dp.roundToPx()
            layout(c.maxWidth, top + text.height + choices.height) { text.place(0, top); choices.place(-10.dp.roundToPx(), top + text.height) }
        }
    }
}

/** The two actions a page is for, pinned under its scroller: a row of 48 under a hairline, half of it each. */
@Composable
internal fun Foot(vararg list: Triple<String, String?, () -> Unit>) {
    Row(Modifier.fillMaxWidth().height(48.dp).drawBehind { drawRect(T.line, size = Size(size.width, 1.dp.toPx())) }) {
        for ((word, label, tap) in list) {
            val p = rememberPress()
            Box(Modifier.weight(1f).fillMaxHeight().press(p, label, tap = tap), contentAlignment = Alignment.Center) { Txt(word, Type.word.free(), T.ink) }
        }
    }
}

/** Buttons side by side, of equal width; 4 at the sides, so that «Скопировать» fits whole at 130 % on 320 dp. */
@Composable
internal fun Actions(vararg list: Pair<String, () -> Unit>) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 6.dp, 16.dp, 8.dp).height(IntrinsicSize.Min), Arrangement.spacedBy(6.dp)) {
        for ((label, tap) in list) {
            val p = rememberPress()
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).fillMaxHeight().border(1.dp, if (p.down) T.tick else T.line)
                    .press(p, scroll = true, tap = tap).padding(4.dp),
                contentAlignment = Alignment.Center,
            ) { Txt(label, Type.word.free(), T.ink, wrap = true, align = TextAlign.Center) }
        }
    }
}

/** A button of [Acts]: a word, optionally a sign before it. [label] is what a screen reader says in place of the word. */
internal class Act(val text: String, val icon: String? = null, val label: String? = null, val inert: Boolean = false, val tap: () -> Unit)

/** Buttons side by side, of equal width, each a sign and a word; an inert one is pale and takes no touch. */
@Composable
internal fun Acts(vararg list: Act, top: Float = 6f) {
    Row(Modifier.fillMaxWidth().padding(16.dp, top.dp, 16.dp, 8.dp).height(IntrinsicSize.Min), Arrangement.spacedBy(6.dp)) {
        for (a in list) {
            val p = rememberPress()
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp).fillMaxHeight().border(1.dp, if (p.down && !a.inert) T.tick else T.line)
                    .press(p, a.label, inert = a.inert, scroll = true, tap = a.tap).padding(4.dp),
                Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
            ) {
                val ink = if (a.inert) ink3 else T.ink
                if (a.icon != null) Ico(a.icon, { ink })
                Txt(a.text, Type.word.free(), ink, Modifier.weight(1f, fill = false), wrap = true, align = TextAlign.Center)
            }
        }
    }
}

/** A hairline between the parts of a list. */
@Composable
internal fun Rule() = Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(1.dp).background(T.line))

/** The maker's mark. */
@Composable
internal fun Mark(modifier: Modifier) {
    Row(modifier, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Ico("mark", { ink3 })
        Txt(UI.t("app.name").uppercase(), MarkText.fixed(), ink3)
    }
}
private val MarkText = Role(Fonts.mono, 400, 12f, 14f, tracking = .08f)
