package app.darkslide.stage

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.PixelCopy
import androidx.compose.animation.core.LinearEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import app.darkslide.io.Hdr
import app.darkslide.core.EngineLook
import app.darkslide.core.FrameEvent
import app.darkslide.core.SelectEvent
import app.darkslide.core.SettingEvent
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.ValueEvent
import app.darkslide.core.ViewPos
import app.darkslide.core.control
import app.darkslide.core.frameWithout
import app.darkslide.core.has
import app.darkslide.core.neutralOf
import app.darkslide.core.place
import app.darkslide.core.t
import app.darkslide.core.toEngine
import app.darkslide.feel.Feel
import app.darkslide.feel.Signal
import app.darkslide.film.EngineChange
import app.darkslide.film.FilmEngine
import app.darkslide.film.FilmEngines
import app.darkslide.film.Histogram
import app.darkslide.film.Padding
import app.darkslide.film.Params
import app.darkslide.film.Source
import app.darkslide.film.Thumb
import app.darkslide.film.ViewPart
import app.darkslide.films.Lenta
import app.darkslide.shell.Back
import app.darkslide.shell.BusyEvent
import app.darkslide.shell.DragEvent
import app.darkslide.shell.Drawer
import app.darkslide.shell.Ease
import app.darkslide.shell.Edge
import app.darkslide.shell.Edges
import app.darkslide.shell.Layout
import app.darkslide.shell.Page
import app.darkslide.shell.Perf
import app.darkslide.shell.Pointers
import app.darkslide.shell.SheetEvent
import app.darkslide.shell.Sheets
import app.darkslide.shell.Shell
import app.darkslide.shell.main
import app.darkslide.shell.sceneSource
import app.darkslide.shell.setAll
import app.darkslide.shell.toParams
import app.darkslide.views.Kadry
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Bus event 'view': the zoom in force, 1 at fit. */
data class ViewEvent(val zoom: Float)

/**
 * The photo and everything that happens on it (js/stage.js). It owns the engine: nobody else
 * sets its look, padding, view, compare or render scale. Lengths inside are px of the window, which the SurfaceView fills.
 *
 * [truth] is what the state says. Two things may lay view-only values over it, never both: «Проявление» and a hold.
 * Both end by putting it back; neither touches the state or the history.
 *
 * The engine's zoom is relative to the fit, and the fit changes with the padding: while zoomed the stage keeps the view
 * the user asked for with the fit it was set at ([want]), so that the picture keeps its scale when the interface hides.
 */
object Stage {
    lateinit var engine: FilmEngine
        private set
    /** The kind of the hold in force, or null. Compose state. */
    var holding by mutableStateOf<String?>(null)
        private set
    /** The free rectangle of the photo, dp from the edges of the window; on the way already the one it goes to. Compose state. */
    var free by mutableStateOf(Edges())
        private set
    /** Small square pictures of frames, taken when they were last left (for «Кадр»). Compose state. */
    val shots: MutableMap<String, Bitmap> = mutableStateMapOf()

    // ---- What the Layer draws
    internal var plateText by mutableStateOf<String?>(null)
        private set
    internal var tagText by mutableStateOf("")
        private set
    internal var tagOn by mutableStateOf(false)
        private set
    /** The small tape of a turn is seen. */
    internal var bandOn by mutableStateOf(false)
        private set
    internal var zoomText by mutableStateOf("")
        private set
    internal var zoomOn by mutableStateOf(false)
        private set
    /** The photo as drawn, px, while all of it lies in the free rectangle; else where it last did. */
    internal var hairRect by mutableStateOf(RectF())
        private set
    internal var hairOn by mutableStateOf(false)
        private set
    /** How much of the window the interface covers, px; and the same with the photo's own margins at fit. */
    internal var vis by mutableStateOf(Edges())
        private set
    internal var pic by mutableStateOf(Edges())
        private set
    /** Both once more for the interface that is away; the Layer goes between them with the drawer. */
    internal var visAway by mutableStateOf(Edges())
        private set
    internal var picAway by mutableStateOf(Edges())
        private set
    internal var hist by mutableStateOf<Histogram?>(null)
        private set

    private var sheet = 0f
    private var visible = true
    private var own: Source? = null
    internal var srcW = 1f
        private set
    internal var srcH = 1f
        private set
    private var currentId: String? = null
    private var opening: Job? = null
    private var truth: EngineLook? = null
    private var padNow by mutableStateOf(Padding())
    /** The padding with the interface shown; on its way while a sheet opens or closes. */
    private var base = Padding()

    internal val cw: Float get() = Page.layout.run { (W + inset.left + inset.right) * density }
    internal val ch: Float get() = Page.layout.run { (H + inset.top + inset.bottom) * density }

