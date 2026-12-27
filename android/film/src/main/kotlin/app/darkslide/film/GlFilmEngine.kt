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
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import java.util.function.Consumer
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
import kotlin.math.pow

/** What a check may turn on the bright layer (FilmDebug.bright). */
internal class BrightKnobs {
    /** Above 0: the headroom the screen is taken to give, whatever it says. */
    @Volatile var ratio = 0f
    /** Bits a channel of the layer's buffers: 8, 10, 16; 0: the first kind the device has. */
    @Volatile var bits = 0
    /** The layer is written in the primaries of Display P3, as the system's own pictures with headroom are. */
    @Volatile var wide = true
}

/** The engine's own EGL: one ES 3.0 context, a 1 x 1 pbuffer to stay current without a window. */
internal class Egl {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var config: EGLConfig? = null
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    // The last pass of a picture brighter than white (BrightLayer) draws into buffers of more bits than the window's, which
    // this context may not be made current with: it has a context of its own that shares this one's textures and programs.
    private var brightConfig: EGLConfig? = null
    private var brightContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var bright: EGLSurface = EGL14.EGL_NO_SURFACE
    /** Bits a channel of the bright surface: 8, 10 or 16 (floats); 0 while there is none. */
    var brightBits = 0; private set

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

    private fun configOf(bits: Int): EGLConfig? {
        if (bits == 8) return config
        val ext = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS) ?: ""
        if (bits == 16 && !ext.contains("EGL_EXT_pixel_format_float")) return null
        val alpha = if (bits == 10) 2 else bits
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, bits, EGL14.EGL_GREEN_SIZE, bits, EGL14.EGL_BLUE_SIZE, bits, EGL14.EGL_ALPHA_SIZE, alpha,
            EGL14.EGL_DEPTH_SIZE, 0, EGL14.EGL_STENCIL_SIZE, 0,
            if (bits == 16) EGL_COLOR_COMPONENT_TYPE_EXT else EGL14.EGL_NONE, EGL_COLOR_COMPONENT_TYPE_FLOAT_EXT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(16)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, configs.size, count, 0)) return null
        val v = IntArray(1)
        // "at least": the first that has exactly these bits
        return configs.take(count[0]).firstOrNull { c ->
            c != null && EGL14.eglGetConfigAttrib(display, c, EGL14.EGL_RED_SIZE, v, 0) && v[0] == bits &&
                EGL14.eglGetConfigAttrib(display, c, EGL14.EGL_ALPHA_SIZE, v, 0) && v[0] == alpha
        }
    }

    /**
     * A surface of [bits] a channel on [surface] for the last pass, of the first kind this device has when [bits] is 0:
     * 10 bits, floats, then the window's own 8. False when there is none; the context is current again either way.
     */
    fun createBright(surface: Surface, bits: Int): Boolean {
        destroyBright()
        if (!hasContext || !surface.isValid) return false
        for (b in if (bits == 0) intArrayOf(10, 16, 8) else intArrayOf(bits)) {
            val c = configOf(b) ?: continue
            if (brightContext != EGL14.EGL_NO_CONTEXT && c != brightConfig) {
                EGL14.eglDestroyContext(display, brightContext)
                brightContext = EGL14.EGL_NO_CONTEXT
            }
            if (brightContext == EGL14.EGL_NO_CONTEXT) {
                brightContext = EGL14.eglCreateContext(display, c, context, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
                    ?: EGL14.EGL_NO_CONTEXT
                if (brightContext == EGL14.EGL_NO_CONTEXT) { EGL14.eglGetError(); continue }
                brightConfig = c
            }
            bright = try {
                EGL14.eglCreateWindowSurface(display, c, surface, intArrayOf(EGL14.EGL_NONE), 0)
            } catch (e: RuntimeException) {
                null
            } ?: EGL14.EGL_NO_SURFACE
            if (bright != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, bright, bright, brightContext)) {
                brightBits = b
                makeCurrent()
                return true
            }
            Log.w(TAG, "EGL: no surface of $b bits for the bright layer (0x${EGL14.eglGetError().toString(16)})")
            if (bright != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, bright)
            bright = EGL14.EGL_NO_SURFACE
            makeCurrent()
        }
        return false
    }

    val hasBright: Boolean get() = bright != EGL14.EGL_NO_SURFACE

    /** The last pass's context on its surface; makeCurrent() goes back. */
    fun makeBright(): Boolean = hasBright && EGL14.eglMakeCurrent(display, bright, bright, brightContext)

    fun swapBright(): Int {
        if (!hasBright) return EGL14.EGL_BAD_SURFACE
        return if (EGL14.eglSwapBuffers(display, bright)) EGL14.EGL_SUCCESS else EGL14.eglGetError()
    }

    fun destroyBright() {
        if (!hasBright) return
        makeCurrent()
        EGL14.eglDestroySurface(display, bright)
        bright = EGL14.EGL_NO_SURFACE
        brightBits = 0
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
        if (hasBright) EGL14.eglDestroySurface(display, bright)
        if (brightContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, brightContext)
        bright = EGL14.EGL_NO_SURFACE
        brightContext = EGL14.EGL_NO_CONTEXT
        brightConfig = null
        brightBits = 0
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

    private companion object {
        const val TAG = "FilmEngine"
        const val EGL_COLOR_COMPONENT_TYPE_EXT = 0x3339
        const val EGL_COLOR_COMPONENT_TYPE_FLOAT_EXT = 0x333B
    }
}

