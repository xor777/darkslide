package app.darkslide.views

import android.hardware.display.DisplayManager
import android.util.Log
import android.view.Display
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.darkslide.core.UI
import app.darkslide.core.t
import app.darkslide.feel.Feel
import app.darkslide.feel.Signal
import app.darkslide.feel.Weight
import app.darkslide.roll.Access
import app.darkslide.roll.Block
import app.darkslide.roll.Roll
import app.darkslide.roll.day
import app.darkslide.shell.Debug
import app.darkslide.shell.Fonts
import app.darkslide.shell.Page
import app.darkslide.shell.Pointers
import app.darkslide.shell.Role
import app.darkslide.shell.Shell
import app.darkslide.shell.T
import app.darkslide.shell.Type
import app.darkslide.shell.hit
import app.darkslide.shell.main
import app.darkslide.shell.solid
import app.darkslide.stage.fading
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * The time tape of «Кадры»: a handle at the right edge that stands where the list stands in its length. It comes with a
 * scroll and goes soon after. Taken, it moves the list, names the month beside it and marks the months and years along
 * its way. Only the handle takes touches.
 */
internal object TimeTape {
    /** The handle, dp. */
    private const val WIDE = 18f
    private const val HIGH = 44f
    /** What takes the finger. */
    private const val HAND_W = 44f
    private const val HAND_H = 56f
    /** From the right edge: the ticks, where the digits end, where the plate ends, where the veil begins. */
    private const val MONTH = 6f
    private const val YEAR = 12f
    private const val DIGITS = 22f
    private const val PLATE = 54f
    private const val VEIL = 76f
    /** Digits closer than this are left out. */
    private const val APART = 16f
    /** An end that was met answers again when the handle has been so far away. */
    private const val AWAY = 6f
    private const val STAYS = 1200L
    private const val FADE = 150
    /** A finger that means to stand still trembles by a px or two, and on a long roll a px is a third of a screen: the handle follows it with this much slack. */
    private const val SLACK = 1f
    /** So long a frame that comes while the handle is held must stay before the system is asked for its picture. */
    private const val LINGER = 90L

    private val YEARS = Role(Fonts.mono, 400, 10f, 12f)

    /** The list as it is laid out, and the way of the handle's middle along it, px of the list's room. */
    private class Course(val items: List<Kadry.Item>, val length: Length, val said: List<Said>, val top: Float, val way: Float, density: Float) {
        val marks = marks(length, said)
        val digits = digits(marks, way, APART * density)
        fun y(place: Float) = top + place * way
    }
    private var course: Course? = null

    /** The handle is in the hand. This and the three below are Compose state. */
    var held by mutableStateOf(false)
        private set
    private var seen by mutableStateOf(false)
    /** Where a held handle stands. */
    private var place by mutableFloatStateOf(0f)
    /** The words of the plate; they stay while it fades. */
    private var said by mutableStateOf<Said?>(null)

    /** The finger is so far below the middle of the handle, px. */
    private var grab = 0f
    /** Where the finger counts as standing: it follows the finger with [SLACK]. */
    private var felt = 0f
    /** The end the handle has come to and not left yet: 0 or 1; −1: none. */
    private var end = -1
    /** How the screen stood when the handle was taken. */
    private var turn = 0
    private fun turned() = Shell.app.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0

    private fun where(c: Course) = if (held) place else Kadry.list.run { c.length.place(firstVisibleItemIndex, firstVisibleItemScrollOffset) }
    /** What stands beside the handle. Within a screen of an end that is not what the head of the sheet names: the ends of the roll are named at the ends of the way. */
    private fun says(c: Course) = c.said.getOrNull(c.length.beside(place))

    // ---- The hand: [y] is px of the list's room

    private fun take(y: Float) {
        val c = course ?: return
        place = where(c)
        felt = y
        grab = y - c.y(place)
        end = if (place == 0f) 0 else if (place == 1f) 1 else -1
        turn = turned()
        Kadry.list.run { Kadry.stand(firstVisibleItemIndex, firstVisibleItemScrollOffset) }          // a fling ends here
        said = says(c)
        held = true
        Feel.play(Signal.TOOTH)
    }

    private fun move(y: Float) {
        val c = course ?: return
        // the phone was turned or the roll is another one, and that is not laid out yet; a half turn lays nothing out anew and leaves the finger elsewhere
        if (c.items !== Kadry.items() || turned() != turn) return drop()
        val slack = SLACK * Page.layout.density
        felt = felt.coerceIn(y - slack, y + slack)
        val to = ((felt - grab - c.top) / c.way).coerceIn(0f, 1f)
        if (!held || to == place) return
        place = to
        Kadry.stand(c.length.item(to), c.length.offset(to))
        val was = said
        said = says(c)
        val met = if (to == 0f) 0 else if (to == 1f) 1 else -1
        val wall = met >= 0 && met != end
        if (met >= 0) end = met else if (minOf(to, 1 - to) * c.way >= AWAY * Page.layout.density) end = -1
        if (wall) Feel.play(Signal.WALL)
        else if (said != was) Feel.play(Signal.TOOTH, if (said?.year != was?.year) Weight.FULL else Weight.LIGHT)
    }

