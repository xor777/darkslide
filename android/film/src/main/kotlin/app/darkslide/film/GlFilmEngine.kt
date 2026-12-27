package app.darkslide.film

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/** The engine's own EGL: one ES 3.0 context, a 1 x 1 pbuffer to stay current without a window. */
internal class Egl {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var config: EGLConfig? = null
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE

    val hasContext: Boolean get() = context != EGL14.EGL_NO_CONTEXT
    val hasWindow: Boolean get() = window != EGL14.EGL_NO_SURFACE

    fun init() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) throw FilmEngineException("EGL: no display")
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw FilmEngineException("EGL: cannot initialise")
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 0, EGL14.EGL_STENCIL_SIZE, 0,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) || count[0] < 1 || configs[0] == null) {
            throw FilmEngineException("EGL: no RGBA8888 configuration for OpenGL ES 3")
        }
        config = configs[0]
        createContext()
    }

    fun createContext() {
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
        if (context == null || context == EGL14.EGL_NO_CONTEXT) {
            context = EGL14.EGL_NO_CONTEXT
            throw FilmEngineException("EGL: no OpenGL ES 3.0 context (0x${EGL14.eglGetError().toString(16)})")
        }
        pbuffer = EGL14.eglCreatePbufferSurface(
            display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
        )
        if (pbuffer == null || pbuffer == EGL14.EGL_NO_SURFACE) {
            pbuffer = EGL14.EGL_NO_SURFACE
            throw FilmEngineException("EGL: no pbuffer (0x${EGL14.eglGetError().toString(16)})")
        }
        if (!makeCurrent()) throw FilmEngineException("EGL: cannot make the context current (0x${EGL14.eglGetError().toString(16)})")
    }

    /** Makes the context current on the window when there is one, on the pbuffer otherwise. */
    fun makeCurrent(): Boolean {
        if (!hasContext) return false
        val s = if (hasWindow) window else pbuffer
        return EGL14.eglMakeCurrent(display, s, s, context)
    }

    fun createWindow(surface: Surface): Boolean {
        destroyWindow()
        if (!hasContext || !surface.isValid) return false
        window = try {
            EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        } catch (e: RuntimeException) {
            null
        } ?: EGL14.EGL_NO_SURFACE
        if (window == EGL14.EGL_NO_SURFACE) {
            Log.w(TAG, "EGL: no window surface (0x${EGL14.eglGetError().toString(16)})")
            makeCurrent()
            return false
        }
        return makeCurrent()
    }

    fun destroyWindow() {
        if (!hasWindow) return
        if (hasContext) EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
        EGL14.eglDestroySurface(display, window)
        window = EGL14.EGL_NO_SURFACE
    }

    /** Size of the buffer GL really draws into: [w, h]. */
    fun windowSize(): IntArray {
        val v = IntArray(2)
        if (hasWindow) {
            EGL14.eglQuerySurface(display, window, EGL14.EGL_WIDTH, v, 0)
            EGL14.eglQuerySurface(display, window, EGL14.EGL_HEIGHT, v, 1)
        }
        return v
    }

    /** Returns EGL14.EGL_SUCCESS or the error. */
    fun swap(): Int {
        if (!hasWindow) return EGL14.EGL_BAD_SURFACE
        return if (EGL14.eglSwapBuffers(display, window)) EGL14.EGL_SUCCESS else EGL14.eglGetError()
    }

    /** Drops the context and its surfaces (a lost context, or the end). */
    fun destroyContext() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (hasWindow) EGL14.eglDestroySurface(display, window)
        if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
        if (hasContext) EGL14.eglDestroyContext(display, context)
        window = EGL14.EGL_NO_SURFACE
        pbuffer = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
    }

    fun release() {
        destroyContext()
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglReleaseThread()
            // the display is shared with the rest of the process (the UI toolkit): not terminated
            display = EGL14.EGL_NO_DISPLAY
        }
    }

    private companion object { const val TAG = "FilmEngine" }
}

/**
 * The renderer behind FilmEngine: its own EGL context and render thread. Calls arrive on the main
 * thread, are kept there for the getters and handed to the render thread in order.
 *
 * Films are drawn from the curves of the catalogue. With [drawByProfile] those that have a measured profile are drawn from
 * its tables instead; every picture then takes its tables first ([orderOf], [ProfileTables]) and gives them back when it is
 * done. What is drawn how is decided at the call, once for the whole picture.
 */
