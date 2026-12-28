package app.darkslide.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout as ComposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.darkslide.core.Cell
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.control
import app.darkslide.core.papersOf
import app.darkslide.core.scale
import app.darkslide.core.t
import app.darkslide.films.Lenta
import app.darkslide.ruler.Ruler
import app.darkslide.stage.Proba
import app.darkslide.stage.Stage

/** Everything frequent: the rows of #panel under the edge line, in the four modes. */
@Composable
internal fun PanelRows(L: Layout) {
    val mode = Panel.mode
    Column(Modifier.fillMaxWidth().background(T.field).solid(), horizontalAlignment = Alignment.CenterHorizontally) {
        val row = Modifier.widthIn(max = L.cap.dp).fillMaxWidth()
        if (L.wide) WindowRow(L, row.zIndex(1f))
        when (mode) {
            "strip" -> Column(row.height((L.band + L.cells).dp)) {
                if (!L.wide) FilmLine(L)
                Box(Modifier.fillMaxWidth().weight(1f)) { Lenta.Strip(L) }
            }
            "keypad" -> Box(row.height((L.band + L.cells + L.rail).dp)) { Ruler.Keypad(L) }
            else -> {
                Box(row.height(L.band.dp).clearsEdge()) { Ruler.Band(L) { Lenta.Tiles(L) } }
                CellsRow(L, row.clearsEdge())
            }
        }
        if (mode != "keypad") RailRow(L, row.clearsEdge())
    }
}

// ---- The place «Плёнка» on the phone: a line over the strip

@Composable
private fun FilmLine(L: Layout) {
    val bare = settled { State.frame.film == UI.NONE }
    Row(Modifier.fillMaxWidth().height(L.filmLine.dp)) {
        val about = rememberPress()
        Box(Modifier.weight(1f).fillMaxHeight().press(about, inert = bare) { Sheets.open("label") }.padding(start = 12.dp), contentAlignment = Alignment.CenterStart) {
            Txt(UI.t("win.about"), Type.winFilm.bound(), about.ink(inert = bare))
        }
        val all = rememberPress()
        Box(Modifier.weight(1f).fillMaxHeight().press(all) { Sheets.open("films") }, contentAlignment = Alignment.Center) {
            Txt(UI.t("strip.all"), Type.winFilm.bound(), all.ink())
        }
        val strength = rememberPress()
        Box(Modifier.weight(1f).fillMaxHeight().press(strength, inert = bare) { State.select("film", "strength") }.padding(end = 12.dp), contentAlignment = Alignment.CenterEnd) {
            StrengthText(strength, bare)
        }
    }
}

@Composable
private fun StrengthText(p: Press, inert: Boolean) {
    val ink = p.ink(inert = inert)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Txt(UI.t("ctl.strength"), Type.winFilm.bound(), ink)
        LiveTxt("strength", Type.winFilmNum.bound(), ink) { State.cell("strength") }
    }
}

// ---- ↶ ↷: in the top row on the phone, in «окно» when wide

/** [slot] places one button: the modifier makes it a button, the content is its icon. */
@Composable
internal fun UndoRedo(slot: @Composable (Modifier, @Composable () -> Unit) -> Unit) {
    val undo = rememberPress()
    val canUndo = settled { State.canUndo() }
    slot(Modifier.press(undo, UI.t("aria.undo"), inert = !canUndo, hold = { Sheets.open("history") }) { State.undo() }) {
        val ink = undo.ink(inert = !canUndo)
        Ico("undo", { ink.value })
    }
    val redo = rememberPress()
    val canRedo = settled { State.canRedo() }
    slot(Modifier.press(redo, UI.t("aria.redo"), inert = !canRedo) { State.redo() }) {
        val ink = redo.ink(inert = !canRedo)
        Ico("redo", { ink.value })
    }
}

// ---- «окно»: only when wide