    private fun drop() { held = false }

    /** The list is another one, or lies otherwise: a held handle lets go. */
    private fun laid(c: Course?) { drop(); course = c }

    /** Before the system is asked for the picture of a frame: while the handle is held most frames leave at once, and theirs is not asked for. */
    suspend fun linger() { if (held) delay(LINGER) }

    /** One finger, the first on the handle and the only one on the page. The handle goes with it, so its place is asked of [at]. */
    private fun Modifier.hand(at: () -> LayoutCoordinates?): Modifier = pointerInput(Unit) {
        var id: PointerId? = null
        fun y(p: Offset) = at()?.takeIf { it.isAttached }?.let { it.positionInParent().y + p.y }
        try {
            awaitPointerEventScope {
                while (true) for (c in awaitPointerEvent().changes) {
                    if (c.changedToDownIgnoreConsumed()) {
                        if (id == null && Pointers.n == 1) { id = c.id; y(c.position)?.let { Feel.during(c.uptimeMillis) { take(it) } } }
                    } else if (c.id == id) {
                        // the list stays where it is: the last place of a lifting finger is not that of its last move, and a px of it is half a row
                        if (c.changedToUpIgnoreConsumed()) { id = null; drop() }
                        else y(c.position)?.let { Feel.during(c.uptimeMillis) { move(it) } }
                    }
                    c.consume()
                }
            }
        } finally { drop() }
    }

    // ---- The drawing

