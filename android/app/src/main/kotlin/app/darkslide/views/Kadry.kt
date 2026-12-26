package app.darkslide.views

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.t
import app.darkslide.feel.Feel
import app.darkslide.feel.Signal
import app.darkslide.io.Io
import app.darkslide.roll.Access
import app.darkslide.roll.Block
import app.darkslide.roll.Gallery
import app.darkslide.roll.Looks
import app.darkslide.roll.Roll
import app.darkslide.roll.Shot
import app.darkslide.roll.Sight
import app.darkslide.roll.Slice
import app.darkslide.shell.Back
import app.darkslide.shell.Debug
import app.darkslide.shell.Edge
import app.darkslide.shell.Page
import app.darkslide.shell.Panel
import app.darkslide.shell.Sheets
import app.darkslide.shell.Shell
import app.darkslide.stage.Proba
import app.darkslide.stage.Stage
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The sheet of all frames, «Кадры»: a screen of its own over everything (KadryView.kt draws it). Between it and the editor
 * the picture of a frame travels from its cell to the photo's place and back ([Flight]).
 */
object Kadry {
    /** True while the sheet is on the screen. Compose state. */
    var on by mutableStateOf(false)
        private set

    /** Opens it. [from]: where the photo stands on the screen, px, when two fingers close it: the picture travels from there to its cell. [picture]: the photo as it is seen there, if that is at hand. */
    fun open(from: Rect? = null, picture: Bitmap? = null) {
        if (on) return
        Stage.release()
        if (Proba.isOpen) Proba.close()
        if (Panel.mode == "keypad") Panel.keypad(false)
        Sheets.close()
        State.commit()
        Demos.paint()
        day()
        heard = Edge.line
        held = null
        Roll.sift()
        on = true
        aim()
        share = 1f
        val photo = from ?: Stage.engine.imageRect().let { Rect(it.left, it.top, it.right, it.bottom) }
        val shot = Roll.current
        // a frame nobody developed lies on the sheet as it was shot
        val id = State.frameId
        val plain = if (shot != null) { if (shot.key in Roll.marks) null else suspend { Roll.picture(shot) } }
            else if (id in Demos.developed) null else suspend { snapshotFlow { Demos.picture(id) }.first { it != null } }
        flight = Flight(false, handKey(), null, photo, picture, plain)
    }

    /** Away without a journey: the editor is there. */
    fun close() {
        if (!on) return
        on = false
        held = null
        flight = Flight(true, null, null, null)
    }

    // ---- The journey

    /**
     * [out]: to the editor. [key]: of the cell. [photo]: its place in the editor, px. The picture and the cell of a way in are
     * found when the sheet has been laid out. [other]: gives what the picture turns into on the way, for a frame nobody
     * developed: out the same through the loaded recipe, asked for at once, in the frame as it was shot.
     */
    internal class Flight(val out: Boolean, val key: String?, val cell: Rect?, val photo: Rect?, picture: Bitmap? = null, other: (suspend () -> Bitmap?)? = null) {
        var picture by mutableStateOf(picture)
        var cellAt by mutableStateOf(cell)
        val coming = other?.let { Shell.scope.async(start = CoroutineStart.UNDISPATCHED) { it() } }
        /** What [coming] gave, and how far the picture has turned into it, 0 to 1. */
        var other by mutableStateOf<Bitmap?>(null)
        var turned by mutableFloatStateOf(0f)
        /** How much of the picture still covers the photo, which has come; 1 before. */
        var cover by mutableFloatStateOf(1f)
    }
    internal var flight by mutableStateOf<Flight?>(null)
    /** A picture is on its way from its cell to the editor, or stands there until the photo has come. */
    internal val brings get() = flight.let { it != null && it.out && it.picture != null }
    /** How far on the way: 0 the sheet, 1 the editor. Compose state. */
    internal var share by mutableFloatStateOf(0f)

    /** A tap on a cell. */
    internal fun go(shot: Shot) = go(shot.key, Roll.ready(shot), shot.w, shot.h, if (shot.key in Roll.marks) null else suspend { Looks.of(shot) }) { Roll.open(shot) }
    internal fun demo(id: String) = Demos.size(id).let { go(DEMO + id, Demos.picture(id), it.width, it.height, if (id in Demos.developed) null else suspend { Demos.look(id) }) { State.openFrame(id) } }