/** A button of the row: 48 dp high at least; in the short layout it hangs 4 dp over the row below. */
@Composable
private fun WinButton(L: Layout, modifier: Modifier, content: @Composable () -> Unit) {
    val h = maxOf(48f, L.win)
    Box(Modifier.height(L.win.dp).then(modifier).requiredHeight(h.dp).offset(y = ((h - L.win) / 2).dp).padding(bottom = (h - L.win).dp),
        contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun WindowRow(L: Layout, modifier: Modifier) {
    val film = settled { State.frame.sel.let { it.place == "film" && it.control == "film" } }
    val bare = settled { State.frame.film == UI.NONE }
    Row(modifier.height(L.win.dp)) {
        val was = rememberPress()
        WinButton(L, Modifier.width(64.dp).press(was, holdMs = 250,
            hold = { Stage.hold("was", felt = true) }, release = { Stage.release() }) { Stage.was(700) }) {
            Txt(UI.t("win.was"), Type.was.bound(), was.ink())
        }
        if (film) {
            val about = rememberPress()
            WinButton(L, Modifier.weight(1f).press(about, inert = bare) { Sheets.open("label") }) { Txt(UI.t("win.about"), Type.winFilm.bound(), about.ink(inert = bare)) }
            if (L.low) {                                  // else «Все плёнки» rests in the column
                val all = rememberPress()
                WinButton(L, Modifier.weight(.7f).press(all) { Sheets.open("films") }) { Txt(UI.t("strip.all"), Type.winFilm.bound(), all.ink()) }
            }
            val strength = rememberPress()
            WinButton(L, Modifier.weight(1.2f).press(strength, inert = bare) { State.select("film", "strength") }) {
                StrengthText(strength, bare)
            }
        } else {
            ReadoutBox(L, Modifier.weight(1f).clearsEdge())
            val reset = rememberPress()
            if (settled { State.anyModified() }) {
                val own = settled { State.isModified(State.frame.sel.control) }
                WinButton(L, Modifier.width(48.dp).press(reset, UI.t("aria.reset"), hold = { Ruler.arrowHold() }) { Ruler.arrowTap() }) {
                    val ink = reset.ink(if (own) T.ink2 else T.ink3)
                    Ico("reset", { ink.value })
                }
            } else Spacer(Modifier.width(48.dp))          // the slot stays: ↶ ↷ never move
        }
        UndoRedo { m, icon -> WinButton(L, Modifier.width(48.dp).then(m), icon) }
    }
}

/** #readout of the wide layout: drawn here, its gestures are the ruler's. On the phone the ruler draws it all in its band. */
@Composable
private fun ReadoutBox(L: Layout, modifier: Modifier) {
    val p = rememberPress()
    WinButton(L, modifier.then(Ruler.readout(p))) {
        val ink = p.ink()
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt(settled { State.label(State.frame.sel.control) }, Type.roLabel.free(), ink)
            ReadoutLine(L, ink)
        }
    }
}

/** The number and its word on one baseline, or the number being typed with its caret and range. The ruler may use it in its band. */
@Composable
fun ReadoutLine(L: Layout, ink: androidx.compose.runtime.State<Color>) {
    val typing = Panel.typing
    val r = live { State.read(State.frame.sel.control) }
    NumberLine {
        Txt(typing?.text ?: r.num, Type.roNum.free(), T.ink)
        if (typing != null) {
            Box(Modifier.width(1.5.dp).height((16f * L.ts).dp).background(T.safe))
            Txt(if (typing.text.isEmpty()) typing.range else "", Type.roRange.free(), T.ink3)
        } else Txt(r.word, Type.roWord.free(), ink)
    }
}

/** Number, perhaps a caret, then the word 5 dp after it on one baseline; a word that does not fit drops out whole. */
@Composable
private fun NumberLine(content: @Composable () -> Unit) = ComposeLayout(content, Modifier.fillMaxWidth()) { list, c ->
    val free = Constraints()
    val num = list.first().measure(free)
    val caret = if (list.size > 2) list[1].measure(free) else null
    val word = list.last().measure(free)
    val gap = 5.dp.roundToPx()
    val head = num.width + if (caret != null) caret.width + 1.dp.roundToPx() else 0
    val fits = word.width > 0 && head + gap + word.width <= c.maxWidth
    val w = head + if (fits) gap + word.width else 0
    layout(c.maxWidth, num.height) {
        val x = (c.maxWidth - w) / 2
        num.place(x, 0)
        caret?.place(x + num.width + 1.dp.roundToPx(), (num.height - caret.height) / 2)
        if (fits) word.place(x + head + gap, num[FirstBaseline] - word[FirstBaseline])
    }
}

/**
 * Column weights of a row [room] dp wide for texts of these [widths] (dp): equal, as in the mockup, while every text has
 * 4 dp on both sides; on a narrow window each column is its text and an equal share of what is left.
 */
private fun shares(widths: List<Float>, room: Float): List<Float> {
    if (widths.max() + 8f <= room / widths.size) return widths.map { 1f }
    val spare = (room - widths.sum()) / widths.size
    return widths.map { maxOf(1f, it + spare) }
}

/** Measures one line in dp. */
@Composable
private fun rememberWidth(): (String, TextStyle) -> Float {
    val measurer = rememberTextMeasurer()
    val d = LocalDensity.current
    return remember(measurer, d) { { text, style -> measurer.measure(text, style, softWrap = false, maxLines = 1).size.width / d.density } }
}

// ---- «ручки»

@Composable
private fun CellsRow(L: Layout, modifier: Modifier) {
    val place = settled { State.place() }
    val width = rememberWidth()
    val slot = if (L.W < 360f) 52f else 56f                 // «Проба»
    val lead = if (L.W < 360f) 2f else 0f                  // the first text keeps its 4 dp to the edge at the larger text too
    val label = Type.cellLabel.bound()
    val value = Type.cellValue.bound()
    val film = settled { State.film().id }
    // both faces, every paper and every stop count, so that nothing moves while the finger works
    val weights = remember(place, film, label, value, width, L.W) {
        val need = place.cells.map { cell ->
            val names = listOfNotNull(cell.id, cell.face).map { width(State.label(it), label) }
            val papers = if (cell.id == "paper") UI.papersOf(State.film()).map { width(it.short, value) } else emptyList()
            val stops = listOfNotNull(cell.id, cell.face).mapNotNull { UI.scale(it, State.film()) }.filter { it.kind == "stops" }
                .flatMap { it.stops.orEmpty() }.map { width(it.name, value) }
            (names + papers + stops).max()
        }
        shares(need, minOf(L.W, L.cap) - slot - lead)
    }
    Row(modifier.height(L.cells.dp).padding(start = lead.dp)) {
        place.cells.forEachIndexed { i, cell ->
            key(cell.id) { CellBox(L, cell, if (place.note != null) Modifier.width(if (L.W < 360f) 72.dp else 96.dp) else Modifier.weight(weights[i])) }
        }
        place.note?.let {
            Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
                Txt(UI.t(it), Type.cellLabel.bound(), T.ink3, wrap = true)
            }
        }
        // the slot stays for controls without a test strip
        val proba = rememberPress()
        if (settled { UI.control(State.frame.sel.control, State.film())?.proba == true }) {
            Column(
                Modifier.width(slot.dp).fillMaxHeight().press(proba) { if (Proba.isOpen) Proba.close() else Proba.open() }.lift(L),
                Arrangement.spacedBy(3.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
            ) {
                val ink = proba.ink()
                Ico("proba", { ink.value })
                Txt(UI.t("cell.proba"), Type.cellLabel.bound(), ink)
            }
        } else Spacer(Modifier.width(slot.dp))
    }
}

/** In low cells the text sits 3 dp higher, clear of the two face dots. */
private fun Modifier.lift(L: Layout) = if (L.cells < 52f) padding(bottom = 6.dp) else this

@Composable
private fun RowScope.CellBox(L: Layout, cell: Cell, modifier: Modifier) {
    val p = rememberPress()
    val shown = settled { State.shown(cell.id) }
    val on = settled { State.frame.sel.control == State.shown(cell.id) }
    Box(
        modifier.fillMaxHeight()
            .press(p, selected = on,
                hold = { State.shown(cell.id).let { if (it == "film") Stage.hold("was", felt = true) else Stage.hold("control", it, felt = true) } },
                release = { Stage.release() }) { State.pick(cell.id) }
            .drawBehind { if (on) drawRect(T.ink, Offset(size.width / 2 - 6.dp.toPx(), 0f), Size(12.dp.toPx(), 2.dp.toPx())) },
        contentAlignment = Alignment.Center,
    ) {
        val ink = p.ink(if (on) T.ink else T.ink2)
        Column(Modifier.lift(L), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt(settled(shown) { State.label(shown) }, Type.cellLabel.bound(), ink)
            LiveTxt(shown, Type.cellValue.bound(), ink) { State.cell(shown) }
        }
        if (settled(shown) { State.isModified(shown) }) {
            val low = L.cells < 52f
            Dot(Modifier.align(Alignment.TopEnd).padding(top = if (low) 4.dp else 6.dp, end = if (low) 2.dp else 6.dp))
        }
        if (cell.face != null) {
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp), Arrangement.spacedBy(4.dp)) {
                Dot(color = if (shown == cell.id) T.ink2 else T.tick)
                Dot(color = if (shown != cell.id) T.ink2 else T.tick)
            }
        }
    }
}