    /** Over the list, in its room; [items]: what the list shows. */
    @Composable
    fun Layer(items: List<Kadry.Item>) {
        val L = Page.layout
        val list = Kadry.list
        val room by remember { derivedStateOf { list.layoutInfo.viewportSize.height } }
        val access = Roll.access
        val c = remember(items, L, room, access) { course(items, room, access) }
        DisposableEffect(c) { laid(c); onDispose { laid(null) } }
        val free = c != null && Kadry.on && Kadry.flight == null && Kadry.held == null
        val busy = held || list.isScrollInProgress
        LaunchedEffect(free, busy) { if (!free) seen = false else if (busy) seen = true else if (seen) { delay(STAYS); seen = false } }
        val up = free && (seen || held)
        val shown = fading(up, FADE)
        val open = fading(up && held, FADE)
        if (c == null || Kadry.flight != null) return

        val measurer = rememberTextMeasurer(0)
        val head = Type.head.bound()
        val film = KadryView.FILM.bound()
        val plate = said?.let { s -> remember(s, head, film, L.density) { measurer.measure(s.text, if (s.film) film else head, softWrap = false, maxLines = 1) } }
        val years = YEARS.fixed()
        val digits = remember(c, years) { c.digits.map { measurer.measure("${it.year}", years, softWrap = false, maxLines = 1) } }
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = open.value }) {
            if (open.value == 0f) return@Canvas
            scale(c, digits)
            if (plate != null) plate(plate, c.y(where(c)))
        }
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }) { if (shown.value > 0f) handle(c.y(where(c)), open.value > 0f) }
        if (!up) return
        if (held) Box(Modifier.fillMaxSize().solid())                // a second finger does not move the list
        val at = remember { arrayOfNulls<LayoutCoordinates>(1) }
        Box(Modifier.offset { IntOffset(((L.W - HAND_W) * density).roundToInt(), (c.y(where(c)) - HAND_H * density / 2).roundToInt()) }
            .size(HAND_W.dp, HAND_H.dp).onPlaced { at[0] = it }.systemGestureExclusion().hit().hand { at[0] })
    }

    /** Null: the list is too short for a tape. */
    private fun course(items: List<Kadry.Item>, room: Int, access: Access): Course? {
        val d = Page.layout.density
        fun px(dp: Float) = (dp * d).roundToInt()
        val length = Length(IntArray(items.size) { i -> when (val it = items[i]) {
            is Kadry.Head -> px(Kadry.HEAD)
            is Kadry.Row -> it.line.height + px(Kadry.EDGE)
            Kadry.Foot -> px(if (access == Access.NONE) KadryView.QUIET else KadryView.END)
        } }, room)
        if (room < 2 * HAND_H * d || length.total < 3 * room) return null           // no way for the handle worth the name, or too short a list to need one
        val names = HashMap<Block?, Said>()
        val last = Roll.sight.blocks.lastOrNull()
        val said = items.map { item -> names.getOrPut(if (item === Kadry.Foot) last else item.block, { said(if (item === Kadry.Foot) last else item.block) }) }
        return Course(items, length, said, HAND_H * d / 2, room - HAND_H * d, d)
    }
    private fun said(b: Block?): Said =
        if (b == null) Said(UI.t("roll.demo")) else if (b.film != null) Said(KadryView.film(b.film), film = true) else month(day(b.from, ZoneId.systemDefault()))

    private fun DrawScope.px(dp: Float) = (dp * density).roundToInt().toFloat()
    private val DrawScope.one get() = maxOf(1f, px(1f))

    /** The months and the years along the way of the handle's middle, like the marks of the ruler, on a veil. */
    private fun DrawScope.scale(c: Course, digits: List<TextLayoutResult>) {
        val from = size.width - px(VEIL)
        drawRect(Brush.horizontalGradient(0f to Color.Transparent, .4f to T.field.copy(alpha = .82f), 1f to T.field.copy(alpha = .94f), startX = from, endX = size.width),
            Offset(from, 0f), Size(px(VEIL), size.height))
        fun y(m: Mark) = c.y(m.at).roundToInt().toFloat()
        for (m in c.marks) {
            val long = px(if (m.year != null) YEAR else MONTH)
            drawRect(if (m.year != null) T.ink2 else T.ink3, Offset(size.width - long, y(m) - (one / 2).toInt()), Size(long, one))
        }
        c.digits.forEachIndexed { i, m -> digits[i].let { drawText(it, T.ink2, Offset(size.width - px(DIGITS) - it.size.width, y(m) - (it.size.height / 2f).roundToInt())) } }
    }

    /** The words of the head, in a plate beside the handle whose middle is at [y]. */
    private fun DrawScope.plate(words: TextLayoutResult, y: Float) {
        val w = words.size.width + 2 * px(10f)
        val h = words.size.height + 2 * px(7f)
        val at = Offset(size.width - px(PLATE) - w, (y - h / 2).roundToInt().toFloat().coerceIn(0f, size.height - h))
        drawRoundRect(T.tick, at, Size(w, h), CornerRadius(px(2f)))
        drawRoundRect(T.raise, at + Offset(one, one), Size(w - 2 * one, h - 2 * one), CornerRadius(px(1f)))
        drawText(words, T.ink, at + Offset(px(10f), px(7f)))
    }

    private val tab = Path()
    /** A tab at the edge with a piece of the ruler on it; [on]: its middle line is the hairline. */
    private fun DrawScope.handle(y: Float, on: Boolean) {
        val w = px(WIDE)
        val h = px(HIGH)
        val x = size.width - w
        val top = (y - h / 2).roundToInt().toFloat()
        fun tab(color: Color, by: Float) {
            tab.rewind()
            val r = CornerRadius(px(2f) - by)
            tab.addRoundRect(RoundRect(x + by, top + by, size.width, top + h - by, r, CornerRadius.Zero, CornerRadius.Zero, r))
            drawPath(tab, color)
        }
        tab(T.tick, 0f)
        tab(T.raise, one)
        val middle = y.roundToInt().toFloat()
        for (i in intArrayOf(-1, 1)) drawRect(T.ink3, Offset(size.width - px(MONTH), middle + i * px(6f) - (one / 2).toInt()), Size(px(MONTH), one))
        val thick = if (on) maxOf(1f, px(1.5f)) else one
        val long = if (on) w - one else px(YEAR)
        drawRect(if (on) T.safe else T.ink2, Offset(size.width - long, middle - (thick / 2).toInt()), Size(long, thick))
    }

    // ---- Tests

    internal fun init() {
        // tape: one line to the log · tape to <0..1>: a finger takes the handle, drags it there and lifts, or goes on, if it holds it · tape take · tape drop
        Debug.on("tape") { a ->
            val c = course
            when (a.firstOrNull()) {
                "take" -> c?.let { take(it.y(where(it))) }
                "drop" -> drop()
                "to" -> if (c != null) {
                    val mine = !held
                    if (mine) take(c.y(where(c)))
                    val from = c.y(place) + grab
                    val way = c.y(a[1].toFloat()) - c.y(place)
                    for (i in 1..STEPS) main.postDelayed({ move(from + way * i / STEPS); if (i == STEPS && mine) drop() }, i * 16L)
                }
                else -> Log.i("darkslide", "tape shown ${seen || held} held $held where ${c?.let { "%.4f".format(where(it)) }} says ${c?.let { says(it)?.text }}, plate ${said?.text}" +
                    " | length ${c?.length?.total} px in ${c?.length?.room} | months ${c?.marks?.size}, years ${c?.marks?.count { it.year != null }}, digits ${c?.digits?.map { it.year }}" +
                    " | list at ${Kadry.list.firstVisibleItemIndex} + ${Kadry.list.firstVisibleItemScrollOffset}, end ${!Kadry.list.canScrollForward}")
            }
        }
    }
    private const val STEPS = 20
}
