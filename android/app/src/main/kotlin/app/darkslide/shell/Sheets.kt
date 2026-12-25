package app.darkslide.shell

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.t
import kotlin.math.min

/** Bus event 'sheet': a view opened, closed (name null) or changed its height; h in dp, 0 in the column. */
data class SheetEvent(val name: String?, val h: Float, val pad: Boolean)

/**
 * A view of a sheet or of the column (the def of UI.sheets.register).
 * [title] copy id of the standard head; [head] false: the view draws its own top and closes itself with Sheets.close().
 * [scroll] true: the body scrolls as a whole; false: it is a column of the full height, scroll inside it yourself.
 * [pad] true: on the phone the photo is fitted above the sheet. [height] the height the whole view asks for on the
 * phone, dp, capped at the room; without it the sheet is as high as its content.
 * [body] is composed while the view is on screen; keep what must outlive it in your own object.
 */
class View(
    val title: String? = null,
    val head: Boolean = true,
    val scroll: Boolean = true,
    val pad: Boolean = false,
    val height: ((room: Float, layout: Layout) -> Float)? = null,
    val onOpen: () -> Unit = {},
    val onClose: () -> Unit = {},
    val body: @Composable ColumnScope.() -> Unit,
)

/** The host of the views (UI.sheets): one at a time; a bottom sheet on the phone, the middle of the column when wide. */
object Sheets {
    private val NAMES = listOf("frames", "films", "label", "recipe", "history", "more")
    private const val REST = "films"

    internal val views = HashMap<String, View>()
    /** The open view, or null. The resting «Все плёнки» of the column is not open. Compose state. */
    var name by mutableStateOf<String?>(null)
        private set
    /** The view on screen: name, a sheet still sliding out, «films» at rest in the column, or null. */
    var shown by mutableStateOf<String?>(null)
        private set
    /** No slide: a view reopened at boot. */
    internal var instant = false
        private set
    /** Counts the openings. */
    internal var turn by mutableIntStateOf(0)
        private set
    private var openedAt = -10_000L
    private var told: String? = null           // the view that has been told onOpen and not yet onClose
    private var measured = 0f
    private var said: SheetEvent? = null

    /** dp a view may take now. */
    fun room(): Float = Page.layout.room

    /** name: frames, films, label, recipe, history or more. Call it in your init(). */
    fun register(name: String, view: View) {
        require(name in NAMES) { "unknown view $name" }
        views[name] = view
    }

    fun open(want: String): Boolean {
        if (want !in views) return false
        if (name == want) return true
        val L = Page.layout
        if (L.wide && !L.low && want == REST) { close(); return true }
        name = want
        turn++
        openedAt = SystemClock.uptimeMillis()
        State.ui.view = want
        instant = !Shell.ready
        measured = 0f                          // announced when the view has been measured
        show(want)
        if (L.wide) announce()
        return true
    }

    fun close(): Boolean {
        if (name == null) return false
        name = null
        State.ui.view = null
        val L = Page.layout
        if (L.wide) show(resting(L)) else tell(null)     // on the phone it stays drawn while it slides out: left()
        announce()
        return true
    }

    fun toggle(want: String) { if (name == want) tapAway() else open(want) }

    /** A tap that closes. The second of two quick taps is not one: it was meant for the button that opened the view. */
    internal fun tapAway() { if (SystemClock.uptimeMillis() - openedAt >= 300) close() }

    private fun resting(L: Layout): String? = REST.takeIf { L.wide && !L.low && it in views }

    private fun show(next: String?) { shown = next; tell(next) }
    private fun tell(next: String?) {
        if (told == next) return
        views[told]?.onClose?.invoke()
        told = next
        views[next]?.onOpen?.invoke()
    }

    /** The sheet has slid out. */
    internal fun left() { if (name == null && !Page.layout.wide) shown = null }

    /** The sheet on screen measured itself, dp without the inset below. */
    internal fun measured(of: String, h: Float) {
        if (of != name || h == measured) return
        measured = h
        announce()
    }

    private fun announce() {
        val phone = !Page.layout.wide && name != null
        if (phone && measured == 0f) return
        val e = SheetEvent(name, if (phone) measured else 0f, phone && views[name]?.pad == true)
        if (e == said) return
        said = e
        UI.emit("sheet", e)
    }

    // Before the modules start listening: the sheet knows its place before the stage fits the photo.
    internal fun init() {
        UI.on("layout") { l ->
            l as Layout
            show(name ?: resting(l))
            if (l.wide) measured = 0f
            announce()
        }
        Back.on(10, { name != null }) { close() }
    }
    internal fun ready() {
        val view = State.ui.view
        if (view == null || !open(view)) show(resting(Page.layout))
    }
}