    fun init() {
        engine = FilmEngines.create(Shell.app)
        engine.onChange = ::onEngine
        Loop.draw = ::draw
        pad()
        readTruth()
        engine.setAll(truth!!)
        plate(UI.t("stage.opening"))
        open(State.frameId, null)
        Gestures.init()
        Turn.init()
        Choose.init()
        Pull.init()
        Back.on(4, { zoomOn && near == Near.NO }) { fit() }       // an enlarged photo goes back to the whole one first
        Back.on(40, { holding != null }) { release() }            // the finger that holds does nothing more
        Back.on(5, { Drawer.out }) { hide(false) }                // before that: Back over the bare photo brings the interface, not the launcher

        UI.on("value") { onValue(it as ValueEvent) }
        UI.on("look") { endTimed(); sync(); histSoon() }
        UI.on<FrameEvent> { onFrame(it) }
        UI.on("layout") { pad() }
        UI.on("away") { follow() }
        UI.on("sheet") { onSheet(it as SheetEvent) }
        UI.on("drag") { onDrag(it as DragEvent) }
        // proba reads the engine right after saying so: no hold or «Проявление» may be in it then. A file has a look and a source of its own
        UI.on("busy") { it as BusyEvent; if (it.on && it.why == "proba") settle(); if (it.why == "open") waiting(it.on) }
        UI.on("commit") { histSoon() }
        UI.on<SelectEvent> { if (it.control != FORMAT) farther() }
        UI.on("pointers") { if (it == 0) histSoon() else endDevelop() }
        UI.on<SettingEvent> { if (it.key == "histogram") histSoon(); if (it.key == "exportType") bright() }
        Hdr.changed = { bright() }
        bright()
        Shell.app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { visible = true }
            override fun onActivityStopped(a: Activity) { visible = false; Gestures.gone(); endDevelop(); release() }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityResumed(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
        StageDebug.init()
        if (Drawer.out) UI.emit("hidden", true)
    }

    private val busyWhy = HashSet<String>()
    private fun busy(on: Boolean, why: String) {
        if (if (on) busyWhy.add(why) else busyWhy.remove(why)) UI.emit("busy", BusyEvent(on, why))
    }

    internal var trace = false
    private fun draw() {
        engine.requestRender()
        hair()
        if (trace) android.util.Log.i("darkslide", "trace ${engine.imageRect()} ${engine.getRenderScale()}")
        Perf.frame(engine.frameMs())
    }

    // ---- Padding, its tween, the zoom that survives it

    private fun px(p: Edges): Padding = Page.layout.density.let { Padding(p.top * it, p.right * it, p.bottom * it, p.left * it) }

    /** The fit for a padding: px per image pixel at zoom 1. */
    private fun fitOf(p: Padding, w: Float = srcW, h: Float = srcH) = min(max(1f, cw - p.left - p.right) / w, max(1f, ch - p.top - p.bottom) / h)

    /** Where the whole photo stands for a padding, at zoom 1. */
    private fun fitRect(p: Padding): RectF {
        val k = fitOf(p)
        val x = p.left + (cw - p.left - p.right - srcW * k) / 2
        val y = p.top + (ch - p.top - p.bottom - srcH * k) / 2
        return RectF(x, y, x + srcW * k, y + srcH * k)
    }

    /** Where a frame of [w] x [h] stands now, whole; on whole pixels, as the engine puts it. Compose state. */
    internal fun standing(w: Float, h: Float): RectF {
        val p = padNow
        val k = fitOf(p, max(1f, w), max(1f, h))
        val x = Math.round(p.left + (cw - p.left - p.right - w * k) / 2).toFloat()
        val y = Math.round(p.top + (ch - p.top - p.bottom - h * k) / 2).toFloat()
        return RectF(x, y, x + Math.round(w * k), y + Math.round(h * k))
    }

    /** The width the photo has to itself: beside the column when the page is wide. */
    internal val width: Float get() = Page.layout.run { if (wide) cw - (col + inset.right) * density else cw }

    /** setPadding clamps the engine's view for good: while zoomed it is set again, at the same scale on screen. */
    private fun setPad(p: Padding) {
        padNow = p
        engine.setPadding(p)
        want?.let {
            engine.setView(it.zoom * it.k / fitOf(p), it.cx, it.cy)
            showZoom(false)
        }
    }

    /** Where the tags and the histogram stand at both rests: set once per change, to the target; the Layer moves them. */
    private fun place() {
        val L = Page.layout
        val i = L.inset
        val d = L.density
        val shown = L.padding(false)
        val v = if (L.wide) Edges(i.top, i.right + L.col, i.bottom, i.left)
        else Edges(shown.top, i.right, max(shown.bottom, L.padding(false, sheet).bottom), i.left)
        vis = Edges(v.top * d, v.right * d, v.bottom * d, v.left * d)
        visAway = Edges(i.top * d, i.right * d, i.bottom * d, i.left * d)
        plates()
    }

    /** They lie wholly on the photo while all of it is seen, else in the corners of the visible stage. */
    private fun plates() {
        pic = onPhoto(vis, Page.layout.padding(false, sheet))
        picAway = onPhoto(visAway, Page.layout.padding(true))
    }

    private fun onPhoto(v: Edges, free: Edges): Edges {
        if (zoomed) return v
        val r = fitRect(px(free))
        return Edges(max(v.top, r.top), max(v.right, cw - r.right), max(v.bottom, ch - r.bottom), max(v.left, r.left))
    }

    /**
     * At a share of the way from one padding to another. At zoom 1 the rectangle of the photo glides, not the four paddings:
     * with those the fit turns from limited by height to limited by width on the way, and the photo hops the wrong way first.
     */
    private fun between(p: Padding, q: Padding, k: Float): Padding {
        fun mix(a: Float, b: Float) = a + (b - a) * k
        if (k <= 0f) return p
        if (k >= 1f) return q
        if (want != null) return Padding(mix(p.top, q.top), mix(p.right, q.right), mix(p.bottom, q.bottom), mix(p.left, q.left))
        val a = fitRect(p)
        val b = fitRect(q)
        return Padding(top = mix(a.top, b.top), right = cw - mix(a.right, b.right), bottom = ch - mix(a.bottom, b.bottom), left = mix(a.left, b.left))
    }

    /** The photo stands where the drawer has it: between its place with the interface shown and the one without. */
    private fun follow() {
        val k = Drawer.away
        free = Page.layout.padding(Drawer.out, sheet)
        setPad(between(base, px(Page.layout.padding(true)), k))
        busy(sliding || k > 0f && k < 1f, "tween")
        Loop.request()
    }

    private var sliding = false

    /** Reads the page's padding anew: the layout or the sheet has changed. [animate]: 300 ms with --ease. */
    fun pad(animate: Boolean = false) {
        place()
        val to = px(Page.layout.padding(false, sheet))
        val from = base
        sliding = animate && from != to && !Loop.still
        if (sliding) Loop.tween("pad", Ease.PAD.toFloat(), Loop.STD, { k -> base = between(from, to, k); follow() }) { sliding = false; base = to; follow() }
        else { Loop.stop("pad"); base = to }
        follow()
    }

    /** The hairline: seen while the whole photo stands in the free rectangle. */
    private fun hair() {
        val r = engine.imageRect()
        val p = padNow
        val e = 1.5f
        val show = !r.isEmpty && r.left >= p.left - e && r.top >= p.top - e && r.right <= cw - p.right + e && r.bottom <= ch - p.bottom + e
        // the drawn right and bottom edges are whole pixels
        if (show) hairRect = RectF(r.left, r.top, Math.round(r.right).toFloat(), Math.round(r.bottom).toFloat())
        hairOn = show
    }

    private fun onSheet(s: SheetEvent) {
        sheet = if (s.name != null && s.pad) s.h else 0f
        pad(animate = true)
        if (s.name == null) return
        Gestures.dropTap()
        if (Drawer.out) hide(false)                               // a view opened by a key: the interface returns
    }

    /** Hides or shows the interface; without an argument: toggles. The drawer does it, and emits 'hidden' when it is there. */
    fun hide(on: Boolean = !Drawer.out): Boolean {
        if (on == Drawer.out) return on
        Gestures.dropTap()
        if (on) {
            // nothing may stay open over an interface that is gone
            if (Proba.isOpen) Proba.close()
            if (!Page.layout.wide && Sheets.name != null) Sheets.close()
            Drawer.tapped()
        }
        Drawer.go(on)
        return on
    }

    // ---- Values

    private fun readTruth() { truth = UI.toEngine(State.frame) }

    /** The state's values into the engine; a hold in force stays on top of them. */
    private fun push() {
        readTruth()
        val h = held
        if (h != null && h.kind != "was") {
            h.target = target(h.kind, h.arg) ?: truth!!
            if (h.kind == "film") engine.setAll(h.target!!) else mixInto(h.target!!, h.mix)
        } else engine.setAll(truth!!)
    }

    /**
     * The screen shows the photo as its file will be: with the photo's brightness layer where the file keeps it, which is
     * a JPEG with «HDR» on. The engine shows it where the screen has headroom for it.
     */
    private fun bright() {
        engine.setBright(if (State.settings.exportType == "jpeg") Hdr.level / 100f else 0f)
        Loop.request()
    }

    /** The state's look, parameters and strength into the engine, and one frame. */
    fun sync() {
        endDevelop()
        push()
        Loop.request()
    }

    private fun onValue(e: ValueEvent) {
        endTimed()
        sync()
        if (!e.live) histSoon()
        if (e.id == FORMAT && !dragging && !e.cancelled) {
            nearer()
            main.postDelayed(fartherLater, NEAR_STAYS)
        }
    }

    // ---- Opening a frame

    private fun setSource(id: String, src: Source) {
        engine.setSource(src)
        currentId = id
        srcW = max(1, src.base.width).toFloat()
        srcH = max(1, src.base.height).toFloat()
        UI.emit("source", id)                                     // the thumbnails are of the old picture
    }

    private fun onFrame(f: FrameEvent) {
        endDevelop()
        nearOver()
        Pull.changed(f)
        if (held != null) { held = null; holding = null; showTag(null); busy(false, "hold") }
        snapBack()
        if (Proba.isOpen) Proba.shut()
        shoot(f)
        plate(UI.t("stage.opening"))
        open(f.id, f.source?.let { Source(it.base as Bitmap) })
    }

    /** The tray picture of the frame being left: the engine still holds its picture, [truth] its values. */
    private fun shoot(f: FrameEvent) {
        val look = truth
        if (f.prev == f.id) { shots.remove(f.id); return }       // another photo of the owner's: the old picture is not its
        if (look == null || currentId != f.prev || !engine.hasSource() || engine.isLost()) return
        // undispatched: the source and the look are read before the new ones go in
        Shell.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { shots[f.prev] = engine.renderThumb(Thumb(look.film?.id, look.paper?.id, look.toParams()), SHOT) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { Shell.fail("no tray picture", e) }
        }
    }

    /**
     * The photo itself in place of the small picture its frame was opened with. Nothing else changes: the values, the view,
     * a hold and «Проявление» go on. A demo frame in hand stays; the photo is there when its owner comes back to it.
     */
    internal fun refine(src: Source) {
        own = src
        if (currentId != "own" || State.frameId != "own") return
        if (Proba.isOpen) Proba.shut()
        val v = engine.getView()
        setSource("own", src)
        engine.setView(v.zoom, v.cx, v.cy)                        // relative to the fit, and the proportions are the same
        keepView()
        plates()
        Loop.request()
        histSoon()
    }

    // ---- What the film under two fingers needs ([Pull])

    /** Frame [id] is on the stage, its picture and its values in the engine. */
    internal fun shows(id: String) = State.frameId == id && currentId == id && !opens
    internal val opens get() = opening?.isActive == true
    /** The engine draws what the state says, and has done so. */
    internal val calm get() = held == null && !back && cmp == 0f && developing == null && !opens && Loop.quiet

    /** Over when the engine has drawn all it was asked for. */
    internal suspend fun rendered() {
        val look = truth
        runCatching { engine.renderThumb(Thumb(look?.film?.id, look?.paper?.id, look?.toParams()), 1).recycle() }
            .onFailure { if (it is CancellationException) throw it }
    }

    /** The whole photo as the screen shows it, pixel for pixel; null when there is none, or when it is enlarged. */
    internal suspend fun grab(): Bitmap? {
        if (!calm) {
            val t = SystemClock.uptimeMillis()
            while (!calm) { if (SystemClock.uptimeMillis() - t > 1000) return null; awaitFrame() }
            rendered()
        }
        val view = attached ?: return null
        val r = engine.imageRect()
        if (zoomed || r.isEmpty || engine.isLost() || !view.holder.surface.isValid) return null
        val x = r.left.toInt()
        val y = r.top.toInt()
        val from = Rect(x, y, x + Math.round(r.width()), y + Math.round(r.height()))
        if (!from.intersect(0, 0, view.width, view.height)) return null
        val b = Bitmap.createBitmap(from.width(), from.height(), Bitmap.Config.ARGB_8888)
        val done = suspendCancellableCoroutine { go ->
            try { PixelCopy.request(view, from, b, { go.resume(it == PixelCopy.SUCCESS) }, main) }
            catch (e: IllegalArgumentException) { go.resume(false) }              // the surface has just gone
        }
        return b.takeIf { done }?.also { it.prepareToDraw() }
    }

    /** Another picture through [look], its long side at most 512 px, without grain like every small picture. */
    internal suspend fun small(src: Source, look: EngineLook): Bitmap {
        val was = engine.getLook()
        val params = engine.getParams()
        val strength = engine.getStrength()
        engine.setAll(look)
        engine.setParams(look.toParams().copy(grain = 0f))
        // undispatched: the look is read before the one in force goes back in
        val job = Shell.scope.async(start = CoroutineStart.UNDISPATCHED) { runCatching { engine.export(512, src) } }
        engine.setLook(was.filmId, was.paperId)
        engine.setParams(params)
        engine.setStrength(strength)
        return job.await().getOrThrow()
    }

    /** The middle of the photo in hand as it was shot, [size] px square: its strip picture at «Оригинал». */
    internal suspend fun original(size: Int): Bitmap {
        val k = min(size / min(srcW, srcH), min(cw / srcW, ch / srcH))
        val w = max(1, Math.round(srcW * k))
        val h = max(1, Math.round(srcH * k))
        // the whole photo stands [w] x [h] in the corner of the view
        val all = engine.renderView(listOf(ViewPart(padding = Padding(0f, cw - w, ch - h, 0f), strength = 0f))).first().bitmap
        val side = min(all.width, all.height)
        return Bitmap.createBitmap(all, (all.width - side) / 2, (all.height - side) / 2, side, side)
    }

    /** For the measurements: over when the frame asked for last has been drawn. */
    internal suspend fun drawn() {
        repeat(2) { suspendCancellableCoroutine { go -> Choreographer.getInstance().postFrameCallback { go.resume(Unit) } } }
        runCatching { engine.renderThumb(Thumb(), 1).recycle() }
    }

    private fun open(id: String, given: Source?) {
        busy(true, "open")
        opening?.cancel()
        opening = Shell.scope.launch {
            try {
                val src = if (id == "own") given ?: own ?: error("the own photo is gone") else withContext(Dispatchers.IO) { sceneSource(id) }
                setSource(id, src)
                if (id == "own") own = src
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {                              // OutOfMemoryError included
                Shell.fail("the frame could not be opened", e)
                openFailed(id, given != null)
                return@launch
            }
            if (own != null && id != "own" && State.ownPhoto() == null) { own = null; shots.remove("own") }
            nearOver()
            Loop.stop("zoom")
            want = null
            readTruth()
            engine.setAll(truth!!)
            val brought = Pull.up || Kadry.brings
            if (brought) State.setView(null)                      // it came whole, and developed: so it stays
            val v = State.view()
            engine.setView(v.zoom.toFloat(), v.cx.toFloat(), v.cy.toFloat())
            showZoom(false)
            keepView()
            plates()                                              // another picture, another rectangle
            if (brought) developing = null else developStart()
            Pull.soon()
            Loop.request()                                        // source, look, values, view: one frame
            plate(null)
            busy(false, "open")
            if (developing == null) histSoon()
        }
    }

    /** The new picture did not go in: the state returns to a frame that has one, then the line says what happened. */
    private fun openFailed(id: String, given: Boolean) {
        plate(null)
        busy(false, "open")
        if (id != "own") { Edge.fail(UI.t("src.lost")); return }
        if (currentId != "own") own = null
        Edge.fail(UI.t(if (given) "open.type" else "src.lost"))
        State.closeOwn()                                          // -> 'frame': the last demo frame opens
    }

    private var lostAt = -100_000L
    private val restoreFailed = Runnable { plate(null); Edge.fail(UI.t("ctx.fail")) }

    private fun onEngine(kind: String) {
        main.removeCallbacks(restoreFailed)
        when (kind) {
            EngineChange.LOST -> {
                plate(UI.t("stage.restoring"))
                busy(true, "lost")
                main.postDelayed(restoreFailed, 8000)
            }
            EngineChange.RESTORED -> {
                plate(null)
                busy(false, "lost")
                push()
                want?.let { engine.setView(it.zoom * it.k / fitOf(padNow), it.cx, it.cy) }
                Loop.request()
                histSoon()
            }
            EngineChange.SOURCE_LOST -> {
                plate(null)
                busy(false, "lost")
                // given again once; a picture the graphics chip refuses twice in a row is let go
                val t = SystemClock.uptimeMillis()
                if (t - lostAt < 10_000) { own = null; currentId = null; openFailed(State.frameId, false) } else open(State.frameId, null)
                lostAt = t
            }
        }
        UI.emit("engine", kind)
    }

    /** io says «open» around the decoding, before there is a frame to open. */
    private fun waiting(on: Boolean) {
        if (on) { if (plateText == null) plate(UI.t("stage.opening")) } else if (opening?.isActive != true) plate(null)
    }

    /** A line in the middle of the free rectangle, or none. */
    fun plate(text: String?) { plateText = text }

    // ---- «Проявление»

    private var developing: Params? = null

    private fun developStart() {
        developing = null
        val look = truth ?: return
        if (!visible || Loop.still || State.frame.film == UI.NONE) return      // what was shot was not developed
        val to = look.toParams()
        val from = if (look.film?.type == "slide") to.copy(exposure = to.exposure + 1f) else to.copy(print = to.print + 1.2f, grade = to.grade - .4f)
        developing = from
        engine.setParams(from)                                    // the frame the caller asks for begins with it
        busy(true, "develop")
        Loop.tween("develop", 1200f, Loop.DEVELOP, { k -> engine.setParams(mix(from, to, k)) }) {
            developing = null
            engine.setParams(to)
            busy(false, "develop")
            histSoon()
        }
    }

    private fun endDevelop() {
        if (developing == null) return
        Loop.stop("develop")
        developing = null
        engine.setParams(truth!!.toParams())
        busy(false, "develop")
        Loop.request()
        histSoon()
    }

    // ---- Compare and holds

    private class Held(val kind: String, val arg: String, var target: EngineLook?) { var mix = 0f }
    private var held: Held? = null
    private var back = false                                      // a glide is on its way back
    private var cmp = 0f                                          // the compare share in the engine
    private var timed = false                                     // the look of was(ms), with no finger on it
    private val letGo = Runnable { release() }

    /** The timed look at the original ends when the user acts on the picture: no change is made blind. */
    private fun endTimed() { if (timed) release() }

    private fun target(kind: String, arg: String): EngineLook? = try {
        if (kind == "film") Lenta.look(arg) else UI.toEngine(UI.frameWithout(State.frame, kind, arg))
    } catch (e: Exception) { Shell.fail("a hold could not be worked out", e); null }

    private fun mix(a: Params, b: Params, k: Float): Params {
        fun m(p: Float, q: Float) = p + (q - p) * k
        return Params(
            exposure = m(a.exposure, b.exposure), temp = m(a.temp, b.temp), tint = m(a.tint, b.tint), push = m(a.push, b.push),
            print = m(a.print, b.print), grade = m(a.grade, b.grade), chroma = m(a.chroma, b.chroma), grain = m(a.grain, b.grain),
            grainSize = m(a.grainSize, b.grainSize), halation = m(a.halation, b.halation),
            halationRadius = m(a.halationRadius, b.halationRadius), bloom = m(a.bloom, b.bloom), vignette = m(a.vignette, b.vignette),
        )
    }

    /** truth + (target - truth) · k for every number; the look itself cannot glide. */
    private fun mixInto(target: EngineLook, k: Float) {
        val from = truth!!
        val look = if (k > 0) target else from
        engine.setLook(look.film?.id, look.paper?.id)
        engine.setParams(mix(from.toParams(), target.toParams(), k))
        engine.setStrength((from.strength + (target.strength - from.strength) * k).toFloat())
    }

    /** What is shown. For the controls whose neutral is a value, not an absence, the tag names the value. */
    private fun holdTag(kind: String, arg: String): String {
        val film = State.film()
        return when (kind) {
            "was" -> UI.t("tag.was")
            "film" -> UI.t("tag.proba", "CODE" to
                if (arg.startsWith("own:") || arg == Lenta.LAST) Lenta.name(arg).uppercase() else UI.fmt.code("film", arg))
            "place" -> UI.t("tag.without", "NAME" to (UI.place(arg, film)?.label ?: arg).uppercase())
            else -> {
                val name = UI.fmt.name(arg, film)
                if (arg == "strength" || arg == "paper" || arg == "grainSize" || arg == "halationRadius" || UI.control(arg, film)?.kind == "seats") {
                    val value = UI.fmt.cell(arg, UI.neutralOf(arg, film), film).uppercase()
                    // the deck has no id for this pattern: name, colon, value (js/stage.js does the same)
                    if (UI.has("tag.shown")) UI.t("tag.shown", "NAME" to name, "VALUE" to value) else "$name: $value"
                } else UI.t("tag.without", "NAME" to name)
            }
        }
    }

    private var probaTag: String? = null
    private var turning = false

    private fun showTag(text: String?) {
        val shown = text ?: probaTag                               // a hold that ends over an open test strip gives the tag back
        if (shown != null) tagText = shown
        tagOn = shown != null
        bandOn = turning && shown == null
    }

    /** The tag of the test strip «Проба», kept while the strip is open; null takes it away. */
    internal fun tag(text: String?) {
        probaTag = text
        showTag(if (held != null) tagText else null)
    }

    /** The small tape of a turn in the full view comes or goes. A hold and the test strip go before it. */
    internal fun band(on: Boolean) {
        if (on == turning) return
        turning = on
        if (held == null) showTag(null)
    }

    /** Everything view-only out of the engine now, without a glide: a module is about to read the engine. */
    fun settle() {
        endDevelop()
        if (near != Near.NO && !probing) {
            nearOver()
            engine.getView().let { engine.setView(1f, it.cx, it.cy) }
            showZoom(false)
            keepView()
        }
        main.removeCallbacks(letGo)
        timed = false
        if (held != null) { held = null; holding = null; showTag(null) }
        snapBack()
        Loop.request()
        busy(false, "hold")
    }

    private fun snapBack() {
        Loop.stop("hold")
        back = false
        if (cmp != 0f) { cmp = 0f; engine.setCompare(0f) }
        truth?.let(engine::setAll)
    }

    /** While held the photo shows: "was" the original; "control", id or "place", id the frame without it; "film", entry another film. [felt]: a finger holds it. */
    fun hold(kind: String, arg: String = "", felt: Boolean = false): Boolean {
        if (truth == null || Pull.behind) return false
        // «Плёнка» as a cell or a place: there is nothing to take away but the film, so the original
        val what = if ((kind == "control" || kind == "place") && arg == "film") "was" else kind
        main.removeCallbacks(letGo)
        timed = false
        endDevelop()
        val target = if (what == "was") null else target(what, arg) ?: return false
        val from = if (held?.kind == "was" || held == null && !back) cmp else 0f
        snapBack()
        val h = Held(what, arg, target)
        held = h
        turning = false
        holding = what
        busy(true, "hold")
        showTag(holdTag(what, arg))
        when (what) {
            "was" -> Loop.tween("hold", 180 * (1 - from), LinearEasing, { k -> cmp = from + (1 - from) * k; engine.setCompare(cmp) })
            "film" -> { h.mix = 1f; engine.setAll(target!!); Loop.request() }
            else -> Loop.tween("hold", 150f, Loop.STD, { k -> h.mix = k; mixInto(h.target!!, k) })
        }
        if (felt) Feel.play(Signal.TOOTH)
        return true
    }

    /** Ends any hold; safe when nothing is held. */
    fun release() {
        main.removeCallbacks(letGo)
        timed = false
        val h = held ?: return
        held = null
        holding = null
        showTag(null)
        fun over() { back = false; engine.setAll(truth!!); busy(false, "hold"); histSoon() }
        when (h.kind) {
            "was" -> {
                val from = cmp
                Loop.tween("hold", 150 * from, LinearEasing, { k -> cmp = from * (1 - k); engine.setCompare(cmp) }) { busy(false, "hold"); histSoon() }
            }
            "film" -> { Loop.stop("hold"); over(); Loop.request() }
            else -> {
                val from = h.mix
                back = true
                Loop.tween("hold", 120 * from, Loop.STD, { k -> h.mix = from * (1 - k); mixInto(h.target!!, h.mix) }, ::over)
            }
        }
    }

    /** The original for [ms]. */
    fun was(ms: Long) {
        if (!hold("was")) return
        timed = true
        main.postDelayed(letGo, if (ms > 0) ms else 700)
    }

    // ---- Zoom and pan

    /** The view asked for while zoomed; k: the fit it was set at. */
    private class Want(val zoom: Float, val cx: Float, val cy: Float, val k: Float)
    private var want: Want? = null
    internal var zoomNow = 1f
        private set
    internal val zoomed get() = zoomNow > 1.001f

    /** The same for a finger: a photo on its way back from [nearer] is whole already. */
    internal val enlarged get() = zoomed && near != Near.LEAVING

    /** One image pixel per pixel of the screen. */
    private fun whole() = 1 / fitOf(padNow)

    private fun keepView() {
        val v = engine.getView()
        want = if (zoomed) Want(v.zoom, v.cx, v.cy, fitOf(padNow)) else null
    }

    /** After any change of the engine's view: the tag and the event; [store] when the user made the change. */
    private fun showZoom(store: Boolean) {
        val v = engine.getView()
        val was = zoomNow
        zoomNow = v.zoom
        if (was > 1.001f != zoomed) plates()
        if (store) {
            keepView()
            State.setView(if (zoomed) ViewPos(v.zoom.toDouble(), v.cx.toDouble(), v.cy.toDouble()) else null)
        }
        if (zoomed) zoomText = UI.t("tag.zoom", "n" to Math.round(100 * v.zoom / whole()))
        zoomOn = zoomed
        if (kotlin.math.abs(was - zoomNow) > 1e-6f) UI.emit("view", ViewEvent(zoomNow))
    }

    private fun centre() = Offset(padNow.left + (cw - padNow.left - padNow.right) / 2, padNow.top + (ch - padNow.top - padNow.bottom) / 2)

    /** The point of the picture under a point of the window, as shares of its sides; may lie outside 0..1. */
    private fun under(x: Float, y: Float): Offset? {
        val v = engine.getView()
        val r = engine.imageRect()
        if (r.isEmpty) return null
        val a = centre()
        return Offset(v.cx + (x - a.x) / r.width(), v.cy + (y - a.y) / r.height())
    }

    internal fun zoomAbout(x: Float, y: Float, zoom: Float) { zoomAbout(x, y, zoom, under(x, y) ?: return) }

    /** The zoom [zoom] with the point [p] of the picture under x, y, as far as the edges of the picture allow. [store]: as in [showZoom]. */
    private fun zoomAbout(x: Float, y: Float, zoom: Float, p: Offset, store: Boolean = true) {
        val v = engine.getView()
        val r = engine.imageRect()
        if (r.isEmpty) return
        val a = centre()
        val z = min(max(zoom, 1f), v.maxZoom)
        engine.setView(z, p.x - (x - a.x) / (r.width() / v.zoom * z), p.y - (y - a.y) / (r.height() / v.zoom * z))
        showZoom(store)
        if (!store) keepView()
        Loop.request()
    }

    internal fun panBy(dx: Float, dy: Float) {
        if (!zoomed) return
        nearOver()
        val v = engine.getView()
        val r = engine.imageRect()
        if (r.isEmpty) return
        engine.setView(v.zoom, v.cx - dx / r.width(), v.cy - dy / r.height())
        showZoom(true)
        Loop.request()
    }

    // The point of the picture under a pinch, per axis, while the picture does not fill the free rectangle along it: it
    // stands centred there and slips from the fingers, so the point is taken once and comes back under them as soon as the
    // edges allow. Along an axis the picture fills, the point is taken anew in every frame and the edges feel as ever.
    private var keepX: Float? = null
    private var keepY: Float? = null

    /** What this pinch has been told already: the zoom's home and its end answer once each. */
    private val met = HashSet<Signal>()

    /** The largest zoom of this pinch: a tremble that never enlarged the photo comes home from nowhere. */
    private var far = 1f

    internal fun pinchStart() { keepX = null; keepY = null; met.clear(); far = zoomNow }

    /** Two fingers: their middle went from mx, my to nx, ny and their distance grew [ratio] times. */
    internal fun pinchBy(mx: Float, my: Float, nx: Float, ny: Float, ratio: Float) {
        val was = zoomNow
        val left = Pull.close(ratio, nx, ny)                      // what makes the photo smaller than its place is not a zoom
        if (Pull.behind) return
        if (nx != mx || ny != my || ratio != 1f) nearOver()
        pinch(mx, my, nx, ny, left)
        far = max(far, zoomNow)
        val top = engine.getView().maxZoom * .9999f
        val here = if (was > 1.001f && !zoomed && far >= HAIR) Signal.NOTCH else if (was < top && zoomNow >= top) Signal.WALL else return
        if (met.add(here)) Feel.play(here)
    }

    private fun pinch(mx: Float, my: Float, nx: Float, ny: Float, ratio: Float) {
        val v = engine.getView()
        val r = engine.imageRect()
        if (r.isEmpty) return
        val p = under(mx, my) ?: return
        val fw = cw - padNow.left - padNow.right + .5f
        val fh = ch - padNow.top - padNow.bottom + .5f
        if (r.width() <= fw && keepX == null) keepX = p.x.coerceIn(0f, 1f)
        if (r.height() <= fh && keepY == null) keepY = p.y.coerceIn(0f, 1f)
        if (keepX == null && keepY == null) {
            if (nx != mx || ny != my) panBy(nx - mx, ny - my)
            if (ratio != 1f) zoomAbout(nx, ny, engine.getView().zoom * ratio)
            return
        }
        val a = centre()
        val z = min(max(v.zoom * ratio, 1f), v.maxZoom)
        val w = r.width() / v.zoom * z
        val h = r.height() / v.zoom * z
        val x = (keepX ?: p.x) - (nx - a.x) / w
        val y = (keepY ?: p.y) - (ny - a.y) / h
        engine.setView(z, x, y)
        val got = engine.getView()
        if (w > fw && kotlin.math.abs(got.cx - x) < 1e-4f) keepX = null
        if (h > fh && kotlin.math.abs(got.cy - y) < 1e-4f) keepY = null
        showZoom(true)
        Loop.request()
    }

    /**
     * A zoom that glides: geometric in the zoom, so the picture grows evenly. The point of the picture is taken once, at the
     * start: while a photo is still smaller than the free rectangle it stays centred, and a point taken anew in every frame
     * would slip away from the finger (a landscape photo on the phone: by a hundred dp). [store]: the user asked for it.
     */
    private fun zoomTo(x: Float, y: Float, z: Float, store: Boolean = true, done: (() -> Unit)? = null) {
        val from = engine.getView().zoom
        if (from <= 0 || kotlin.math.abs(z - from) < 1e-6f) return
        val p = under(x, y) ?: return
        Loop.tween("zoom", 200f, Loop.STD, { k -> zoomAbout(x, y, from * (z / from).pow(k), p, store) }, done)
    }

    private const val HAIR = 1.03f

    /** The fingers of a pinch are up: a photo left a hair larger than the fit goes back to it. [shrunk]: they had closed first and came back, by eye. */
    internal fun pinched(shrunk: Boolean = false) { if (zoomed && zoomNow < if (shrunk) 1.1f else HAIR) fit() }

    /** Back to the whole photo. */
    fun fit() { if (near != Near.NO) farther() else fitted(store = true) }

    /** [store], [done]: as in [zoomTo]. */
    private fun fitted(store: Boolean, done: (() -> Unit)? = null) {
        if (!zoomed) return
        val a = centre()
        val r = engine.imageRect()
        // about the point of the picture that stands in the middle now, so the way back is straight
        zoomTo(min(max(a.x, r.left), r.right), min(max(a.y, r.top), r.bottom), 1f, store, done)
    }

    /** Fit ↔ 1:1 about a point of the window, px, or about the middle. A small picture goes to twice the fit instead. */
    fun zoomToggle(at: Offset? = null) {
        if (!engine.hasSource() || Pull.behind) return
        endDevelop()
        if (enlarged) { fit(); return }
        nearOver()
        val a = at ?: centre()
        zoomTo(a.x, a.y, closer())
    }

    /** The zoom of the double tap. */
    private fun closer() = whole().let { if (it < 1.25f) 2f else it }

    // ---- «Формат» is seen at 100 %: on a whole photo a grain of any format is about one pixel of the screen

    /** SEEN: the stage has enlarged the photo by itself, the model knows nothing of it. LEAVING: it is on its way back. */
    private enum class Near { NO, SEEN, LEAVING }
    private var near by mutableStateOf(Near.NO)
    private val fartherLater = Runnable { farther() }
    internal const val FORMAT = "grainSize"
    /** A change without a finger on the scale is looked at for so long, ms. */
    private const val NEAR_STAYS = 1200L

    /** «Формат» is being changed: a whole photo comes to the scale of the double tap; one the user has enlarged stays. */
    private fun nearer() {
        main.removeCallbacks(fartherLater)
        if (near == Near.SEEN || near == Near.NO && zoomed || !engine.hasSource() || opens || Pull.behind) return
        endDevelop()
        near = Near.SEEN
        Loop.stop("zoom")                                         // a way back that has just begun
        val a = centre()
        zoomTo(a.x, a.y, closer(), store = false)
    }

    /** The change is over. */
    private fun farther() {
        main.removeCallbacks(fartherLater)
        if (near != Near.SEEN) return
        if (!zoomed) return nearOver()                            // it had not set out yet
        near = Near.LEAVING
        fitted(store = false) { near = Near.NO }
    }

    /** The test strip of «Формат» is open: its bands differ at that scale only. */
    private var probing = false
    internal fun probe(on: Boolean) {
        if (on == probing) return
        probing = on
        if (on) nearer() else farther()
    }

    /** Over when the photo stands at that scale. */
    internal suspend fun arrived() { while (Loop.runs("zoom")) awaitFrame() }

    /** The view is the user's from here on, or another photo's: nothing returns. */
    private fun nearOver() {
        main.removeCallbacks(fartherLater)
        if (near == Near.NO) return
        near = Near.NO
        Loop.stop("zoom")
    }

    /** A finger came down on the photo: a glide the user had asked for stops under it. */
    internal fun touched() { if (near == Near.NO) Loop.stop("zoom") }

    // ---- The render scale of a drag

    private var dragging = false
    /** A lower scale asked for by the tests; else Perf decides. */
    internal var ownTier = 2f

    private fun onDrag(d: DragEvent) {
        dragging = d.on
        if (!d.on) {
            farther()
            if (engine.getRenderScale() != 1f) { engine.setRenderScale(1f); Loop.request() }
            return
        }
        Gestures.dropTap()
        endTimed()
        if (d.id == FORMAT) nearer()
        val tier = min(Perf.tier, ownTier)
        // grain is drawn true (its contrast follows the scale), and so is a photo at 1:1 or closer
        if (tier >= 2f || d.id == "grain" || d.id == "grainSize" || zoomNow >= whole() - 1e-6f) return
        engine.setRenderScale(tier / 2)
        Loop.request()
    }

    // ---- The histogram

    private var reading: Job? = null
    private val readHist = Runnable {
        if (!State.settings.histogram || !engine.hasSource() || engine.isLost() || busyNow()) return@Runnable
        reading = Shell.scope.launch {
            val h = try { engine.readHistogram() } catch (e: CancellationException) { throw e } catch (e: Exception) { return@launch }
            if (!h.isEmpty && !busyNow()) hist = h
        }
    }
    /** A later event asks again: the last finger up, the end of a hold or of «Проявление». */
    private fun busyNow() = held != null || back || developing != null || cmp != 0f || Pointers.n > 0

    private fun histSoon() {
        main.removeCallbacks(readHist)
        reading?.cancel()
        if (!State.settings.histogram) { hist = null; return }
        main.postDelayed(readHist, 150)
    }

    /** One line about the stage for the tests. */
    internal fun report() = "zoom ${engine.getView()} near $near tag $zoomOn ${zoomText} | hold $holding '$tagText' $tagOn band $bandOn | photo ${engine.imageRect()} hair $hairOn" +
        " | free $free | vis $vis pic $pic | cmp $cmp | scale ${engine.getRenderScale()} tier $ownTier | frame ${engine.frameMs()} ms | away ${Drawer.away} out ${Drawer.out} hidden ${Page.hidden}" +
        " | ${Pull.report()} | shots ${shots.keys.toList()} | proba ${Proba.isOpen} ${Proba.ms} ms | busy $busyWhy"

    private const val SHOT = 192

    /** Covers the window, under the interface. */
    @Composable
    fun Layer(L: Layout) = StageLayer(L)
}
