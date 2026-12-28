package app.darkslide.films

import android.os.SystemClock
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.darkslide.core.EngineLook
import app.darkslide.core.FilmLab
import app.darkslide.core.Own
import app.darkslide.core.PaperRecord
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.curvePath
import app.darkslide.core.has
import app.darkslide.core.papersOf
import app.darkslide.core.t
import app.darkslide.feel.Signal
import app.darkslide.roll.Loaded
import app.darkslide.shell.Debug
import app.darkslide.shell.Ease
import app.darkslide.shell.Edge
import app.darkslide.shell.Ico
import app.darkslide.shell.Layout
import app.darkslide.shell.Page
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.ink
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.settled
import app.darkslide.shell.solid
import kotlin.math.max
import kotlin.math.min

/** Where the frames of the strip stand, px: [side] a frame, [gap] after it, [wide] after the last frame of a kind, [first] after that of the first kind. */
internal class Places(private val kinds: List<String>, private val side: Int, private val gap: Int, private val wide: Int, private val first: Int = wide) {
    fun gapAfter(i: Int) = if (i >= kinds.size - 1) 0 else if (kinds[i] == kinds[i + 1]) gap else if (kinds[i] == kinds[0]) first else wide
    fun left(i: Int): Int = (0 until i).sumOf { side + gapAfter(it) }
    /** From the first frame's left edge to the last one's right edge. */
    val length get() = if (kinds.isEmpty()) 0 else left(kinds.size - 1) + side
    /** The scroll nearest to [scroll] that shows frame [i] whole in a strip [view] px wide. */
    fun show(i: Int, scroll: Int, view: Int): Int {
        if (i !in kinds.indices) return scroll
        val x = left(i)
        // up to a gap beyond the view it is still seen whole: the strip's side margins are wider than that
        if (x >= scroll - gap && x + side <= scroll + view + gap) return scroll
        return min(x, max(scroll, x + side - view)).coerceIn(0, max(0, length - view))
    }
    /** Frame and offset of a scroll position, as a LazyListState wants them. */
    fun at(scroll: Int): Pair<Int, Int> {
        var i = 0
        while (i < kinds.size - 1 && left(i + 1) <= scroll) i++
        return i to scroll - left(i)
    }
}

/**
 * The strip «лента» and the paper tiles (js/lenta.js; the strip's list is native). The strip holds every look: «Оригинал»
 * and «Прошлая» (native only: the recipe changed by hand last, roll/Loaded.kt), the own recipes with the plus that saves
 * one, then all films in catalogue order, a wider gap where the kind changes. Applying a look never reorders it: the mark moves. It scrolls just enough to show the applied look when the place is entered and when the look changed from
 * outside the strip; a tap on the strip itself never moves it.
 *
 * A touch that stops a gliding strip presses nothing: Compose's scroller consumes that "down" before the frames hear it.
 */
object Lenta {
    /** The cell «Прошлая» and the plus: they stand on the strip and are no looks of their own, so the mark never comes to them. */
    internal const val LAST = "last"
    internal const val PLUS = "plus"

    /** The looks a step of the finger or of a key goes over, in order. */
    internal var list by mutableStateOf<List<String>>(emptyList())
        private set
    /** Everything that stands on the strip. */
    private var cells by mutableStateOf<List<String>>(emptyList())
    private var reveal by mutableIntStateOf(0)   // counts the changes from outside: the strip then shows the applied look
    private var at = 0 to 0                      // where the strip stood when it left the screen
    private var marked = ""
    private var self = false                     // a film change of the strip's own: it stays where it is
    private var appliedAt = -10_000L
    private var appliedCount = 0

    fun init() {
        follow()
        for (type in listOf("frame", "look", "own", "commit", "history")) UI.on(type) { follow() }
        Debug.on("step") { a -> stepFilm(a.firstOrNull()?.toInt() ?: 1) }
        // look save, look delete <n>: the own recipes
        Debug.on("look") { a -> if (a[0] == "save") saveOwn() else State.deleteOwn(a[1].toInt()) }
    }

    /** Reads the own recipes and the applied look again. */
    private fun follow() {
        val own = State.own().map { "own:" + it.id }
        val films = FilmLab.films.map { it.id }
        val now = listOf(UI.NONE) + own + films
        if (now != list) { cells = listOf(UI.NONE, LAST) + own + PLUS + films; list = now }
        val applied = State.applied()
        if (applied == marked) return
        marked = applied
        if (!self) reveal++
    }