    private fun go(key: String, picture: Bitmap?, w: Int, h: Int, look: (suspend () -> Bitmap?)?, open: () -> Unit) {
        if (!on || flight != null) return
        val same = handKey() == key
        on = false
        held = null
        val ratio = if (w > 0 && h > 0) w.toFloat() / h else picture?.let { it.width.toFloat() / it.height }
        val photo = if (same) Stage.engine.imageRect().let { Rect(it.left, it.top, it.right, it.bottom) } else ratio?.let(::place)
        flight = Flight(true, key, rect(key), photo, picture, look.takeIf { picture != null })
        open()
    }

    /** The place of a whole photo in the editor. */
    private fun place(ratio: Float): Rect {
        val d = Page.layout.density
        val f = Stage.free
        val left = f.left * d
        val top = f.top * d
        val w = Stage.cw - left - f.right * d
        val h = Stage.ch - top - f.bottom * d
        val pw = min(w, h * ratio)
        val ph = pw / ratio
        return Rect(left + (w - pw) / 2, top + (h - ph) / 2, left + (w + pw) / 2, top + (h + ph) / 2)
    }

    /** The frame that was asked for stands on the stage, or will not come. */
    internal val arrived get() = Io.aim == null && Stage.plateText == null

    /** The photo as the editor shows it now, small: what travels. A demo frame keeps it if it is developed, without grain; the kept picture of an own frame is brought up to date by the way. */
    internal suspend fun photograph(): Bitmap? {
        Roll.freshen()
        val id = State.frameId
        val e = Stage.engine
        if (!e.hasSource() || e.isLost()) return null
        Stage.sync()                                 // no hold and no «Проявление» in it
        val demo = id != "own"
        return try {
            coroutineScope {
                val params = e.getParams()
                if (demo) e.setParams(params.copy(grain = 0f))
                // undispatched: the values are read before the screen's go back in
                val job = async(start = CoroutineStart.UNDISPATCHED) { e.export(Gallery.SMALL) }
                e.setParams(params)
                job.await()
            }.also { if (demo) Demos.took(id, it) }
        }
        catch (x: CancellationException) { throw x }
        catch (x: Exception) { Shell.fail("no picture of the frame", x); null }
    }

    // ---- The list

    internal const val DEMO = "demo "
    /** Frames about as high as this, dp: three across where they are mixed. */
    private const val HIGH = 100f
    /** The film's edge under them. */
    const val EDGE = 19f
    const val HEAD = 34f
    const val TOP = 56f
    const val WORDS = 50f

    internal val list = LazyListState()
    /** The day the headings are written on. Compose state. */
    internal var today: LocalDate by mutableStateOf(LocalDate.now())
        private set
    /** Asked at every opening, every return to the app and every new list, and told by the system at midnight. */
    internal fun day() { LocalDate.now().let { if (it != today) today = it } }

    internal class Cell(val key: String, val shot: Shot?, val number: Int)
    internal sealed interface Item { val key: String; val block: Block? }
    /** [block] null: «Примеры». */
    internal class Head(override val block: Block?) : Item { override val key = "head " + (block?.let { it.film ?: it.shots.first().key }) }
    internal class Row(override val block: Block?, val cells: List<Cell>, val line: Line) : Item { override val key = "row " + cells.first().key }
    /** What stands under the last frame: the words and buttons about access. */
    internal data object Foot : Item { override val key = "foot"; override val block: Block? = null }

    private class Page_(val sight: Sight, val width: Int, val density: Float, val items: List<Item>)
    private var page: Page_? = null

