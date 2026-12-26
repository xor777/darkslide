package app.darkslide.views

import android.graphics.Bitmap
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.darkslide.core.FilmLab
import app.darkslide.core.UI
import app.darkslide.core.t
import app.darkslide.io.Io
import app.darkslide.roll.Access
import app.darkslide.roll.Block
import app.darkslide.roll.Roll
import app.darkslide.roll.Shot
import app.darkslide.roll.Slice
import app.darkslide.roll.edgeDate
import app.darkslide.roll.heading
import app.darkslide.shell.Ease
import app.darkslide.shell.Edge
import app.darkslide.shell.Fonts
import app.darkslide.shell.Ico
import app.darkslide.shell.Page
import app.darkslide.shell.Role
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.fadeEnd
import app.darkslide.shell.ink
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.settled
import app.darkslide.shell.solid
import app.darkslide.stage.Loop
import app.darkslide.stage.Stage
import java.time.ZoneId
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What «Кадры» looks like (views/Kadry.kt). */
internal object KadryView {
    private const val WAY = 220
    private const val FADE = 160
    /** A picture turns into the other one in this time: over before it lands, if that was at hand. */
    private const val TURN = 140
    /** So far under the head, dp, a heading gives its words to it. */
    private const val SWAP = 8f
    private val PAPER = Color(0xFFF4F1EA)