    private fun kind(entry: String): String = when {
        entry == UI.NONE || entry == LAST -> LAST
        entry == PLUS || entry.startsWith("own:") -> "own"
        else -> FilmLab.filmById(entry)?.group.orEmpty()
    }

    // ---- Looks by their entry

    internal fun own(entry: String): Own? = if (entry.startsWith("own:")) entry.substring(4).toIntOrNull()?.let { State.ownById(it) } else null
    /** The short name of a look. */
    fun name(entry: String): String = if (entry == LAST) UI.t("strip.last") else own(entry)?.name ?: UI.filmOf(entry)?.short.orEmpty()
    internal fun fullName(entry: String): String = if (entry == LAST) UI.t("strip.last") else own(entry)?.name ?: UI.filmOf(entry)?.name.orEmpty()
    /** What the frame in hand would look like through it. */
    internal fun look(entry: String): EngineLook? = if (entry == LAST) State.lookForRecipe(Loaded.frame) else State.lookFor(entry)

    /** «Сохранить как свою» of the sheet and the plus of the strip; at «Оригинал» there is nothing to save. */
    fun saveOwn() { State.saveOwn()?.let { Edge.note(UI.t("own.saved", "name" to it.name)) } }

    /** Applies a look as the user's own action: one step, and after the first one the hint «peek». */
    fun applied(entry: String) = apply(entry, false)

    // [own]: the tap was on the strip itself, which then stays where it is
    private fun apply(entry: String, own: Boolean): Boolean {
        if (State.applied() == entry) return false
        self = own
        val step = try { if (entry == LAST) State.applyRecipe(Loaded.frame, UI.t("strip.last")) else State.applyFilm(entry) } finally { self = false }
        if (step == null) return false
        appliedAt = SystemClock.uptimeMillis()
        appliedCount++
        if (appliedCount == 1) Edge.hint("peek")
        return true
    }

    private fun tap(entry: String, was: Boolean) {
        if (State.applied() != entry) { apply(entry, true); return }
        // only a frame that was the applied one before this press, and not the second tap of a double tap
        if (was && SystemClock.uptimeMillis() - appliedAt >= 400) State.select("film", "strength")
    }

    /** Applies the previous (−1) or the next (+1) look of the strip; false at its ends. */
    fun stepFilm(dir: Int): Boolean {
        val next = list.getOrNull(list.indexOf(State.applied()) + dir) ?: return false
        if (State.applyFilm(next) == null) return false
        appliedAt = SystemClock.uptimeMillis()
        return true
    }

    /**
     * The softer (−1) or the harder (+1) paper. What the hand meets there: the film's usual paper, an end of the row (also
     * when there was no paper to go on to), or just the next one.
     */
    fun stepPaper(dir: Int): Signal {
        val list = UI.papersOf(State.film())
        val i = list.indexOfFirst { it.id == State.paper()?.id }
        val next = if (i >= 0) list.getOrNull(i + dir) else null
        if (next == null || State.setPaper(next.id) == null) return Signal.WALL
        return if (next.id == State.film().paper) Signal.NOTCH else if (i + 2 * dir !in list.indices) Signal.WALL else Signal.TOOTH
    }

    // ---- The strip

    /** Frames for a box [h] dp high: the mockup's 96 and 84 where they fit, less in the phone's low rows. */
    internal fun size(h: Float): FrameSize = when {
        h >= 124f -> FrameSize(96f, 96f, 8f, 4f, 1f, 16f, 102f)
        h >= 106f -> FrameSize(84f, 84f, 4f, 2f, 0f, 16f, 90f)
        else -> max(40f, h - 20f).let { FrameSize(it, it, 2f, 2f, 0f, 15f, it + 6f) }
    }

    internal const val GAP = 6f
    /** With these a window of 320 dp shows four whole frames at rest and nothing of a fifth, however many own recipes there are. */
    internal const val WIDE = 12f
    internal const val FIRST = 14f
    private const val EDGE = 24f

