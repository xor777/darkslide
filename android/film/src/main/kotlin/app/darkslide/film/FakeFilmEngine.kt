package app.darkslide.film

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Draws the bitmap unprocessed. It stood in for the renderer while that was written and stays as the
 * fallback for a device without OpenGL ES 3.0.
 */
internal class FakeFilmEngine(
    override val appContext: Context,
    override val catalogue: Catalogue,
) : FilmEngine, EngineInternals, SurfaceHolder.Callback {

    private val state = EngineState(catalogue)
    private var view: SurfaceView? = null
    private var source: Source? = null
    private var surfaceReady = false
    private var released = false
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    override var onChange: ((kind: String) -> Unit)? = null

    override fun attach(surfaceView: SurfaceView) {
        if (view === surfaceView) return
        detach()
        view = surfaceView
        surfaceView.holder.addCallback(this)
        surfaceReady = surfaceView.holder.surface?.isValid == true
        requestRender()
    }

    override fun detach() {
        view?.holder?.removeCallback(this)
        view = null
        surfaceReady = false
    }

    override fun setSource(base: Bitmap, emissive: Bitmap?, emissiveGain: Float, expand: Float?, undoContrast: Float) {
        require(!base.isRecycled && base.width > 0 && base.height > 0) { "setSource: the base picture is empty" }
        source = Source(base, emissive, emissiveGain, expand, undoContrast)
    }

    override fun hasSource(): Boolean = source != null

    override fun setLook(filmId: String?, paperId: String?) { state.setLook(filmId, paperId) }

    override fun getLook(): Look = state.look()

    override fun setParams(params: Params) { state.params = params }

    override fun getParams(): Params = state.params

    override fun defaultsFor(filmId: String, paperId: String?): Params = ParamsCodec.defaultsFor(catalogue.filmById(filmId))

    override fun setCompare(t: Float) { state.compare = t.coerceIn(0f, 1f) }

    override fun setStrength(s: Float) { if (s.isFinite()) state.strength = s.coerceIn(0f, 1f) }

    override fun getStrength(): Float = state.strength

    override fun setPadding(padding: Padding) { state.padding = LookMaths.readPadding(padding) }

    override fun getPadding(): Padding = state.padding

    override fun setView(zoom: Float?, cx: Float?, cy: Float?) {}

    override fun getView(): ViewState = ViewState()

    override fun imageRect(): RectF {
        val v = view ?: return RectF()
        val s = source ?: return RectF()
        return place(s, v.width, v.height)
    }

    override fun imageRect(padding: Padding, zoom: Float, cx: Float, cy: Float): RectF {
        val v = view ?: return RectF()
        return place(source ?: return RectF(), v.width, v.height, padding)
    }

    override fun setRenderScale(scale: Float) { if (scale.isFinite()) state.renderScale = scale.coerceIn(0.25f, 1f) }

    override fun getRenderScale(): Float = state.renderScale

    override fun frameMs(): Float = 0f

    override suspend fun renderThumbs(list: List<Thumb>, size: Int): List<Bitmap> {
        val b = source?.base ?: throw FilmEngineException("renderThumbs: no source has been set")
        val side = minOf(b.width, b.height)
        val from = Rect((b.width - side) / 2, (b.height - side) / 2, (b.width + side) / 2, (b.height + side) / 2)
        return list.map {
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { t -> Canvas(t).drawBitmap(b, from, Rect(0, 0, size, size), paint) }
        }
    }

    override suspend fun renderSmall(list: List<Small>, edge: Int): List<Bitmap?> = withContext(Dispatchers.Default) {
        list.map { s ->
            if (s.source.isRecycled || catalogue.filmById(s.filmId) == null) return@map null
            val size = Tiles.exportSize(s.source.width, s.source.height, edge.coerceAtLeast(1), Tiles.TILE)
            Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(s.source, null, Rect(0, 0, size[0], size[1]), Paint(Paint.FILTER_BITMAP_FLAG)) }
        }
    }

    override suspend fun renderView(parts: List<ViewPart>): List<ViewPicture> {
        val s = source ?: throw FilmEngineException("renderView: no source has been set")
        val v = view ?: throw FilmEngineException("renderView: the view has no size yet")
        return parts.map { part ->
            val image = place(s, v.width, v.height, part.padding ?: state.padding)
            val r = Rect().also { if (part.rect != null) it.set(part.rect) else image.round(it) }
            require(r.intersect(0, 0, v.width, v.height)) { "renderView: ${part.rect} lies outside the view" }
            val out = Bitmap.createBitmap(r.width(), r.height(), Bitmap.Config.ARGB_8888)
            Canvas(out).apply { translate(-r.left.toFloat(), -r.top.toFloat()); drawBitmap(s.base, null, image, paint) }
            ViewPicture(r, out)
        }
    }

    override suspend fun readHistogram(): Histogram = Histogram.empty()

    private fun place(s: Source, w: Int, h: Int, pad: Padding = state.padding): RectF {
        val r = LookMaths.deviceRect(w, h, s.base.width, s.base.height, 1.0, 0.5, 0.5, LookMaths.readPadding(pad))
        return RectF(r[0].toFloat(), r[1].toFloat(), (r[0] + r[2]).toFloat(), (r[1] + r[3]).toFloat())
    }

    override fun requestRender() {
        val v = view ?: return
        if (!surfaceReady || released) return
        val holder = v.holder
        val canvas: Canvas = try { holder.lockCanvas() } catch (e: Exception) { null } ?: return
        try {
            canvas.drawColor(Color.rgb(0x11, 0x11, 0x11))
            val s = source
            if (s != null && !s.base.isRecycled) {
                canvas.drawBitmap(s.base, null, place(s, canvas.width, canvas.height), paint)
            }
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
    }

    override suspend fun export(maxEdge: Int, source: Source?, onProgress: ((Float) -> Unit)?): Bitmap {
        val s = source ?: this.source ?: throw FilmEngineException("export: no source has been set")
        val size = Tiles.exportSize(s.base.width, s.base.height, maxEdge, Int.MAX_VALUE)
        val out = withContext(Dispatchers.Default) {
            Bitmap.createScaledBitmap(s.base, size[0], size[1], true).let {
                if (it === s.base) it.copy(Bitmap.Config.ARGB_8888, false) else it
            }
        }
        onProgress?.invoke(1f)
        return out
    }

    override fun isLost(): Boolean = false

    override fun info(): Map<String, String> = mapOf("renderer" to "fake (no film maths)")

    override fun release() {
        detach()
        released = true
        source = null
    }

    override fun surfaceCreated(holder: SurfaceHolder) { surfaceReady = true; requestRender() }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { requestRender() }

    override fun surfaceDestroyed(holder: SurfaceHolder) { surfaceReady = false }
}