// ---- «места»

@Composable
private fun RailRow(L: Layout, modifier: Modifier) {
    val places = settled { State.places() }
    val open = settled { State.frame.sel.place }
    val width = rememberWidth()
    val bold = Type.railOn.bound()
    val weights = remember(places, bold, width, L.W) { shares(places.map { width(it.label, bold) }, minOf(L.W, L.cap)) }
    Row(modifier.height(L.rail.dp)) {
        places.forEachIndexed { i, place -> key(place.id) {
            val p = rememberPress()
            val on = place.id == open
            // at «Оригинал» the others wait for a film: pale, and a tap says so
            val waits = place.waits
            Box(
                Modifier.weight(weights[i]).fillMaxHeight().press(p, selected = on,
                    // the frame without this place's corrections; «Плёнка» shows the original
                    hold = if (waits) null else ({ if (place.id == "film") Stage.hold("was", felt = true) else Stage.hold("place", place.id, felt = true) }),
                    release = { Stage.release() }) { if (waits) Edge.note(UI.t("none.first")) else State.select(place.id) },
                contentAlignment = Alignment.Center,
            ) {
                Txt(place.label, if (on) Type.railOn.bound() else Type.rail.bound(), p.ink(if (on) T.ink else T.ink2, waits))
                if (settled { State.placeModified(place.id) }) Dot(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
            }
        } }
    }
}