internal class GlFilmEngine(
    override val appContext: Context,
    override val catalogue: Catalogue,
    shaders: ShaderSources,
) : FilmEngine, EngineInternals, SurfaceHolder.Callback {

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("film-render").apply { start() }
    private val gl = Handler(thread.looper)
    private val glDispatcher = gl.asCoroutineDispatcher("film-render")

    // --- main thread ---
    private val state = EngineState(catalogue)
    private var view: SurfaceView? = null
    private var viewW = 0
    private var viewH = 0
    @Volatile private var mainSource: Source? = null
    @Volatile private var released = false
    @Volatile private var lost = true
    @Volatile private var maxTexture = LookMaths.MAX_SOURCE_EDGE
    @Volatile private var infoMap: Map<String, String> = emptyMap()

    /** What the frames are drawn from: the settings as they were at the last requestRender(). */
    private class Shown(
        val source: Source?, val film: Film, val paper: Paper?, val params: Params,
        val strength: Double, val compare: Double, val padding: Padding,
        val zoom: Double, val cx: Double, val cy: Double, val scale: Float,
        /** What the look needs of the tables; null: nothing. */
        val order: Order?,
    ) {
        /** These tables, set before the frames see it. Null with an [order]: they cannot be had, and the film is drawn by the catalogue. */
        var own: Measured? = null
        /** The photo as it is, while the tables of the first look take their time. */
        var plain = false
        val at = System.nanoTime()
    }

    @Volatile private var shown: Shown? = null

    /** Null until films are first drawn by their profiles. */
    @Volatile private var tables: ProfileTables? = null
    @Volatile private var byProfile = false
    /** The settings that go to the frames as soon as their tables are there. Until then the frames keep the look before. */
    @Volatile private var waiting: Shown? = null
    private var asked = false
    /** From the asking for a look to the end of its first frame, ms; for info(). */
    @Volatile private var lookMs = 0f
    @Volatile private var lastFrameMs = 0f

    // --- render thread ---
    private val egl = Egl()
    private val renderer = GlRenderer(shaders)
    private var rSource: GlRenderer.GlSource? = null
    /** The object given to the last setSource that has reached this thread, uploaded or not. */
    private var rDef: Source? = null
    /** A frame was asked for whose picture is still waiting for its upload. */
    private var frameOwed = false
    /** What the frame before this one was drawn with. */
    private var drawn: Order? = null
    private var rSurface: Surface? = null
    private var contextSerial = 0
    private val renderPending = AtomicBoolean(false)

    override var onChange: ((kind: String) -> Unit)? = null

    /** Creates the context and the programs; false when this device cannot run the renderer. */
    fun start(): Boolean {
        var ok = false
        runOnGl(5000) {
            try {
                egl.init()
                renderer.build()
                maxTexture = renderer.maxTexture
                lost = false
                publishInfo()
                ok = true
            } catch (e: Throwable) {
                Log.e(TAG, "the renderer could not start: ${e.message}", e)
                runCatching { egl.release() }
            }
        }
        if (!ok) thread.quitSafely()
        return ok
    }

    /** Runs a block on the render thread and waits for it. */
    private fun runOnGl(timeoutMs: Long, block: () -> Unit): Boolean {
        if (Looper.myLooper() == thread.looper) { block(); return true }
        val done = CountDownLatch(1)
        if (!gl.post { try { block() } finally { done.countDown() } }) return false
        return done.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun notify(kind: String) {
        main.post {
            try { onChange?.invoke(kind) } catch (e: Throwable) { Log.e(TAG, "onChange failed", e) }
        }
    }

    private fun publishInfo() {
        val size = egl.windowSize()
        infoMap = mapOf(
            "renderer" to renderer.rendererName,
            "glowTargets" to if (renderer.rgba8) "rgba8" else "rgba16f",
            "glowSize" to (rSource?.pyramid?.let { "${it.w}x${it.h}" } ?: ""),
            "mipmaps" to if (renderer.renderMips) "render" else "driver",
            "maxTextureSize" to renderer.maxTexture.toString(),
            "backingStore" to "${size[0]}x${size[1]}",
            "source" to (rSource?.let { "${it.width}x${it.height} held ${it.heldEdge}" } ?: ""),
            "lost" to lost.toString(),
        ) + (tables?.let { t ->
            val (kept, used) = t.count()
            mapOf(
                "model" to model,
                "tables" to "$kept kept, $used in use, ${renderer.tableTextures} textures of ${renderer.liveTextures} in the context",
                "tableFilter" to (renderer.tableFilter ?: ""),
                "newLook" to "%.1f ms".format(java.util.Locale.ROOT, lookMs),
            )
        } ?: emptyMap())
    }

    // --- surface -----------------------------------------------------------------------------

    override fun attach(surfaceView: SurfaceView) {
        if (released) return
        if (view === surfaceView) return
        detach()
        view = surfaceView
        val holder = surfaceView.holder
        holder.addCallback(this)
        val surface = holder.surface
        if (surface != null && surface.isValid) {
            val frame = holder.surfaceFrame
            surfaceCreated(holder)
            surfaceChanged(holder, 0, frame.width(), frame.height())
        }
    }

    override fun detach() {
        val v = view ?: return
        v.holder.removeCallback(this)
        view = null
        dropWindow()
        viewW = 0
        viewH = 0
    }

    private fun dropWindow() {
        runOnGl(2000) {
            rSurface = null
            egl.destroyWindow()
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val surface = holder.surface
        gl.post {
            rSurface = surface
            if (!lost) egl.createWindow(surface)
        }
        requestRender()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        viewW = width
        viewH = height
        clampView()
        publish()
        // the frame of the new size must be there when this returns, or the old one is stretched
        runOnGl(500) { drawFrame() }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // the surface must not be touched after this returns
        dropWindow()
    }

    // --- settings ----------------------------------------------------------------------------

    override fun setSource(base: Bitmap, emissive: Bitmap?, emissiveGain: Float, expand: Float?, undoContrast: Float) {
        require(!base.isRecycled && base.width > 0 && base.height > 0) { "setSource: the base picture is empty" }
        require(emissive == null || (!emissive.isRecycled && emissive.width > 0)) { "setSource: the emissive layer is empty" }
        val def = Source(base, emissive, emissiveGain, expand, undoContrast)
        mainSource = def
        clampView()
        gl.post {
            val old = rSource
            val next = GlRenderer.GlSource(def)
            rSource = next
            rDef = def
            if (lost) return@post           // uploaded when the context is back
            egl.makeCurrent()
            if (old != null) renderer.free(old)
            try {
                renderer.upload(next, LookMaths.MAX_SOURCE_EDGE)
                publishInfo()
                if (frameOwed) postFrame()
            } catch (e: Throwable) {
                Log.e(TAG, "setSource: ${e.message}", e)
                sourceLost(next)
            }
        }
    }

    /** The picture could not be uploaded: the engine has none, and says so. */
    private fun sourceLost(src: GlRenderer.GlSource) {
        if (rSource === src) rSource = null
        main.post {
            if (mainSource === src.def) mainSource = null
            try { onChange?.invoke(EngineChange.SOURCE_LOST) } catch (e: Throwable) { Log.e(TAG, "onChange failed", e) }
        }
        postFrame()
    }

    override fun hasSource(): Boolean = mainSource != null

    override fun setLook(filmId: String?, paperId: String?) {
        state.setLook(filmId, paperId)
    }

    override fun getLook(): Look = state.look()

    override fun setParams(params: Params) {
        state.params = params
    }

    override fun getParams(): Params = state.params

    override fun defaultsFor(filmId: String, paperId: String?): Params = ParamsCodec.defaultsFor(catalogue.filmById(filmId))

    override fun setCompare(t: Float) {
        state.compare = if (t.isFinite()) t.coerceIn(0f, 1f) else 0f
    }

    override fun setStrength(s: Float) {
        if (s.isFinite()) state.strength = s.coerceIn(0f, 1f)
    }

    override fun getStrength(): Float = state.strength

    override fun setPadding(padding: Padding) {
        state.padding = LookMaths.readPadding(padding)
        clampView()
    }

    override fun getPadding(): Padding = state.padding

    private fun heldEdge(s: Source): Int =
        minOf(maxOf(s.base.width, s.base.height), LookMaths.MAX_SOURCE_EDGE, maxTexture)

    private fun clampView() {
        val s = mainSource
        if (viewW <= 0 || viewH <= 0) {
            // no size yet: there is no area to clamp to, and the view asked for must survive until there is
            state.zoom = maxOf(1.0, state.zoom)
            state.cx = LookMaths.clamp(state.cx, 0.0, 1.0)
            state.cy = LookMaths.clamp(state.cy, 0.0, 1.0)
            return
        }
        val v = LookMaths.clampView(
            viewW, viewH, s?.base?.width ?: 0, s?.base?.height ?: 0, if (s != null) heldEdge(s) else 1,
            state.zoom, state.cx, state.cy, state.padding,
        )
        state.zoom = v[0]
        state.cx = v[1]
        state.cy = v[2]
    }

    override fun setView(zoom: Float?, cx: Float?, cy: Float?) {
        if (zoom != null && zoom.isFinite()) state.zoom = zoom.toDouble()
        if (cx != null && cx.isFinite()) state.cx = cx.toDouble()
        if (cy != null && cy.isFinite()) state.cy = cy.toDouble()
        clampView()
    }

    override fun getView(): ViewState {
        val s = mainSource
        return state.view(
            if (s == null) 8.0 else LookMaths.maxZoom(viewW, viewH, s.base.width, s.base.height, heldEdge(s), state.padding),
        )
    }

    override fun imageRect(): RectF {
        val s = mainSource
        if (s == null || viewW <= 0 || viewH <= 0) return RectF()
        val r = LookMaths.deviceRect(viewW, viewH, s.base.width, s.base.height, state.zoom, state.cx, state.cy, state.padding)
        return RectF(r[0].toFloat(), r[1].toFloat(), (r[0] + r[2]).toFloat(), (r[1] + r[3]).toFloat())
    }

    override fun imageRect(padding: Padding, zoom: Float, cx: Float, cy: Float): RectF {
        val s = mainSource
        if (s == null || viewW <= 0 || viewH <= 0) return RectF()
        val r = placed(s, LookMaths.readPadding(padding), zoom.toDouble(), cx.toDouble(), cy.toDouble())
        return RectF(r[0].toFloat(), r[1].toFloat(), (r[0] + r[2]).toFloat(), (r[1] + r[3]).toFloat())
    }

    /** Where a picture sits with a padding and a view of its own, clamped as setView does: [x, y, w, h]. Main thread. */
    private fun placed(s: Source, pad: Padding, zoom: Double, cx: Double, cy: Double): DoubleArray {
        val v = LookMaths.clampView(viewW, viewH, s.base.width, s.base.height, heldEdge(s), zoom, cx, cy, pad)
        return LookMaths.deviceRect(viewW, viewH, s.base.width, s.base.height, v[0], v[1], v[2], pad)
    }

    override fun setRenderScale(scale: Float) {
        if (scale.isFinite()) state.renderScale = scale.coerceIn(0.25f, 1f)
    }

    override fun getRenderScale(): Float = state.renderScale

    override fun frameMs(): Float = lastFrameMs

    // --- drawing -----------------------------------------------------------------------------

    /**
     * Hands the settings over to the frames, all of them at once. A look whose cubes are not there yet waits with everything
     * that goes with it, so that no frame has the film of one look with the grain of another. Main thread.
     */
    private fun publish() {
        val next = Shown(
            mainSource, state.film, state.paper, state.params, state.strength.toDouble(), state.compare.toDouble(),
            state.padding, state.zoom, state.cx, state.cy, state.renderScale, orderOf(state.film, state.paper, state.params),
        )
        val order = next.order ?: return show(next, null)
        val now = shown?.own?.takeIf { it.order == order } ?: tables!!.now(order)
        if (now != null) return show(next, now)
        waiting = next
        if (next.source == null) show(Shown(null, next.film, next.paper, next.params, 1.0, 0.0, next.padding, 1.0, 0.5, 0.5, 1f, null), null, last = false)
        else if (shown?.source == null) main.postDelayed(plain, PLAIN_AFTER)
        ask()
    }

    /** [last]: nothing is waited for any more. */
    private fun show(next: Shown, own: Measured?, last: Boolean = true) {
        next.own = own
        val before = shown?.own
        shown = next
        if (before !== own) before?.close()
        if (!last) return
        waiting = null
        main.removeCallbacks(plain)
    }

    /** One order at a time: what is wanted by the time it is done is asked for next, what was wanted in between never. */
    private fun ask() {
        if (asked) return
        asked = true
        tables!!.later({ waiting?.order }) { order, made -> main.post { arrived(order, made) } }
    }

    private fun arrived(order: Order?, made: Result<Measured>?) {
        asked = false
        val next = waiting
        if (released || next == null || next.order != order) {
            made?.getOrNull()?.close()
            if (!released && next != null) ask()
            return
        }
        made?.exceptionOrNull()?.let { Log.e(TAG, "$order is drawn from the curves of the catalogue: ${it.message}", it) }
        show(next, made?.getOrNull())
        postFrame()
    }

    /** There has been no picture yet, and the tables let the photo wait: it is shown as it is until they come. */
    private val plain = Runnable {
        val w = waiting
        if (w?.source == null || shown?.source != null) return@Runnable
        Log.i(TAG, "the photo is shown as it is until the tables of ${w.order} are there")
        show(Shown(w.source, w.film, w.paper, w.params, w.strength, w.compare, w.padding, w.zoom, w.cx, w.cy, w.scale, null).also { it.plain = true }, null, last = false)
        postFrame()
    }

    // --- models ------------------------------------------------------------------------------

    /** What a film needs of the tables; null when it is drawn from the curves of the catalogue. */
    private fun orderOf(film: Film, paper: Paper?, p: Params): Order? =
        if (byProfile) tables?.pairOf(film, paper)?.let { Order(it, p) } else null

    override val model: String get() = if (byProfile) "profile" else super.model

    /** From now on films that have a measured profile are drawn from it, or none is. Main thread. */
    internal fun drawByProfile(on: Boolean) {
        if (released || on == byProfile) return
        if (on && tables == null) {
            tables = ProfileTables({ name -> appContext.assets.open(name).use { it.readBytes() } }) { t -> gl.post { if (!lost && !released && egl.makeCurrent()) renderer.drop(t) } }
        }
        byProfile = on
        if (on) gl.post { prepareTables() }                  // every time: what refused the programs once does so again
    }

    /** The programs take their time to compile: it starts beside the first tables. A GPU that refuses them has the catalogue. */
    private fun prepareTables() {
        if (lost || released || !egl.makeCurrent()) return
        try { renderer.prepareTables() } catch (e: Throwable) {
            Log.e(TAG, "films are drawn from the curves of the catalogue: ${e.message}", e)
            main.post { drawByProfile(false); if (!released) requestRender() }
        }
    }

    override fun requestRender() {
        publish()
        postFrame()
    }

    /** A frame from what is published already. Any thread. */
    private fun postFrame() {
        if (released) return
        if (renderPending.compareAndSet(false, true)) gl.post { drawFrame() }
    }

    /** One frame on the window, by the same render function the export uses. Render thread. */
    private fun drawFrame() {
        renderPending.set(false)            // before 'shown' is read: what is published after this asks again
        if (released || lost || !egl.hasWindow) return
        val s = shown ?: return
        // the picture of this frame is still queued for its upload: the frame follows it
        frameOwed = s.source != null && s.source !== rDef
        if (frameOwed) return
        val t0 = System.nanoTime()
        if (!egl.makeCurrent()) { eglFailed(EGL14.eglGetError()); return }
        val size = egl.windowSize()
        val w = size[0]
        val h = size[1]
        if (w <= 0 || h <= 0) return
        val src = if (s.source == null) null else rSource?.takeIf { it.uploaded }
        val rect = if (src != null) {
            LookMaths.deviceRect(w, h, src.width, src.height, s.zoom, s.cx, s.cy, s.padding)
        } else {
            doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        }
        try {
            var bw = w
            var bh = h
            var low: GlRenderer.Target? = null
            if (s.scale < 1f && src != null) {
                // fewer pixels: drawn into a smaller target of the same proportions, then stretched
                bw = maxOf(1, Math.round(w * s.scale))
                bh = maxOf(1, Math.round(h * s.scale))
                low = renderer.reducedTarget(bw, bh)
                val sx = bw / w.toDouble()
                val sy = bh / h.toDouble()
                val full = LookMaths.placeExact(w, h, src.width, src.height, s.zoom, s.cx, s.cy, s.padding)
                rect[0] = LookMaths.jsRound(full[0] * sx)
                rect[1] = LookMaths.jsRound(full[1] * sy)
                rect[2] = full[2] * sx
                rect[3] = full[3] * sy
            } else {
                renderer.dropReduced()
            }
            renderer.render(
                src, s.film, s.paper, s.params, low?.fbo ?: 0, bw, bh, rect, flipY = true, background = BACKGROUND,
                original = if (s.plain) 1.0 else LookMaths.originalShare(s.strength, s.compare), own = s.own,
            )
            if (low != null) renderer.stretchToWindow(low, w, h)
        } catch (e: Throwable) {
            Log.e(TAG, "a frame failed: ${e.message}", e)
            return
        }
        val code = egl.swap()
        val t1 = System.nanoTime()
        lastFrameMs = (t1 - t0) / 1e6f
        if (s.own?.order != drawn) {
            drawn = s.own?.order
            if (drawn != null) lookMs = (t1 - s.at) / 1e6f
        }
        if (code != EGL14.EGL_SUCCESS) eglFailed(code)
    }

    private fun eglFailed(code: Int) {
        if (code == EGL14.EGL_CONTEXT_LOST) {
            contextLost()
        } else {
            // the window went away under us: wait for the next surface
            Log.w(TAG, "EGL error 0x${code.toString(16)}; the window surface is dropped")
            egl.destroyWindow()
        }
    }

    /** The context is gone: every GL object with it. The source is kept and uploaded again. Render thread. */
    private fun contextLost() {
        contextSerial++
        lost = true
        renderer.forgetAll()
        rSource?.let(renderer::forget)
        egl.destroyContext()
        publishInfo()
        notify(EngineChange.LOST)
        gl.post { restoreContext() }
    }

    private fun restoreContext() {
        if (released || !lost) return
        try {
            egl.createContext()
            renderer.build(forceRgba8, filter = forceFilter)
            maxTexture = renderer.maxTexture
        } catch (e: Throwable) {
            Log.e(TAG, "the context could not be rebuilt: ${e.message}", e)
            runCatching { egl.destroyContext() }
            return                                  // isLost() stays true, as in the web engine
        }
        lost = false
        rSurface?.let { if (it.isValid) egl.createWindow(it) }
        val src = rSource
        var complete = true
        if (src != null) {
            try {
                renderer.upload(src, LookMaths.MAX_SOURCE_EDGE)
            } catch (e: Throwable) {
                Log.e(TAG, "the picture could not be uploaded again: ${e.message}", e)
                complete = false
                rSource = null
                main.post { if (mainSource === src.def) mainSource = null }
            }
        }
        if (byProfile) prepareTables()
        publishInfo()
        postFrame()
        notify(if (complete) EngineChange.RESTORED else EngineChange.SOURCE_LOST)
    }

    /** For tests (FilmDebug, extra "lose"): throws the context away as a lost one would go. */
    internal fun debugLoseContext() {
        gl.post { if (!lost && !released) contextLost() }
    }

    /** For tests (FilmDebug, extra "dither"). */
    internal fun debugDither(on: Boolean) { gl.post { renderer.dither = on } }

    /** For tests (FilmDebug, extra "tableDelay"). */
    internal fun debugTableDelay(ms: Long) { tables?.delay = ms }

    private var forceRgba8 = false
    private var forceFilter: TableFilter.Force? = null

    /** For tests (FilmDebug, extras "glow" and "tableFilter"): everything is built anew, as after a lost context, in this way. */
    internal fun debugBuild(rgba8: Boolean, filter: TableFilter.Force?) {
        gl.post {
            if (rgba8 == forceRgba8 && filter == forceFilter || released) return@post
            forceRgba8 = rgba8
            forceFilter = filter
            if (!lost) contextLost()
        }
    }

    override fun isLost(): Boolean = lost

    override fun info(): Map<String, String> {
        runOnGl(500) { if (!released) publishInfo() }
        return infoMap
    }

    // --- export ------------------------------------------------------------------------------

    override suspend fun export(maxEdge: Int, source: Source?, onProgress: ((Float) -> Unit)?): Bitmap {
        if (released) throw FilmEngineException("export: the engine has been released")
        // the look and the parameters of this moment, whatever is set while the tiles are rendered
        val film = state.film
        val paper = state.paper
        val params = state.params
        val original = LookMaths.originalShare(state.strength.toDouble(), 0.0)
        val order = orderOf(film, paper, params)
        val shot = mainSource
        if (source == null && shot == null) throw FilmEngineException("export: no source has been set")
        return tables.holding(listOf(order)) { (own) -> withContext(glDispatcher) {
            if (released) throw FilmEngineException("export: the engine has been released")
            if (lost || !renderer.built) throw FilmEngineException("export: there is no OpenGL context")
            egl.makeCurrent()
            val serial = contextSerial
            val given = source != null
            val src = if (source != null) {
                GlRenderer.GlSource(source).also { renderer.upload(it, renderer.maxTexture) }
            } else {
                ready("export", shot!!)
            }
            var out: Bitmap? = null
            var tileBitmap: Bitmap? = null
            var done = false
            try {
                val size = Tiles.exportSize(src.width, src.height, maxEdge, src.heldEdge)
                val w = size[0]
                val h = size[1]
                out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                val copy = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC); isFilterBitmap = false; isDither = false }
                val tiles = Tiles.tiles(w, h, renderer.scratchEdge())
                val whole = doubleArrayOf(0.0, 0.0, w.toDouble(), h.toDouble())
                for ((i, t) in tiles.withIndex()) {
                    coroutineContext.ensureActive()
                    if (released) throw FilmEngineException("export: the engine has been released")
                    if (lost || contextSerial != serial) throw FilmEngineException("export: the OpenGL context was lost during the export")
                    if (!given && rSource !== src) throw FilmEngineException("export: the source was replaced during the export")
                    egl.makeCurrent()
                    val pixels = renderer.renderTile(src, film, paper, params, own, original, whole, t)
                    var tb = tileBitmap
                    if (tb == null || tb.width != t.w || tb.height != t.h) {
                        tb?.recycle()
                        tb = Bitmap.createBitmap(t.w, t.h, Bitmap.Config.ARGB_8888)
                        tileBitmap = tb
                    }
                    tb.copyPixelsFromBuffer(pixels)
                    canvas.drawBitmap(tb, t.x.toFloat(), t.y.toFloat(), copy)
                    if (onProgress != null) {
                        val f = (i + 1f) / tiles.size
                        main.post { onProgress(f) }
                    }
                    yield()                         // the screen's frames take their turn between tiles
                }
                done = true
                out
            } finally {
                tileBitmap?.recycle()
                if (!done) out?.recycle()
                if (given && !lost && contextSerial == serial && !released) {
                    egl.makeCurrent()
                    renderer.free(src)
                }
                postFrame()
            }
        } }
    }

    // --- reading back ------------------------------------------------------------------------

    /** Makes the context current. Render thread. */
    private fun enter(name: String) {
        if (released) throw FilmEngineException("$name: the engine has been released")
        if (lost || !renderer.built) throw FilmEngineException("$name: there is no OpenGL context")
        if (!egl.makeCurrent()) throw FilmEngineException("$name: the OpenGL context is not available")
    }

    /** The source on the GPU, with the context current. Render thread. */
    private fun ready(name: String): GlRenderer.GlSource {
        enter(name)
        return rSource?.takeIf { it.uploaded } ?: throw FilmEngineException("$name: no source has been set")
    }

    /** The same for a call that was made of [asked]: while it waited for tables another picture may have come. */
    private fun ready(name: String, asked: Source): GlRenderer.GlSource =
        ready(name).also { if (it.def !== asked) throw FilmEngineException("$name: the source was replaced on the way") }

    override suspend fun renderThumbs(list: List<Thumb>, size: Int): List<Bitmap> {
        val asked = mainSource ?: throw FilmEngineException("renderThumbs: no source has been set")
        val jobs = list.map(state::thumbJob)
        return tables.holding(jobs.map { orderOf(it.film, it.paper, it.p) }) { own ->
            withContext(glDispatcher) {
                val src = ready("renderThumbs", asked)
                renderer.drawThumbs(src, jobs.zip(own) { j, o -> j.with(o) }, size.coerceIn(1, renderer.scratchEdge()))
            }
        }
    }

    override suspend fun renderSmall(list: List<Small>, edge: Int): List<Bitmap?> {
        val orders = list.map { s -> catalogue.filmById(s.filmId)?.let { orderOf(it, catalogue.paperFor(it, s.paperId), s.params) } }
        return withContext(glDispatcher) {
            list.mapIndexed { i, s ->
                if (i > 0) yield()                      // the screen's frames take their turn, and a cancelled call ends
                enter("renderSmall")
                val film = catalogue.filmById(s.filmId) ?: return@mapIndexed null
                val strength = if (s.strength.isFinite()) s.strength.coerceIn(0f, 1f) else 1f
                try {
                    tables.holding(listOf(orders[i])) { (own) ->
                        enter("renderSmall")            // the frames had their turn while the tables were built
                        renderer.drawSmall(
                            s.source, film, catalogue.paperFor(film, s.paperId), s.params.copy(grain = 0f), own,
                            LookMaths.originalShare(strength.toDouble(), 0.0), edge.coerceIn(1, renderer.scratchEdge()),
                        )
                    }
                } catch (e: FilmEngineException) {
                    enter("renderSmall")            // without a context nothing can be drawn, and the whole call says so
                    Log.w(TAG, "renderSmall: ${e.message}")
                    null
                }
            }
        }
    }

    private class Piece(val rect: Rect, val image: DoubleArray, val params: Params, val original: Double)

    override suspend fun renderView(parts: List<ViewPart>): List<ViewPicture> {
        val s = mainSource ?: throw FilmEngineException("renderView: no source has been set")
        val vw = viewW
        val vh = viewH
        if (vw <= 0 || vh <= 0) throw FilmEngineException("renderView: the view has no size yet")
        val film = state.film
        val paper = state.paper
        val pieces = parts.map { part ->
            val own = part.padding != null
            val image = placed(
                s, part.padding?.let(LookMaths::readPadding) ?: state.padding,
                part.zoom?.toDouble() ?: if (own) 1.0 else state.zoom,
                part.cx?.toDouble() ?: if (own) 0.5 else state.cx,
                part.cy?.toDouble() ?: if (own) 0.5 else state.cy,
            )
            val r = part.rect?.let(::Rect) ?: Rect(
                image[0].toInt(), image[1].toInt(),
                LookMaths.jsRound(image[0] + image[2]).toInt(), LookMaths.jsRound(image[1] + image[3]).toInt(),
            )
            require(r.intersect(0, 0, vw, vh)) { "renderView: ${part.rect} lies outside the view" }
            val strength = part.strength?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: state.strength
            Piece(r, image, part.params ?: state.params, LookMaths.originalShare(strength.toDouble(), 0.0))
        }
        val out = ArrayList<ViewPicture>()
        var done = false
        try {
            tables.holding(pieces.map { orderOf(film, paper, it.params) }) { own -> withContext(glDispatcher) {
                val edge = ready("renderView").let { renderer.scratchEdge() }
                for ((i, piece) in pieces.withIndex()) {
                    coroutineContext.ensureActive()
                    val r = piece.rect
                    val bitmap = Bitmap.createBitmap(r.width(), r.height(), Bitmap.Config.ARGB_8888)
                    out.add(ViewPicture(r, bitmap))
                    val canvas = Canvas(bitmap)
                    val tiles = Tiles.tiles(r.width(), r.height(), edge)
                    for (t in tiles) {
                        val src = ready("renderView", s)
                        val at = Tiles.Tile(r.left + t.x, r.top + t.y, t.w, t.h)
                        val pixels = renderer.renderTile(src, film, paper, piece.params, own[i], piece.original, piece.image, at, BACKGROUND)
                        if (tiles.size == 1) {
                            bitmap.copyPixelsFromBuffer(pixels)
                        } else {
                            val tb = Bitmap.createBitmap(t.w, t.h, Bitmap.Config.ARGB_8888)
                            tb.copyPixelsFromBuffer(pixels)
                            canvas.drawBitmap(tb, t.x.toFloat(), t.y.toFloat(), null)
                            tb.recycle()
                        }
                    }
                    yield()                         // the screen's frames take their turn between the pieces
                }
            } }
            done = true
            return out
        } finally {
            if (!done) out.forEach { it.bitmap.recycle() }
        }
    }

    override suspend fun readHistogram(): Histogram {
        if (mainSource == null || released) return Histogram.empty()
        val film = state.film
        val paper = state.paper
        val params = state.params.copy(grain = 0f)
        val original = LookMaths.originalShare(state.strength.toDouble(), 0.0)
        return tables.holding(listOf(orderOf(film, paper, params))) { (own) -> withContext(glDispatcher) {
            if (released || lost || rSource?.uploaded != true) return@withContext Histogram.empty()
            val src = ready("readHistogram")
            val long = maxOf(src.width, src.height).toDouble()
            val w = maxOf(1, LookMaths.jsRound(LookMaths.HISTOGRAM_EDGE * src.width / long).toInt())
            val h = maxOf(1, LookMaths.jsRound(LookMaths.HISTOGRAM_EDGE * src.height / long).toInt())
            val px = renderer.renderTile(
                src, film, paper, params, own, original,
                doubleArrayOf(0.0, 0.0, w.toDouble(), h.toDouble()), Tiles.Tile(0, 0, w, h), dither = false,
            )
            val b = LookMaths.histogram(px, w * h)
            Histogram(b[0], b[1], b[2], b[3])
        } }
    }

    // --- end ---------------------------------------------------------------------------------

    override fun release() {
        if (released) return
        view?.holder?.removeCallback(this)
        view = null
        released = true
        mainSource = null
        onChange = null
        main.removeCallbacks(plain)
        tables?.shut()
        gl.post {
            try {
                if (!lost && egl.makeCurrent()) {
                    rSource?.let(renderer::free)
                    renderer.destroy()
                }
            } catch (e: Throwable) {
                Log.w(TAG, "release: ${e.message}")
            }
            rSource = null
            rSurface = null
            runCatching { egl.release() }
            lost = true
        }
        thread.quitSafely()
    }

    private companion object {
        const val TAG = "FilmEngine"
        /** The field of the screen, #111111. */
        val BACKGROUND = floatArrayOf(0x11 / 255f, 0x11 / 255f, 0x11 / 255f)
        /** How long the first photo waits for the tables of its look before it is shown as it is, ms. */
        const val PLAIN_AFTER = 150L
    }
}