/**
 * The renderer behind FilmEngine: its own EGL context and render thread. Calls arrive on the main
 * thread, are kept there for the getters and handed to the render thread in order.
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
    @Volatile private var bright = 0f
    /** The headroom of the screen now, as a ratio to its white; 0 while the screen says it has none to give. */
    @Volatile private var headroom = 0f
    private var watched: Display? = null
    private val headroomChanged = Consumer<Display> { d -> headroom = d.hdrSdrRatio; requestRender() }
    internal val knobs = BrightKnobs()
    @Volatile private var released = false
    @Volatile private var lost = true
    @Volatile private var maxTexture = LookMaths.MAX_SOURCE_EDGE
    @Volatile private var infoMap: Map<String, String> = emptyMap()

    /** What the frames are drawn from: the settings as they were at the last requestRender(). */
    private class Shown(
        val source: Source?, val film: Film, val paper: Paper?, val params: Params,
        val strength: Double, val compare: Double, val padding: Padding,
        val zoom: Double, val cx: Double, val cy: Double, val scale: Float,
        /** The share of the picture's brightness layer to show, and the headroom the screen gives now (0: it has none to give). */
        val bright: Float, val ratio: Float,
    )

    @Volatile private var shown: Shown? = null
    @Volatile private var lastFrameMs = 0f

    // --- render thread ---
    private val egl = Egl()
    private val renderer = GlRenderer(shaders)
    private var rSource: GlRenderer.GlSource? = null
    /** The object given to the last setSource that has reached this thread, uploaded or not. */
    private var rDef: Source? = null
    /** A frame was asked for whose picture is still waiting for its upload. */
    private var frameOwed = false
    private var rSurface: Surface? = null
    /** The SurfaceView's place among the layers of the screen: the bright layer becomes its child. */
    private var rParent: SurfaceControl? = null
    private var rLayer: BrightLayer? = null
    /** The bright layer could not be made on this device: not tried again. */
    private var brightOff = false
    private var brightSaid = ""
    private var brightSaidAt = 0L
    @Volatile private var brightInfo = "off"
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
            "bright" to brightInfo,
        )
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
        unwatch()
        dropWindow()
        viewW = 0
        viewH = 0
    }

    private fun dropWindow() {
        runOnGl(2000) {
            dropBright()
            rParent = null
            rSurface = null
            egl.destroyWindow()
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val surface = holder.surface
        val parent = view?.surfaceControl
        gl.post {
            rSurface = surface
            rParent = parent
            if (!lost) egl.createWindow(surface)
        }
        watch()
        requestRender()
    }

    /** Listens to the headroom of the screen the view is on. Main thread. */
    private fun watch() {
        val d = view?.display ?: return
        if (watched === d) return
        unwatch()
        if (!d.isHdrSdrRatioAvailable) { headroom = 0f; return }
        headroom = d.hdrSdrRatio
        d.registerHdrSdrRatioChangedListener({ main.post(it) }, headroomChanged)
        watched = d
    }

    private fun unwatch() {
        watched?.let { runCatching { it.unregisterHdrSdrRatioChangedListener(headroomChanged) } }
        watched = null
        headroom = 0f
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

    override fun setBright(share: Float) {
        if (share.isFinite()) bright = share.coerceIn(0f, 1f)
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

    /** Hands the settings over to the frames, all of them at once. Main thread. */
    private fun publish() {
        shown = Shown(
            mainSource, state.film, state.paper, state.params, state.strength.toDouble(), state.compare.toDouble(),
            state.padding, state.zoom, state.cx, state.cy, state.renderScale,
            bright, if (knobs.ratio > 0f) knobs.ratio else headroom,
        )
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
        // a picture with a brightness layer, on a screen with headroom: the frame goes to the bright layer as well
        val gain = src?.gain
        val over = if (gain != null && s.bright > 0f && s.ratio > 0f) brightLayer(w, h) else null
        val whole = rect.copyOf()
        var frame: GlRenderer.Target? = null
        try {
            var bw = w
            var bh = h
            if (s.scale < 1f && src != null) {
                // fewer pixels: drawn into a smaller target of the same proportions, then stretched
                bw = maxOf(1, Math.round(w * s.scale))
                bh = maxOf(1, Math.round(h * s.scale))
                frame = renderer.reducedTarget(bw, bh)
                val sx = bw / w.toDouble()
                val sy = bh / h.toDouble()
                val full = LookMaths.placeExact(w, h, src.width, src.height, s.zoom, s.cx, s.cy, s.padding)
                rect[0] = LookMaths.jsRound(full[0] * sx)
                rect[1] = LookMaths.jsRound(full[1] * sy)
                rect[2] = full[2] * sx
                rect[3] = full[3] * sy
            } else if (over != null) {
                frame = renderer.reducedTarget(w, h)        // the last pass reads the frame as a texture
            } else {
                renderer.dropReduced()
            }
            renderer.render(
                src, s.film, s.paper, s.params, frame?.fbo ?: 0, bw, bh, rect, flipY = true, background = BACKGROUND,
                original = LookMaths.originalShare(s.strength, s.compare),
            )
            if (frame != null) renderer.stretchToWindow(frame, w, h)
        } catch (e: Throwable) {
            Log.e(TAG, "a frame failed: ${e.message}", e)
            return
        }
        val code = egl.swap()
        if (code == EGL14.EGL_SUCCESS && over != null && frame != null && src != null && gain != null) {
            // no buffer free: this frame stays under the layer, and is drawn again when the screen gives one back
            if (over.room() && !brighten(over, frame, w, h, src, gain, whole, s)) dropBright(off = true)
        } else if (rLayer?.shown == true) {
            rLayer?.hide()                                  // after the ordinary frame is on its way
            say("off")
        }
        lastFrameMs = (System.nanoTime() - t0) / 1e6f
        if (code != EGL14.EGL_SUCCESS) eglFailed(code)
    }

    /** The bright layer of this window, made when first asked for; null when this device gives none. Render thread. */
    private fun brightLayer(w: Int, h: Int): BrightLayer? {
        if (brightOff) return null
        rLayer?.let { if (it.w == w && it.h == h && (knobs.bits == 0 || knobs.bits == egl.brightBits)) return it }
        dropBright()
        val parent = rParent?.takeIf { it.isValid } ?: return null
        var made: BrightLayer? = null
        try {
            made = BrightLayer(parent, w, h, gl) { postFrame() }
            if (!egl.createBright(made.surface, knobs.bits)) throw FilmEngineException("no surface for it")
            rLayer = made
            return made
        } catch (e: Throwable) {
            made?.release()
            egl.makeCurrent()
            if (knobs.bits != 0) {
                // a check asked for buffers this device has not: back to its own choice
                Log.w(TAG, "bright: no layer of ${knobs.bits} bits: ${e.message}")
                knobs.bits = 0
                return brightLayer(w, h)
            }
            Log.w(TAG, "bright: no layer on this device: ${e.message}")
            brightOff = true
            brightInfo = "none on this device"
            return null
        }
    }

    /**
     * The last pass: the developed frame under the brightness layer of the picture, into the bright layer, written for the
     * headroom the screen gives now. False when the layer failed. Render thread; the engine's context is current after it.
     */
    private fun brighten(
        over: BrightLayer, frame: GlRenderer.Target, w: Int, h: Int, src: GlRenderer.GlSource, gain: GainFacts, rect: DoubleArray, s: Shown,
    ): Boolean {
        // a share of the layer is that share of its stops, as in a saved file (io/Hdr.kt): of its gains and of the headroom it wants
        val full = gain.full.pow(s.bright)
        val wish = full.coerceIn(1f, MAX_HEADROOM)
        val ratio = s.ratio.coerceIn(1f, wish)
        val weight = BrightMaths.weight(ratio, gain.from.pow(s.bright), full) * s.bright
        try {
            // what this context has drawn must be there before the other one reads it
            val sync = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            GLES30.glFlush()
            if (!egl.makeBright()) throw FilmEngineException("EGL 0x${EGL14.eglGetError().toString(16)}")
            GLES30.glWaitSync(sync, 0, GLES30.GL_TIMEOUT_IGNORED)
            renderer.present(frame, w, h, src, rect, weight, ratio, knobs.wide, s.film.type == FilmType.BW)
            GLES30.glDeleteSync(sync)
            val code = egl.swapBright()
            egl.makeCurrent()
            if (code != EGL14.EGL_SUCCESS) throw FilmEngineException("EGL 0x${code.toString(16)}")
            if (!over.show(ratio, wish, knobs.wide)) return true        // no buffer this time: the ordinary frame stands in
            say("layer ${w}x$h of ${egl.brightBits} bits${if (knobs.wide) ", P3" else ""}; wish %.2f, screen %.2f, drawn for %.2f, weight %.2f".format(wish, s.ratio, ratio, weight))
            return true
        } catch (e: Throwable) {
            Log.w(TAG, "bright: the last pass failed: ${e.message}")
            egl.makeCurrent()
            return false
        }
    }

    /** Lets the bright layer go; [off]: for good, it failed. Render thread. */
    private fun dropBright(off: Boolean = false) {
        if (!lost) egl.destroyBright()
        rLayer?.release()
        rLayer = null
        if (off) { brightOff = true; say("failed") } else if (!brightOff) brightInfo = "off"
    }

    /** What the bright layer does, for info() and, twice a second at most, for the log. */
    private fun say(what: String) {
        brightInfo = what
        val now = SystemClock.uptimeMillis()
        if (what == brightSaid || (now - brightSaidAt < 500 && what.startsWith("layer") && brightSaid.startsWith("layer"))) return
        brightSaid = what
        brightSaidAt = now
        Log.i(TAG, "bright: $what")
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
        dropBright()
        publishInfo()
        notify(EngineChange.LOST)
        gl.post { restoreContext() }
    }

    private fun restoreContext() {
        if (released || !lost) return
        try {
            egl.createContext()
            renderer.build()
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
        publishInfo()
        postFrame()
        notify(if (complete) EngineChange.RESTORED else EngineChange.SOURCE_LOST)
    }

    /** For tests (FilmDebug, extra "lose"): throws the context away as a lost one would go. */
    internal fun debugLoseContext() {
        gl.post { if (!lost && !released) contextLost() }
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
        if (source == null && mainSource == null) throw FilmEngineException("export: no source has been set")
        return withContext(glDispatcher) {
            if (released) throw FilmEngineException("export: the engine has been released")
            if (lost || !renderer.built) throw FilmEngineException("export: there is no OpenGL context")
            egl.makeCurrent()
            val serial = contextSerial
            val own = source != null
            val src = if (source != null) {
                GlRenderer.GlSource(source).also { renderer.upload(it, renderer.maxTexture) }
            } else {
                rSource?.takeIf { it.uploaded } ?: throw FilmEngineException("export: no source has been set")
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
                    if (!own && rSource !== src) throw FilmEngineException("export: the source was replaced during the export")
                    egl.makeCurrent()
                    val pixels = renderer.renderTile(src, film, paper, params, original, whole, t)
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
                if (own && !lost && contextSerial == serial && !released) {
                    egl.makeCurrent()
                    renderer.free(src)
                }
                postFrame()
            }
        }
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

    override suspend fun renderThumbs(list: List<Thumb>, size: Int): List<Bitmap> {
        if (mainSource == null) throw FilmEngineException("renderThumbs: no source has been set")
        val jobs = list.map(state::thumbJob)
        return withContext(glDispatcher) {
            val src = ready("renderThumbs")
            renderer.drawThumbs(src, jobs, size.coerceIn(1, renderer.scratchEdge()))
        }
    }

    override suspend fun renderSmall(list: List<Small>, edge: Int): List<Bitmap?> = withContext(glDispatcher) {
        list.mapIndexed { i, s ->
            if (i > 0) yield()                      // the screen's frames take their turn, and a cancelled call ends
            enter("renderSmall")
            val film = catalogue.filmById(s.filmId) ?: return@mapIndexed null
            val strength = if (s.strength.isFinite()) s.strength.coerceIn(0f, 1f) else 1f
            try {
                renderer.drawSmall(
                    s.source, film, catalogue.paperFor(film, s.paperId), s.params.copy(grain = 0f),
                    LookMaths.originalShare(strength.toDouble(), 0.0), edge.coerceIn(1, renderer.scratchEdge()),
                )
            } catch (e: FilmEngineException) {
                Log.w(TAG, "renderSmall: ${e.message}")
                null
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
            withContext(glDispatcher) {
                val edge = ready("renderView").let { renderer.scratchEdge() }
                for (piece in pieces) {
                    coroutineContext.ensureActive()
                    val r = piece.rect
                    val bitmap = Bitmap.createBitmap(r.width(), r.height(), Bitmap.Config.ARGB_8888)
                    out.add(ViewPicture(r, bitmap))
                    val canvas = Canvas(bitmap)
                    val tiles = Tiles.tiles(r.width(), r.height(), edge)
                    for (t in tiles) {
                        val src = ready("renderView")
                        if (src.def !== s) throw FilmEngineException("renderView: the source was replaced on the way")
                        val at = Tiles.Tile(r.left + t.x, r.top + t.y, t.w, t.h)
                        val pixels = renderer.renderTile(src, film, paper, piece.params, piece.original, piece.image, at, BACKGROUND)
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
            }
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
        return withContext(glDispatcher) {
            if (released || lost || rSource?.uploaded != true) return@withContext Histogram.empty()
            val src = ready("readHistogram")
            val long = maxOf(src.width, src.height).toDouble()
            val w = maxOf(1, LookMaths.jsRound(LookMaths.HISTOGRAM_EDGE * src.width / long).toInt())
            val h = maxOf(1, LookMaths.jsRound(LookMaths.HISTOGRAM_EDGE * src.height / long).toInt())
            val px = renderer.renderTile(
                src, film, paper, params, original,
                doubleArrayOf(0.0, 0.0, w.toDouble(), h.toDouble()), Tiles.Tile(0, 0, w, h), dither = false,
            )
            val b = LookMaths.histogram(px, w * h)
            Histogram(b[0], b[1], b[2], b[3])
        }
    }

    // --- end ---------------------------------------------------------------------------------

    override fun release() {
        if (released) return
        view?.holder?.removeCallback(this)
        view = null
        unwatch()
        released = true
        mainSource = null
        onChange = null
        gl.post {
            try {
                if (!lost && egl.makeCurrent()) {
                    rSource?.let(renderer::free)
                    renderer.destroy()
                }
            } catch (e: Throwable) {
                Log.w(TAG, "release: ${e.message}")
            }
            runCatching { dropBright() }
            rSource = null
            rSurface = null
            rParent = null
            runCatching { egl.release() }
            lost = true
        }
        thread.quitSafely()
    }

    private companion object {
        const val TAG = "FilmEngine"
        /** No more headroom is asked for than this, whatever a picture's layer says. */
        const val MAX_HEADROOM = 8f
        /** The field of the screen, #111111. */
        val BACKGROUND = floatArrayOf(0x11 / 255f, 0x11 / 255f, 0x11 / 255f)
    }
}