    /** The sheet laid out. The first heading is left out: the head of the screen says it. */
    internal fun items(): List<Item> {
        val L = Page.layout
        val s = Roll.sight
        val width = (L.W * L.density).roundToInt()
        page?.let { if (it.sight === s && it.width == width && it.density == L.density) return it.items }
        val out = ArrayList<Item>()
        val gap = (2 * L.density).roundToInt()
        val want = (HIGH * L.density).roundToInt()
        fun add(block: Block?, cells: List<Cell>, ratios: FloatArray) {
            for (l in justify(ratios, width, gap, want)) out.add(Row(block, cells.subList(l.from, l.until), l))
        }
        val alone = s.list.isEmpty()
        if (s.slice != Slice.DONE) {
            if (alone) out.add(Head(null))
            add(null, Demos.ids.map { Cell(DEMO + it, null, 0) }, FloatArray(Demos.ids.size) { i -> Demos.size(Demos.ids[i]).let { it.width.toFloat() / it.height } })
        }
        s.blocks.forEachIndexed { n, b ->
            if (out.isNotEmpty()) out.add(Head(b))
            val more = n == s.blocks.size - 1 && s.slice != Slice.DONE
            val cells = b.shots.mapIndexedTo(ArrayList(b.shots.size + 1)) { i, shot -> Cell(shot.key, shot, i + 1) }
            if (more) cells.add(Cell(PLUS, null, 0))
            add(b, cells, FloatArray(cells.size) { i -> cells[i].shot.let { if (it == null || it.w <= 0 || it.h <= 0) .75f else (it.w.toFloat() / it.h).coerceIn(.36f, 4f) } })
        }
        if (s.slice != Slice.DONE) out.add(Foot)
        page = Page_(s, width, L.density, out)
        return out
    }
    internal const val PLUS = "plus"

    internal fun handKey(): String? = if (State.frameId == "own") Roll.hand?.key else DEMO + State.frameId

    /** The height of the list, px. */
    internal fun room(): Int = Page.layout.run { ((H + inset.top + inset.bottom - inset.top - TOP - WORDS - foot(this)) * density).roundToInt() }
    /** What the rows keep free at the lower edge: the strip where the system takes swipes. */
    internal fun foot(L: app.darkslide.shell.Layout) = maxOf(L.inset.bottom, L.zone)