// ---- The phone's sheet

@Composable
internal fun BoxScope.PhoneSheet(L: Layout) {
    val shown = Sheets.shown ?: return
    val view = Sheets.views[shown] ?: return
    val open = Sheets.name != null
    val px = LocalDensity.current
    // the closing tap does nothing else: the catcher takes it whole
    if (open) {
        val p = rememberPress()
        Box(Modifier.fillMaxSize().press(p, UI.t("sheet.close"), solo = false) { Sheets.tapAway() })
    }
    val away = remember { Animatable(if (Sheets.instant) 0f else 1f) }
    LaunchedEffect(open) {
        if (open) away.animateTo(0f, tween(Ease.SHEET_IN, easing = Ease.std))
        else { away.animateTo(1f, tween(Ease.SHEET_OUT, easing = Ease.std)); Sheets.left() }
    }
    // one view replaces another: the top edge travels from where it was
    val last = remember { floatArrayOf(0f, 0f) }                     // [0] height now, [1] height of the view before
    val trip = remember(shown) { last[1] = last[0]; Animatable(if (last[0] > 0f) 1f else 0f) }
    LaunchedEffect(shown) { trip.animateTo(0f, tween(Ease.SHEET_IN, easing = Ease.std)) }

    val below = maxOf(L.inset.bottom, WindowInsets.ime.getBottom(px) / px.density)
    val room = min(L.room, L.H + L.inset.bottom - below - 48f)
    val fixed = view.height?.invoke(room, L)?.let { min(Math.round(it).toFloat(), room) }
    // onSizeChanged below is silent when the new view, or one reopened while it slid out, is as high as what was there
    LaunchedEffect(Sheets.turn) { if (open) { withFrameNanos {}; Sheets.measured(shown, last[0] / px.density - below) } }
    Column(
        Modifier.align(Alignment.BottomCenter).widthIn(max = L.cap.dp).fillMaxWidth()
            .graphicsLayer { translationY = away.value * size.height + trip.value * (size.height - last[1]) }
            .drawBehind {
                drawRect(T.raise, size = Size(size.width, size.height * 2))      // nothing shows under a shorter view
                drawRect(T.line, size = Size(size.width, 1.dp.toPx()))
            }
            .solid()
            .onSizeChanged { last[0] = it.height.toFloat(); Sheets.measured(shown, it.height / px.density - below) }
            .padding(top = 1.dp, bottom = below.dp)
            .then(if (fixed != null) Modifier.height((fixed - 1f).dp) else Modifier.heightIn(max = (room - 1f).dp)),
    ) { key(shown) { ViewBody(view, 44f, "close", fill = fixed != null) } }
}

/** The middle of the column; in the low layout an open view covers the whole column. */
@Composable
internal fun ColumnView() {
    val shown = Sheets.shown ?: return
    val view = Sheets.views[shown] ?: return
    Column(Modifier.fillMaxSize().background(T.field).solid()) { key(shown) { ViewBody(view, 40f, "back".takeIf { Sheets.name != null }, fill = true) } }
}

@Composable
private fun ColumnScope.ViewBody(view: View, head: Float, icon: String?, fill: Boolean) {
    if (view.head) {
        Row(Modifier.fillMaxWidth().height(head.dp).padding(start = 16.dp).zIndex(1f), verticalAlignment = Alignment.CenterVertically) {
            SheetVoice { Txt(view.title?.let { UI.t(it) }.orEmpty(), Type.head.free(), T.ink) }
            val p = rememberPress()
            if (icon != null) Box(Modifier.size(48.dp, head.dp)) {       // nothing to go back to from the resting view
                // 48 dp high: it hangs over the head, in the column over the body
                Box(Modifier.offset(y = if (icon == "back") 4.dp else 0.dp).align(Alignment.Center).requiredSize(48.dp).press(p, UI.t("sheet.close")) { Sheets.close() },
                    contentAlignment = Alignment.Center) {
                    val ink = p.ink()
                    Ico(icon, { ink.value }, Modifier.offset(y = if (icon == "back") (-4).dp else 0.dp))
                }
            }
        }
    }
    val body = Modifier.fillMaxWidth().weight(1f, fill)
    if (view.scroll) Column(body.verticalScroll(rememberScrollState())) { view.body(this) }
    else Column(body.then(if (fill) Modifier.fillMaxHeight() else Modifier)) { view.body(this) }
}