    /** Over the whole page. */
    @Composable
    fun Layer() {
        val f = Kadry.flight
        if (!Kadry.on && f == null) return
        LaunchedEffect(f) { if (f != null) try { fly(f) } finally { f.coming?.cancel() } }
        Box(Modifier.fillMaxSize().solid()) {
            Canvas(Modifier.fillMaxSize()) {
                // under the travelling picture the photo itself is out of sight; the rows of the editor come and go with the sheet
                if (f?.picture == null || f.photo == null || f.cellAt == null || f.cover < 1f) return@Canvas
                val e = Stage.free
                val d = density
                drawRect(T.field, Offset(e.left * d, e.top * d), Size(size.width - (e.left + e.right) * d, size.height - (e.top + e.bottom) * d))
            }
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (Kadry.flight == null) 1f else 1f - Kadry.share }) { Sheet() }
            if (f != null) Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = f.cover }) {
                val b = f.picture ?: return@Canvas
                val to = f.photo ?: return@Canvas
                val r = lerp(f.cellAt ?: return@Canvas, to, Kadry.share)
                val all = Rect(Offset.Zero, size)
                val e = Stage.free
                val stage = Rect(e.left * density, e.top * density, size.width - e.right * density, size.height - e.bottom * density)
                // an enlarged photo goes under the rows of the editor
                val seen = if (to.left >= stage.left - 1 && to.top >= stage.top - 1 && to.right <= stage.right + 1 && to.bottom <= stage.bottom + 1) all else lerp(all, stage, Kadry.share)
                clipRect(seen.left, seen.top, seen.right, seen.bottom) {
                    picture(b.asImageBitmap(), r.left, r.top, r.width, r.height)
                    f.other?.let { picture(it.asImageBitmap(), r.left, r.top, r.width, r.height, f.turned) }
                }
            }
        }
    }

    private suspend fun fly(f: Kadry.Flight) = coroutineScope {
        suspend fun glide(from: Float, to: Float, ms: Int, easing: Easing, set: (Float) -> Unit) {
            if (Loop.still) set(to) else AnimationState(from).animateTo(to, tween(ms, easing = easing)) { set(value) }
        }
        suspend fun way(to: Float, ms: Int) = glide(Kadry.share, to, ms, Ease.std) { Kadry.share = it }
        fun turn() = f.coming?.let { launch {
            val b = it.await() ?: return@launch
            f.other = b
            glide(0f, 1f, TURN, LinearEasing) { f.turned = it }
        } }
        if (f.out) {
            val turn = turn()
            way(1f, if (f.picture == null) FADE else WAY)
            // the picture stands in for the photo until that is there
            withTimeoutOrNull(1500) { snapshotFlow { Kadry.arrived }.first { it } ; if (f.picture != null) { Stage.sync(); Stage.drawn() } }
            if (turn != null) {
                if (f.other != null) turn.join()
                else { turn.cancel(); glide(1f, 0f, TURN, LinearEasing) { f.cover = it } }       // the photo brings the look
            }
        } else {
            val photo = async(start = CoroutineStart.UNDISPATCHED) { Kadry.photograph() }
            withFrameNanos { }
            withFrameNanos { }                                   // the list has been laid out
            f.cellAt = Kadry.rect(f.key)
            if (f.picture == null && f.cellAt != null && f.photo?.isEmpty == false) f.picture = withTimeoutOrNull(250) { photo.await() }
            val turn = turn()
            way(0f, if (f.picture == null) FADE else WAY)
            if (f.picture != null) withTimeoutOrNull(250) { turn?.join() }
            turn?.cancel()
        }
        if (Kadry.flight === f) { Kadry.flight = null; Kadry.share = 0f }
    }

    // ---- The screen

    @Composable
    private fun Sheet() {
        val L = Page.layout
        val sight = Roll.sight
        val items = remember(sight, L) { Kadry.items() }
        val empty = sight.list.isEmpty()
        // the first photos have come, or another access brought another list: to the newest ones
        val state = empty to Roll.read
        val before = remember { arrayOf(state) }
        LaunchedEffect(state) { if (before[0] != state && !empty) Kadry.aim(anew = true); before[0] = state }
        if (sight.slice == Slice.DONE) LaunchedEffect(Unit) { snapshotFlow { Roll.marks.mapValues { it.value.film } }.collect { if (Kadry.on) Roll.sift() } }
        Column(Modifier.fillMaxSize().background(T.field).padding(start = L.inset.left.dp, end = L.inset.right.dp)) {
            Top(items)
            Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
                // the finger that opened the menu moves nothing any more
                LazyColumn(Modifier.fillMaxSize(), Kadry.list, userScrollEnabled = Kadry.held == null) {
                    items(items, { it.key }, { it::class }) {
                        when (it) {
                            is Kadry.Head -> HeadLine(it)
                            is Kadry.Row -> Frames(it, sight.slice)
                            Kadry.Foot -> Foot(empty)
                        }
                    }
                }
                Menu()
                TimeTape.Layer(items)
            }
            if (empty && sight.slice != Slice.DONE) Box(Modifier.height(Kadry.WORDS.dp)) else Words(sight.slice)
            Box(Modifier.height(Kadry.foot(L).dp))
        }
    }

    /** The heading of the shoot in sight; under it what the app has to say. */
    @Composable
    private fun Top(items: List<Kadry.Item>) {
        val L = Page.layout
        val sight = Roll.sight
        val at by remember(items) { derivedStateOf {
            val s = Kadry.list
            items.getOrNull(headed(items, s.firstVisibleItemIndex, s.firstVisibleItemScrollOffset))
        } }
        val line = Edge.line?.takeIf { it !== Kadry.heard && it.grade != Edge.Grade.HINT }
        Row(Modifier.padding(top = L.inset.top.dp).fillMaxWidth().height(Kadry.TOP.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                if (sight.list.isEmpty()) Heading(UI.t(if (sight.slice == Slice.DONE) "roll.view.done" else "roll.title"), null)
                else if (at === Kadry.Foot) BlockName(sight.blocks.lastOrNull()) else BlockName(at?.block)
                // over photos the place of that line is kept: the heading stands still
                val slot = if (sight.slice != Slice.DONE && sight.list.isNotEmpty()) Modifier.height(14.dp).wrapContentHeight(unbounded = true) else Modifier
                if (line != null) Row(slot.press(rememberPress(), inert = line.grade < Edge.Grade.MESSAGE) { Edge.tap() }.padding(end = 12.dp).fadeEnd().semantics { liveRegion = LiveRegionMode.Polite }) {
                    for (part in line.parts) Txt(part.text.orEmpty(), Type.msg.fixed(), if (line.grade >= Edge.Grade.MESSAGE) T.ink else T.ink2)
                } else Box(slot)
            }
            if (line?.action != null) {
                val a = rememberPress()
                Box(Modifier.fillMaxHeight().widthIn(min = 88.dp).press(a) { Edge.act() }.padding(horizontal = 12.dp), contentAlignment = Alignment.CenterEnd) {
                    Txt(line.action, Type.msg.fixed(), T.ink, Modifier.drawBehind {
                        val y = 16.dp.toPx()
                        drawLine(T.ink, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    })
                }
            }
        }
    }

    @Composable
    private fun BlockName(b: Block?) {
        if (b == null) Heading(UI.t("roll.demo"), null)
        else if (b.film != null) Heading(film(b.film), b.shots.size, FILM)
        else Heading(remember(b, Kadry.today) { heading(b, Kadry.today, ZoneId.systemDefault()) { UI.t(it) } }, b.shots.size)
    }

    @Composable
    private fun Heading(text: String, count: Int?, role: Role = Type.head) {
        Row(Modifier.semantics(mergeDescendants = true) { heading() }, Arrangement.spacedBy(8.dp)) {
            Txt(text, role.bound(), T.ink, Modifier.alignByBaseline())
            if (count != null) Txt("$count", Type.value.bound(), T.ink3, Modifier.alignByBaseline())
        }
    }

    /** The item the head of the screen names, when the list stands [offset] px into its item [first]. A heading takes over as it comes under the head: it is never read twice, nor cut. */
    internal fun headed(items: List<Kadry.Item>, first: Int, offset: Int): Int =
        if (items.getOrNull(first) is Kadry.Head && offset < SWAP * Page.layout.density) first - 1 else min(first, items.size - 1)

    @Composable
    private fun HeadLine(h: Kadry.Head) =
        Box(Modifier.fillMaxWidth().height(Kadry.HEAD.dp).graphicsLayer {
            val first = Kadry.list.layoutInfo.visibleItemsInfo.firstOrNull()
            alpha = if (first?.key != h.key) 1f else (1f + first.offset / (SWAP * density)).coerceIn(0f, 1f)
        }.padding(start = 12.dp, bottom = 6.dp), contentAlignment = Alignment.BottomStart) { BlockName(h.block) }

    // ---- The frames

    @Composable
    private fun Frames(row: Kadry.Row, slice: Slice) {
        val edge = with(LocalDensity.current) { Kadry.EDGE.dp.roundToPx() }
        val line = row.line
        Layout({
            row.cells.forEachIndexed { i, c -> key(c.key) {
                if (c.key == Kadry.PLUS) Plus() else if (c.shot == null) Demo(c.key.removePrefix(Kadry.DEMO), line.w[i]) else Cell(c.shot, c.number, slice, line.w[i])
            } }
        }) { list, c ->
            val h = line.height + edge
            val placed = list.mapIndexed { i, m -> m.measure(Constraints.fixed(line.w[i], h)) }
            layout(c.maxWidth, h) { placed.forEachIndexed { i, p -> p.place(line.x[i], 0) } }
        }
    }

    @Composable
    private fun Cell(shot: Shot, number: Int, slice: Slice, wide: Int) {
        val p = rememberPress()
        val mark = Roll.marks[shot.key]
        val hand = settled { Kadry.handKey() } == shot.key
        // as it was shot, or as developed; the old picture stays until the new one is there; what waits for it leaves with the cell
        var picture by remember { mutableStateOf(Roll.ready(shot)) }
        LaunchedEffect(shot, mark == null, mark?.stamp) { Roll.picture(shot)?.let { picture = it } }
        val text = if (mark == null) "$number" else if (slice == Slice.DONE) edgeDate(shot.at, Kadry.today, ZoneId.systemDefault()) else FilmLab.filmById(mark.film)?.short?.uppercase() ?: "$number"
        Box(Modifier.press(p, shot.name, selected = hand, scroll = true, hold = { Kadry.hold(shot) }) { Kadry.go(shot) }
            .drawBehind { frame(picture, shot.key, mark?.printed == true, hand) }) {
            EdgeText(text, if (hand) T.safe else if (mark == null) T.ink3 else T.ink, wide, Modifier.align(Alignment.BottomStart))
        }
    }

    @Composable
    private fun Demo(id: String, wide: Int) {
        val p = rememberPress()
        val hand = settled { Kadry.handKey() } == Kadry.DEMO + id
        val text = settled { Demos.edge(id) }
        val developed = id in Demos.developed
        Box(Modifier.press(p, FilmLab.scenes.orEmpty().firstOrNull { it.id == id }?.name, selected = hand, scroll = true) { Kadry.demo(id) }
            .drawBehind { frame(Demos.picture(id), Kadry.DEMO + id, false, hand) }) {
            EdgeText(text, if (hand) T.safe else if (developed) T.ink else T.ink3, wide, Modifier.align(Alignment.BottomStart))
        }
    }

    /** A film's name over its frames, as its edge has it. */
    internal val FILM = Role(Fonts.mono, 500, 14f, 20f)
    internal fun film(id: String) = FilmLab.filmById(id)?.short.orEmpty().uppercase()

    // a film's name stands whole under a narrow frame too
    private val PRINTS = listOf(11f, 10f, 9f).map { Role(Fonts.mono, 400, it, 14f) }
    private const val ADVANCE = .6f

    /** [wide]: the frame's width, px. */
    @Composable
    private fun EdgeText(text: String, color: Color, wide: Int, modifier: Modifier) {
        val w = wide / Page.layout.density
        val role = PRINTS.firstOrNull { text.length * ADVANCE * it.size + 4 <= w } ?: PRINTS.last()
        val left = (w - text.length * ADVANCE * role.size - 1).coerceIn(0f, 4f)
        Txt(text, role.fixed(), color, modifier.padding(start = left.dp, bottom = 2.dp))
    }

    /** Photos come in here. */
    @Composable
    private fun Plus() {
        val p = rememberPress()
        val ink = p.ink()
        Box(Modifier.press(p, UI.t("roll.pick"), scroll = true) { Kadry.plus() }.padding(bottom = Kadry.EDGE.dp).border(1.dp, T.tick), contentAlignment = Alignment.Center) { Ico("plus", { ink.value }) }
    }

    private fun DrawScope.frame(b: Bitmap?, key: String, printed: Boolean, hand: Boolean) {
        val h = size.height - (Kadry.EDGE * density).roundToInt()
        // it is on its way: its place is empty
        val away = Kadry.flight.let { it != null && it.key == key && it.picture != null && it.cellAt != null }
        if (b == null || away) drawRect(T.raise, size = Size(size.width, h))
        else if (printed) {
            val m = (3 * density).roundToInt().toFloat()
            drawRect(PAPER, size = Size(size.width, h))
            picture(b.asImageBitmap(), m, m, size.width - 2 * m, h - 2 * m)
        } else {
            // a picture of other proportions than the gallery told of stands whole in its place
            val k = min(size.width / b.width, h / b.height)
            val w0 = b.width * k
            val h0 = b.height * k
            if (size.width - w0 < 4 * density && h - h0 < 4 * density) picture(b.asImageBitmap(), 0f, 0f, size.width, h)
            else { drawRect(T.raise, size = Size(size.width, h)); picture(b.asImageBitmap(), (size.width - w0) / 2, (h - h0) / 2, w0, h0) }
        }
        if (hand) drawRect(T.safe, Offset(0f, h + (1.5f * density).roundToInt()), Size(size.width, (1.5f * density).roundToInt().toFloat()))
    }

    private fun DrawScope.picture(b: ImageBitmap, x: Float, y: Float, w: Float, h: Float, alpha: Float = 1f) {
        val x0 = x.roundToInt()
        val y0 = y.roundToInt()
        drawImage(b, dstOffset = IntOffset(x0, y0), dstSize = IntSize((x + w).roundToInt() - x0, (y + h).roundToInt() - y0), alpha = alpha, filterQuality = FilterQuality.Medium)
    }

    // ---- Words and buttons

    @Composable
    private fun Words(now: Slice) {
        Row(Modifier.fillMaxWidth().height(Kadry.WORDS.dp).padding(horizontal = 12.dp), Arrangement.SpaceBetween) {
            for (s in Slice.entries) {
                val p = rememberPress()
                val on = s == now
                Box(Modifier.fillMaxHeight().press(p, selected = on) { Kadry.look(s) }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Txt(UI.t("roll.view." + s.word), if (on) Type.head.bound() else Type.word.bound(), p.ink(if (on) T.ink else T.ink2))
                }
            }
        }
    }

    /** What is under the last frame of a sheet with own photos, dp: the quiet button, or air. */
    internal const val QUIET = 48f
    internal const val END = 8f

    /** Under the last frame: without own photos what will be here and the door to them; with picked ones alone the door, quiet. */
    @Composable
    private fun Foot(empty: Boolean) {
        val access = Roll.access
        if (!empty) {
            if (access == Access.NONE) Quiet(UI.t("roll.all")) { Roll.ask() }
            else Box(Modifier.height(END.dp))
            return
        }
        if (Roll.read != access) return                          // the photos are being listed
        Column(Modifier.fillMaxWidth().padding(24.dp, 72.dp, 24.dp, 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            Txt(UI.t("roll.empty"), Type.word.free(), T.ink, Modifier.padding(bottom = 12.dp))
            if (access == Access.NONE && !Roll.refused) Plate(UI.t("roll.show"), Modifier.fillMaxWidth()) { Roll.ask() }
            else {
                Plate(UI.t("roll.pick"), Modifier.fillMaxWidth()) { Kadry.plus() }
                if (access == Access.NONE) Quiet(UI.t("roll.all")) { Roll.ask() }
            }
        }
    }

    @Composable
    private fun Quiet(text: String, tap: () -> Unit) {
        val p = rememberPress()
        Box(Modifier.fillMaxWidth().height(QUIET.dp).press(p, scroll = true, tap = tap), contentAlignment = Alignment.Center) { Txt(text, Type.word.free(), p.ink()) }
    }

    /** The one bright button of a screen. */
    @Composable
    private fun Plate(text: String, modifier: Modifier, tap: () -> Unit) {
        val p = rememberPress()
        Box(modifier.height(48.dp).press(p, scroll = true, tap = tap).background(if (p.down) T.ink2 else T.ink, RoundedCornerShape(2.dp)), contentAlignment = Alignment.Center) {
            Txt(text, Type.word.free(), T.field)
        }
    }

    /** What a hold on a frame offers, beside it. A tap elsewhere closes it and does nothing else. */
    @Composable
    private fun Menu() {
        val shot = Kadry.held ?: return
        val L = Page.layout
        val r = Kadry.rect(shot.key) ?: return
        val veil = rememberPress()
        Box(Modifier.fillMaxSize().press(veil, UI.t("sheet.close"), solo = false) { Kadry.held = null })
        val offers = remember(shot) { Kadry.offers(shot) }
        val top = r.top - (L.inset.top + Kadry.TOP) * L.density
        Column(Modifier.layoutBeside(r.left - L.inset.left * L.density, top, r.height + Kadry.EDGE * L.density).background(T.raise).border(1.dp, T.tick)) {
            for ((word, act) in offers) {
                val p = rememberPress()
                Box(Modifier.heightIn(min = 48.dp).press(p) { Kadry.held = null; act() }.padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                    Txt(UI.t(word), Type.word.free(), p.ink(T.ink))
                }
            }
        }
    }

    /** Under the frame that stands at [x], [y] and is [h] high, px, or over it where there is no room below; 8 dp from the sides. */
    private fun Modifier.layoutBeside(x: Float, y: Float, h: Float): Modifier = layout { m, c ->
        val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
        val side = 8.dp.roundToPx()
        val left = x.roundToInt().coerceIn(side, maxOf(side, c.maxWidth - p.width - side))
        val below = (y + h).roundToInt() + 4.dp.roundToPx()
        val top = if (below + p.height + side <= c.maxHeight) below else (y.roundToInt() - p.height - 4.dp.roundToPx()).coerceAtLeast(side)
        layout(c.maxWidth, c.maxHeight) { p.place(left, top) }
    }
}