    /**
     * The list goes to the frame in hand, unless that is in sight already where the list stood; without one to the end. A demo
     * frame in hand is no reason to travel to the oldest end. [anew]: the list was another one.
     */
    internal fun aim(anew: Boolean = false) {
        turns = null
        val key = handKey()
        val items = items()
        val i = items.indexOfFirst { it is Row && it.cells.any { c -> c.key == key } }
        if (i >= 0 && !anew) {
            val seen = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == items[i].key }
            if (seen != null && seen.offset >= 0 && seen.offset + seen.size <= room()) return
        }
        if (i >= 0 && !key!!.startsWith(DEMO)) centre(items, i) else list.requestScrollToItem(maxOf(0, items.size - 1))
    }
    private fun centre(items: List<Item>, i: Int) = list.requestScrollToItem(i, -((room() - (items[i] as Row).line.height) / 2).coerceAtLeast(0))

    /** The tape moves the list: its item [i] at the top, [offset] px of it gone. */
    internal fun stand(i: Int, offset: Int) { turns = null; list.requestScrollToItem(i, offset) }

    /** The phone was turned: the cell the sheet stays about, and where the list stood at the width before. Null once it was moved. */
    private class Turns(val key: String, val sight: Sight, val width: Int, val index: Int, val offset: Int)
    private var turns: Turns? = null

    /** Another width makes other rows. The frame in hand stays in sight if it was, else the one in the middle; turned back, the list stands where it stood. */
    private fun turned() {
        val old = page ?: return
        val items = items()
        if (!on || page!!.width == old.width || page!!.sight !== old.sight) return
        val seen = list.layoutInfo.visibleItemsInfo.filter { old.items.getOrNull(it.index) is Row }
        fun cells(v: LazyListItemInfo) = (old.items[v.index] as Row).cells
        val was = turns
        val hand = handKey()
        val key = was?.key ?: hand?.takeIf { h -> seen.any { v -> v.offset >= 0 && v.offset + v.size <= list.layoutInfo.viewportEndOffset && cells(v).any { it.key == h } } }
            ?: seen.minByOrNull { abs(it.offset + it.size / 2 - list.layoutInfo.viewportEndOffset / 2) }?.let { v -> cells(v).let { it[it.size / 2].key } } ?: return
        turns = Turns(key, old.sight, old.width, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        if (was != null && was.sight === page!!.sight && was.width == page!!.width) list.requestScrollToItem(was.index, was.offset)
        else items.indexOfFirst { it is Row && it.cells.any { c -> c.key == key } }.let { if (it >= 0) centre(items, it) }
    }

    /** Where the picture of a cell stands on the screen, px; null when it is out of sight. */
    internal fun rect(key: String?): Rect? {
        val L = Page.layout
        val top = ((L.inset.top + TOP) * L.density).roundToInt()
        val left = L.inset.left * L.density
        for (v in list.layoutInfo.visibleItemsInfo) {
            val row = page?.items?.getOrNull(v.index) as? Row ?: continue
            val i = row.cells.indexOfFirst { it.key == key }
            if (i < 0) continue
            val y = (top + v.offset).toFloat()
            if (v.offset + row.line.height <= 0 || v.offset >= room()) return null
            return Rect(left + row.line.x[i], y, left + row.line.x[i] + row.line.w[i], y + row.line.height)
        }
        return null
    }

    // ---- What the sheet knows and does

    /** The line that stood in the editor when the sheet opened: it is not said again. */
    internal var heard: Any? = null
        private set
    /** The line [old] was said anew in other words as [now]: if the sheet has heard it, that is no news here. */
    internal fun reworded(old: Any, now: Any?) { if (heard === old) heard = now }

    /** Nothing on the roll, and the phone's photos are closed to the app. Compose state. */
    internal val door get() = Roll.access == Access.NONE && Roll.list.isEmpty()

    internal fun plus() { if (Roll.access == Access.CHOSEN) Roll.ask() else Io.pick() }

    internal fun look(at: Slice) {
        if (Roll.sight.slice == at) return
        held = null
        Roll.look(at)
        aim(anew = true)
    }

    // ---- A hold on a frame

    /** The frame whose menu is open. Compose state. */
    internal var held by mutableStateOf<Shot?>(null)

    /** What a hold offers for [shot]: words and deeds. A photo of the gallery that nobody touched has nothing to be taken away. */
    internal fun offers(shot: Shot): List<Pair<String, () -> Unit>> = buildList {
        if (shot.key in Roll.marks) add("roll.forget" to {
            Shell.scope.launch { Roll.throwAway(shot)?.let { t -> Edge.message(UI.t("roll.forgotten"), UI.t("act.undo")) { Roll.restore(t); Roll.sift() } }; Roll.sift() }
        })
        if (!shot.listed) add("roll.remove" to { Roll.remove(shot) })
        else if (shot.key == Roll.current?.key) add("roll.close" to { closeOwn() })
    }

    internal fun hold(shot: Shot) {
        if (offers(shot).isEmpty()) return
        Feel.play(Signal.TOOTH)
        held = shot
    }

    /** Closes the own photo; the file is untouched, and «Вернуть» brings the frame back with its history. */
    internal fun closeOwn() {
        val left = State.dumpOwn() ?: return
        val shot = Roll.hand
        if (!State.closeOwn()) return
        Edge.message(UI.t("frames.closed"), UI.t("act.undo")) { Io.source?.let { if (Roll.hand?.key == shot?.key) State.reviveOwn(left, it) } }
    }

    // ----

    internal fun init() {
        Demos.init()
        UI.on("layout") { turned() }
        Shell.scope.launch { snapshotFlow { list.isScrollInProgress }.collect { if (it) turns = null } }
        Shell.app.registerReceiver(object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = day() }, IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        Back.on(50, { on && held != null }) { held = null }
        Back.on(0, { !on }) { open() }                   // the last link: with nothing else open, the way back is the sheet
        // kadry · kadry close · kadry view camera|all|done · kadry to <n, from the oldest>|end · kadry tap <n>|<demo id>
        // kadry hold <n> · kadry foot: one line to the log
        Debug.on("kadry") { a ->
            fun shot() = a.getOrNull(1)?.toIntOrNull()?.let(Roll.shown::getOrNull)
            when (a.firstOrNull()) {
                null -> open()
                "close" -> close()
                "view" -> Slice.of(a.getOrNull(1))?.let(::look)
                "to" -> { turns = null; items().let { all -> list.requestScrollToItem(shot()?.let { s -> all.indexOfFirst { it is Row && it.cells.any { c -> c.key == s.key } } } ?: (all.size - 1)) } }
                "tap" -> shot()?.let(::go) ?: demo(a[1])
                "hold" -> shot()?.let(::hold)
                "foot" -> Log.i("darkslide", "kadry on $on door $door ${Roll.access} refused ${Roll.refused} | ${Roll.sight.slice} ${Roll.shown.size} in ${Roll.sight.blocks.size} | rows ${items().size}" +
                    " | first ${list.firstVisibleItemIndex} | hand ${handKey()} at ${rect(handKey())} | flight ${flight != null}")
            }
        }
    }
}
