package app.darkslide.films

import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import app.darkslide.core.FilmLab
import app.darkslide.core.OwnToken
import app.darkslide.core.Recipe
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.has
import app.darkslide.core.t
import app.darkslide.shell.Edge
import app.darkslide.shell.Fonts
import app.darkslide.shell.Ico
import app.darkslide.shell.Layout
import app.darkslide.shell.Page
import app.darkslide.shell.Role
import app.darkslide.shell.Sheets
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.View
import app.darkslide.shell.ink
import app.darkslide.shell.main
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.settled
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * «Все плёнки» (spec 5.2, 5.3): the row «Свои», the films five across, a pinned footer; and «Этикетка» (5.4).
 * «Вернуть» runs the inverse of what raised it, never undo(): the own recipes are not part of a frame's
 * history.
 */
object FilmViews {
    private val ROWS = listOf("character", "goodFor", "careful", "pair", "grainNote", "haloNote", "tryIt", "honest")

    /** «Своя 3 удалена · Вернуть» in the footer: on the phone the edge line lies under the sheet. */
    private class Undo(val token: OwnToken?, val name: String) { var done = false }
    private var undo by mutableStateOf<Undo?>(null)
    private val undoOver = Runnable { undo = null }
    private var fromFilms = false                // the card was opened from the contact sheet (phone)

    fun init() {
        Sheets.register("films", View(head = false, scroll = false, pad = true, height = { room, L -> geometry(room, L).height },
            onClose = ::endUndo) { Films() })
        Sheets.register("label", View(head = false, scroll = false, pad = true, height = { room, _ -> room }, onClose = {
            // its close, a tap outside and Back bring the contact sheet back; another view in its place does not
            if (fromFilms) {
                fromFilms = false
                main.post { if (Sheets.name == null && !Page.layout.wide) Sheets.open("films") }
            }
        }) { Label() })
    }

    // ---- What both views share

    @Composable
    private fun FootButton(text: String, on: Boolean, modifier: Modifier = Modifier, tap: () -> Unit) {
        val p = rememberPress()
        // 84 dp as in the mockup; on a window narrower than 360 the name on the left needs the room
        Box(modifier.widthIn(min = if (Page.layout.W < 360f) 70.dp else 84.dp).height(48.dp).press(p, tap = tap).padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center) {
            Txt(text, Type.name.bound(), p.ink(if (on) T.ink else T.ink2))
        }
    }

    @Composable
    private fun CloseButton() {
        val p = rememberPress()
        Box(Modifier.size(48.dp).press(p, UI.t("sheet.close")) { Sheets.close() }, contentAlignment = Alignment.Center) {
            val ink = p.ink()
            Ico(if (Page.layout.wide) "back" else "close", { ink.value })
        }
    }

    // ---- «Все плёнки»

    /** Cell c, frame s, footer, and the height the sheet asks for, dp. */
    internal class Geometry(val c: Float, val s: Float, val foot: Float) { val height get() = 8 + 5 * (s + 20) + foot }

    internal fun geometry(room: Float, L: Layout): Geometry {
        val foot = foot(L)
        val c = floor(((if (L.wide) L.col else min(L.W, L.cap)) - 32) / 5)
        return Geometry(c, max(40f, min(96f, min(c, floor((room - 8 - foot) / 5) - 20))), foot)
    }
    private fun foot(L: Layout) = if (L.H < 700f) 48f else 56f

    private fun deleteOwn() {
        val entry = State.applied()
        val own = Lenta.own(entry) ?: return
        val u = Undo(State.deleteOwn(own.id), own.name)
        Edge.message(UI.t("own.deleted", "name" to own.name), UI.t("act.undo")) { restore(u) }
        endUndo()
        undo = u
        main.postDelayed(undoOver, 5000)
    }
    private fun endUndo() { main.removeCallbacks(undoOver); undo = null }
    private fun restore(u: Undo) {
        if (undo === u) endUndo()
        if (u.done) return
        u.done = true
        State.restoreOwn(u.token)
    }