    /** Fills the box it is given: L.cap wide at most, 84 to 136 dp high. */
    @Composable
    fun Strip(L: Layout) = BoxWithConstraints(Modifier.fillMaxSize()) {
        val z = size(maxHeight.value)
        val now = cells
        val density = LocalDensity.current
        val view = with(density) { constraints.maxWidth - 2 * EDGE.dp.roundToPx() }
        val places = remember(now, z, density) {
            with(density) { Places(now.map(::kind), z.side.dp.roundToPx(), GAP.dp.roundToPx(), WIDE.dp.roundToPx(), FIRST.dp.roundToPx()) }
        }
        val state = remember {
            val (i, dx) = places.at(places.show(now.indexOf(State.applied()), places.left(at.first) + at.second, view))
            LazyListState(i, dx)
        }
        DisposableEffect(state) { onDispose { at = state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset } }
        LaunchedEffect(reveal, view) {
            withFrameNanos { }                   // a new list is measured first: the scroll position is told in its frames
            val from = places.left(state.firstVisibleItemIndex) + state.firstVisibleItemScrollOffset
            val to = places.show(now.indexOf(State.applied()), from, view)
            var x = from.toFloat()
            // moved by hand, not by a scroll of the list: that one would swallow a tap that comes meanwhile
            if (to != from) animate(x, to.toFloat(), animationSpec = tween(Ease.PAD, easing = Ease.std)) { v, _ ->
                if (!state.isScrollInProgress) state.dispatchRawDelta(v - x)
                x = v
            }
        }
        LazyRow(Modifier.fillMaxSize(), state, PaddingValues(horizontal = EDGE.dp),
            flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start)) {
            itemsIndexed(now, key = { _, e -> e }) { i, entry ->
                Row {
                    if (entry == PLUS) PlusFrame(z) else FilmFrame(entry, z, rank = 0, tap = ::tap)
                    Spacer(Modifier.width(with(density) { places.gapAfter(i).toDp() }))
                }
            }
        }
        // the system's back gesture starts here: nothing is pressed or dragged at the side edges
        Box(Modifier.align(Alignment.CenterStart).width(EDGE.dp).fillMaxHeight().solid())
        Box(Modifier.align(Alignment.CenterEnd).width(EDGE.dp).fillMaxHeight().solid())
    }

    // ---- Paper tiles

    private const val TILE = 148f
    private const val PITCH = TILE + 6f

    /** Between «−» and «+» while «Бумага» is selected; the chosen tile comes to the middle. */
    @Composable
    fun Tiles(L: Layout) = BoxWithConstraints(Modifier.fillMaxSize()) {
        val list = settled { UI.papersOf(State.film()) }
        val usual = settled { State.film().paper }
        val now = settled { State.paper()?.id }
        val chosen = list.indexOfFirst { it.id == now }
        val state = remember(list) { LazyListState(max(0, chosen)) }
        LaunchedEffect(state, chosen) {
            if (chosen < 0) return@LaunchedEffect
            val px = PITCH * L.density
            val from = state.firstVisibleItemIndex * px + state.firstVisibleItemScrollOffset
            var x = from
            // moved by hand, not by a scroll of the list: that one would swallow a tap that comes meanwhile
            if (from != chosen * px) animate(from, chosen * px, animationSpec = tween(Ease.PAD, easing = Ease.std)) { v, _ -> state.dispatchRawDelta(v - x); x = v }
        }
        val side = max(0f, (maxWidth.value - TILE) / 2)
        LazyRow(Modifier.fillMaxSize(), state, PaddingValues(horizontal = side.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically, flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Center)) {
            itemsIndexed(list, key = { _, p -> p.id }) { rank, paper ->
                Tile(paper, rank, max(2, list.size), paper.id == now, paper.id == usual, if (this@BoxWithConstraints.maxHeight.value >= 76f) 64f else 52f)
            }
        }
    }

    @Composable
    private fun Tile(paper: PaperRecord, rank: Int, n: Int, on: Boolean, usual: Boolean, height: Float) {
        val p = rememberPress()
        val quiet = if (on) Color(0xFF868686) else T.ink3              // 4,7:1 on the raised ground
        val curve = remember(rank, n) { PathParser().parsePathString(UI.curvePath(rank, n)).toPath() }
        Box(
            Modifier.size(TILE.dp, height.dp).press(p, selected = on, scroll = true) { State.setPaper(paper.id) }
                .drawBehind { if (on) drawRect(T.raise) }.border(1.dp, T.line).padding(start = 9.dp, end = 9.dp, bottom = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            val ink = p.ink(if (on) T.ink else T.ink2)
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(if (height > 60f) 2.dp else 0.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt(paper.short, Type.name.bound(), ink, Modifier.weight(1f))
                    Box(Modifier.size(20.dp, 16.dp).drawBehind {
                        scale(density, density, Offset.Zero) { drawPath(curve, ink.value, style = Stroke(1.5f, cap = StrokeCap.Round)) }
                    })
                }
                if (UI.has("paper." + paper.id)) Txt(UI.t("paper." + paper.id), Type.label.at(min(Page.layout.ts, 1.1f)), quiet)
            }
            if (usual) Ico("notch", { quiet }, Modifier.align(Alignment.BottomCenter).offset(y = 1.dp))
        }
    }
}