    @Composable
    private fun ColumnScope.Films() {
        val L = Page.layout
        val g = geometry(Sheets.room(), L)
        val z = FrameSize(g.s, g.c, 0f, 2f, 0f, 14f, g.c + 4f)
        val button = remember { arrayOf(Rect.Zero, Rect.Zero) }          // the footer's first button and the view, in the window
        Column(Modifier.fillMaxWidth().weight(1f).onGloballyPositioned { button[1] = it.boundsInRoot() }.pointerInput(Unit) {
            // any touch but the one on «Вернуть» ends «… удалена · Вернуть» early
            awaitPointerEventScope {
                while (true) for (c in awaitPointerEvent(PointerEventPass.Initial).changes)
                    if (undo != null && c.changedToDownIgnoreConsumed() && !button[0].contains(c.position + button[1].topLeft)) endUndo()
            }
        }) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(top = if (L.wide) 8.dp else 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                OwnRow(g, z)
                var group: String? = null
                for (row in FilmLab.films.chunked(5)) Row(Modifier.width((5 * g.c + 16).dp).height((g.s + 20).dp), Arrangement.spacedBy(4.dp)) {
                    for (f in row) key(f.id) {
                        val tab = if (f.group != group && UI.has("films.tab." + f.group)) UI.t("films.tab." + f.group) else null
                        group = f.group
                        FilmFrame(f.id, z, rank = 1, tab = tab, tap = ::tapFrame)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(g.foot.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Foot(Modifier.onGloballyPositioned { button[0] = it.boundsInRoot() })
                if (!L.wide || Sheets.name != null) CloseButton()        // at rest in the column there is nothing to close
            }
        }
    }

    private fun tapFrame(entry: String, @Suppress("UNUSED_PARAMETER") was: Boolean) { Lenta.applied(entry) }

    @Composable
    private fun RowScope.Foot(first: Modifier) {
        val u = undo
        val entry = settled { State.applied() }
        val own = entry.startsWith("own:")
        // cut at its end, as in the mockup, should it ever be too long
        Column(Modifier.weight(1f).clipToBounds(), Arrangement.Center) {
            Txt(if (u != null) UI.t("own.deleted", "name" to u.name) else if (own) Lenta.name(entry) else "~ " + Lenta.name(entry), Type.name.bound(), T.ink)
            if (u == null) Txt(UI.t("films.motif"), Type.label.bound(), T.ink3)
        }
        if (u != null) {
            FootButton(UI.t("act.undo"), true, first) { restore(u); Edge.clear() }
        } else {
            FootButton(UI.t(if (own) "films.delete" else "win.about"), false) {
                if (State.applied().startsWith("own:")) deleteOwn()
                else { fromFilms = !Page.layout.wide; Sheets.open("label") }
            }
        }
    }

    @Composable
    private fun OwnRow(g: Geometry, z: FrameSize) {
        val list = settled { State.own() }
        val row = Modifier.width((5 * g.c + 16).dp).height((g.s + 20).dp)
        if (list.size > 4) {
            // the applied one stands fourth, so that the cell «Сохранить как свою» or the next frame shows after it
            fun first() = max(0, list.indexOfFirst { "own:" + it.id == State.applied() } - 3)
            val state = rememberLazyListState(first())
            LaunchedEffect(list) { if ("own:" in State.applied()) state.animateScrollToItem(first()) }
            LazyRow(row, state, horizontalArrangement = Arrangement.spacedBy(4.dp), flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start)) {
                items(list, key = { it.id }) { o -> OwnFrame(o.id, z, o === list.first()) }
                item(key = "save") { Save(g) }
            }
        } else Row(row, Arrangement.spacedBy(4.dp)) {
            for (o in list) key(o.id) { OwnFrame(o.id, z, o === list.first()) }
            Save(g)
            if (list.isEmpty()) Box(Modifier.weight(1f).fillMaxHeight().padding(start = 8.dp, end = 4.dp), contentAlignment = Alignment.CenterStart) {
                Txt(UI.t("films.empty"), Type.label.free(), T.ink3, wrap = true)
            }
        }
    }

    @Composable
    private fun OwnFrame(id: Int, z: FrameSize, first: Boolean) =
        FilmFrame("own:$id", z, rank = 1, tab = if (first) UI.t("films.tab.own") else null, tap = ::tapFrame)

    /** «Сохранить как свою». */
    @Composable
    private fun Save(g: Geometry) {
        val p = rememberPress()
        val words = UI.t("films.save").split(" ", limit = 2)
        val style = remember(g.c) { Role(Fonts.text, 500, min(12f, (g.c - 6f) / 5f), 14f, tracking = if (g.c < 76f) -.03f else 0f) }.fixed()
        Column(Modifier.size(g.c.dp, (g.s + 16).dp).border(1.dp, T.line).press(p, UI.t("films.save"), scroll = true) {
            Edge.note(UI.t("own.saved", "name" to State.saveOwn().name))
        }, Arrangement.Center, Alignment.CenterHorizontally) {
            val ink = p.ink()
            Ico("plus", { ink.value }, Modifier.padding(bottom = 2.dp))
            for (w in words) Txt(w, style, ink)
        }
    }

    // ---- «Этикетка»

    @Composable
    private fun ColumnScope.Label() {
        val L = Page.layout
        val film = settled { State.film() }
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 10.dp)) {
            Txt(film.name, Type.title.free(), T.ink, wrap = true)
            val group = "label.group." + film.group
            Txt(UI.t("label.facts", "iso" to film.iso, "group" to if (UI.has(group)) UI.t(group) else "").uppercase(),
                Type.code.free(), T.ink2, Modifier.padding(top = 6.dp), wrap = true)
            Txt(UI.t("label.motif"), Type.label.free(), T.ink3, Modifier.padding(top = 4.dp), wrap = true)
        }
        Spacer(Modifier.fillMaxWidth().height(1.dp).drawBehind { drawRect(T.line) })
        key(film.id) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                for (id in ROWS) LabelRow(L, id, film.label[id])
                LabelRow(L, "here", settled { Recipe.facts(State.frame).joinToString(" ") })
            }
        }
        Row(Modifier.fillMaxWidth().height(foot(L).dp).drawBehind { drawRect(T.line, size = Size(size.width, 1.dp.toPx())) }.padding(horizontal = 8.dp),
            Arrangement.End, Alignment.CenterVertically) {
            CloseButton()
        }
    }

    /** Only rows that have text. */
    @Composable
    private fun LabelRow(L: Layout, id: String, text: String?) {
        if (text.isNullOrEmpty() || text == "\u2026" || text == "...") return
        Row(Modifier.fillMaxWidth().padding(vertical = 9.dp)) {
            Txt(UI.t("label.$id"), Type.label.free(), T.ink3, Modifier.width((88 * L.ts).dp).padding(top = 3.dp), wrap = true)
            Txt(text, Type.body.free(), T.ink, Modifier.weight(1f), wrap = true)
        }
    }
}
