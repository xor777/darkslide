/*
 * The contract of the module :film. The "app" module codes against this file.
 *
 * It mirrors the public API of the mockup's engine (prototype/js/engine.js) name for name as far as
 * the app needs it.
 *
 * Threads: every call of FilmEngine is made from the main thread and returns at once (the work is
 * done on the engine's render thread). Settings are kept until requestRender(), which hands all of
 * them over together: a frame never shows half of a change (a new padding with the old view). onChange is called on the main thread. export() suspends and
 * may be called from any coroutine.
 */
package app.darkslide.film

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.view.SurfaceView

// ---------------------------------------------------------------------------------------------
// Catalogue
// ---------------------------------------------------------------------------------------------

enum class FilmType { NEGATIVE, SLIDE, BW }

/** The values «как у плёнки» of a film, in engine units (0..1; sizes 0.5..2). */
data class FilmDefaults(
    val grain: Float,
    val grainSize: Float,
    val halation: Float,
    val halationRadius: Float,
    val bloom: Float,
)

/** A film of the catalogue: js/films.js, generated, never retyped. */
class Film(
    val id: String,
    /** Full name: "Kodak Portra 400". */
    val name: String,
    /** At most 10 characters, for the strip. */
    val short: String,
    /** Capitals, for an edge line. */
    val code: String,
    /** "neg" | "cine" | "slide" | "bw". */
    val group: String,
    val type: FilmType,
    val iso: Int,
    /** Id of the usual print medium; null for slide film. */
    val paper: String?,
    /** Ids of the media the film is printed on, soft to hard; empty for slide film. */
    val papers: List<String>,
    val defaults: FilmDefaults,
    /** The numbers the renderer reads (curve, sens, couple, cast, grain, halation). */
    val look: FilmLook,
) {
    override fun toString(): String = "Film($id)"
}

/** The engine's numbers of a film; per-layer arrays hold r, g, b. */
class FilmLook(
    val gamma: DoubleArray,
    val toe: DoubleArray,
    val range: DoubleArray,
    val speed: DoubleArray,
    val toeK: Double,
    val shoulderK: Double,
    /** 3 x 3, row by row: what each layer sees of scene r, g, b. */
    val sens: DoubleArray,
    val coupleSat: Double,
    /** 3 x 3 row by row, or null. */
    val coupleMatrix: DoubleArray?,
    val cast: DoubleArray,
    val grainSize: Double,
    val grainChroma: Double,
    val halationTint: DoubleArray,
)

/** A print medium of the catalogue. */
class Paper(
    val id: String,
    val name: String,
    /** At most 12 characters. */
    val short: String,
    val code: String,
    /** One line about the medium. */
    val note: String,
    /** Orders the media soft to hard. */
    val hardness: Double,
    /** True for black-and-white paper. */
    val bw: Boolean,
    val gamma: Double,
    val range: Double,
    val toeK: Double,
    val shoulderK: Double,
    val blackComp: Double,
    val tone: DoubleArray,
    val base: DoubleArray,
) {
    override fun toString(): String = "Paper($id)"
}

/** The 20 films and 7 print media, in the mockup's order. */
class Catalogue(val films: List<Film>, val papers: List<Paper>) {
    private val filmIndex = films.associateBy { it.id }
    private val paperIndex = papers.associateBy { it.id }

    fun filmById(id: String?): Film? = if (id == null) null else filmIndex[id]
    fun paperById(id: String?): Paper? = if (id == null) null else paperIndex[id]

    /** The media a film is printed on, soft to hard; empty for slide film. */
    fun papersOf(film: Film): List<Paper> = film.papers.mapNotNull { paperIndex[it] }

    /**
     * The medium a film is printed on when [wanted] is asked for: [wanted] itself when the film is
     * printed on it, otherwise the film's usual one; null for slide film.
     */
    fun paperFor(film: Film, wanted: String?): Paper? {
        if (film.type == FilmType.SLIDE) return null
        if (wanted != null && (film.papers.isEmpty() || wanted in film.papers)) paperIndex[wanted]?.let { return it }
        return paperIndex[film.paper] ?: film.papers.firstNotNullOfOrNull { paperIndex[it] } ?: papers.firstOrNull()
    }

    companion object {
        /** Path of the generated catalogue inside the assets of :film. */
        const val ASSET = "film/catalogue.json"

        /** Parses the JSON written by android/tools/gen-assets.mjs. Pure, no Android classes. */
        fun parse(json: String): Catalogue = CatalogueParser.parse(json)

        /** Reads the catalogue from the assets (a few milliseconds; cached for the process). */
        fun load(context: Context): Catalogue = CatalogueParser.load(context)
    }
}

// ---------------------------------------------------------------------------------------------
// Parameters
// ---------------------------------------------------------------------------------------------

/**
 * The web engine's thirteen parameters, same names, same units (FilmLab.DEFAULT_PARAMS).
 * The interface's numbers map onto them as in the mockup's UI.toEngine: «Экспозиция» as it is,
 * «Зерно», «Ореол» and the other 0..100 controls divided by 100.
 */
data class Params(
    /** Stops, -3..3. */
    val exposure: Float = 0f,
    /** -1 cool .. 1 warm. */
    val temp: Float = 0f,
    /** -1 green .. 1 magenta. */
    val tint: Float = 0f,
    /** Development, -2..2. */
    val push: Float = 0f,
    /** Stops, plus is lighter, -2..2. */
    val print: Float = 0f,
    /** Paper grade, -1 soft .. 1 hard. */
    val grade: Float = 0f,
    /** -1..1. */
    val chroma: Float = 0f,
    /** 0..1. */
    val grain: Float = 0.3f,
    /** 0.5..2. */
    val grainSize: Float = 1f,
    /** 0..1. */
    val halation: Float = 0.25f,
    /** 0.5..2. */
    val halationRadius: Float = 1f,
    /** 0..1. */
    val bloom: Float = 0.1f,
    /** 0..1. */
    val vignette: Float = 0f,
) {
    /** A copy with one parameter replaced by name; an unknown name or a value that is not finite changes nothing. */
    fun with(name: String, value: Float): Params = ParamsCodec.with(this, name, value)

    /** A copy with the members of a JSON object merged in: {"exposure":0.3,"grain":0.35}. */
    fun merged(json: String): Params = ParamsCodec.merged(this, json)

    fun toJson(): String = ParamsCodec.toJson(this)

    companion object {
        /** The names, in the web engine's order. */
        val NAMES: List<String> = listOf(
            "exposure", "temp", "tint", "push", "print", "grade", "chroma",
            "grain", "grainSize", "halation", "halationRadius", "bloom", "vignette",
        )
    }
}

/** What getView returns: zoom 1 fits the image; cx, cy (0..1) is the image point at the centre. */
data class ViewState(
    val zoom: Float = 1f,
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
    val minZoom: Float = 1f,
    val maxZoom: Float = 8f,
)

/**
 * Space kept free around the picture at zoom 1, in pixels of the SurfaceView (the web engine's
 * setPadding takes CSS px: one CSS px of the mockup is one dp, so multiply by the density).
 * Negative and not finite members count as 0.
 */
data class Padding(
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f,
    val left: Float = 0f,
) {
    constructor(all: Float) : this(all, all, all, all)

    companion object { val NONE = Padding() }
}

/** The current look: paperId is null for slide film. */
data class Look(val filmId: String, val paperId: String?)

/**
 * A picture for the engine, as the web engine's setSource takes it.
 * [base] is an sRGB picture; [emissive] (optional, same aspect) holds the light sources on black and
 * is multiplied by [emissiveGain] in linear light. [expand] null means the web engine's default: 1
 * for a photo (clipped highlights are stretched back out), 0 when there is an emissive layer.
 * The bitmaps are not copied: keep them alive and unchanged while they are the source.
 */
class Source(
    val base: Bitmap,
    val emissive: Bitmap? = null,
    val emissiveGain: Float = 24f,
    val expand: Float? = null,
    val undoContrast: Float = 1.25f,
)

/**
 * One thumbnail for renderThumb and renderThumbs. A film left out is the current one; the paper
 * follows Catalogue.paperFor (left out: the current one where the film is printed on it).
 * [params] null: the film's own defaults with the current exposure and white balance, as the web
 * engine does; given: exactly these. Grain is always off and the look at full strength.
 */
class Thumb(val filmId: String? = null, val paperId: String? = null, val params: Params? = null)

/**
 * One small picture for renderSmall: [source] through a look of its own, nothing of which is the engine's current one.
 * The paper follows Catalogue.paperFor; an unknown film gives no picture. [strength] 0..1 as in setStrength. Grain is
 * always off, as in the thumbnails. The bitmap stays the caller's: keep it unchanged until renderSmall returns.
 */
class Small(val source: Bitmap, val filmId: String, val paperId: String?, val params: Params, val strength: Float = 1f)

/**
 * A piece of the picture as the screen would show it, for renderView (the test strip «Проба»).
 * [rect] in pixels of the SurfaceView; null: the whole image, as far as it lies in the view.
 * What is left out is the engine's current value.
 */
class ViewPart(
    val rect: Rect? = null,
    val params: Params? = null,
    val strength: Float? = null,
    /** Another padding than the current one (the small whole prints of «Виньетка»); then [zoom] is 1 unless given. */
    val padding: Padding? = null,
    val zoom: Float? = null,
    val cx: Float? = null,
    val cy: Float? = null,
)

/** What renderView returns: the pixels and where they lie in the SurfaceView. */
class ViewPicture(val rect: Rect, val bitmap: Bitmap)

/** Counts of the picture as exported, 64 bins from black to white; l is Rec.709 luma of the display values. */
class Histogram(val l: IntArray, val r: IntArray, val g: IntArray, val b: IntArray) {
    /** True without a picture. */
    val isEmpty: Boolean get() = l.all { it == 0 }

    companion object {
        const val BINS = 64
        fun empty() = Histogram(IntArray(BINS), IntArray(BINS), IntArray(BINS), IntArray(BINS))
    }
}

/** What onChange reports. */
object EngineChange {
    /** The GL context (or the surface) is gone; nothing is drawn. */
    const val LOST = "lost"
    /** Everything is rebuilt, the picture included, and a frame has been requested. */
    const val RESTORED = "restored"
    /**
     * The picture could not be uploaded to the GPU (at setSource, or again after a lost context):
     * hasSource() is false, the background is drawn; call setSource again.
     */
    const val SOURCE_LOST = "sourcelost"
}

class FilmEngineException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

// ---------------------------------------------------------------------------------------------
// The engine
// ---------------------------------------------------------------------------------------------

interface FilmEngine {
    val catalogue: Catalogue

    /**
     * Binds the engine to a SurfaceView: the engine draws into it whenever it has a surface, on its
     * own render thread, and follows its size. One view at a time; attaching another one detaches
     * the first. Look, parameters and source are kept across detach and attach.
     */
    fun attach(surfaceView: SurfaceView)

    /** Unbinds from the SurfaceView. The engine keeps its state and can still export. */
    fun detach()

    /**
     * A new picture. Settings never draw: call requestRender() afterwards.
     * Throws IllegalArgumentException when [base] is recycled or empty (the picture that was there stays).
     */
    fun setSource(
        base: Bitmap,
        emissive: Bitmap? = null,
        emissiveGain: Float = 24f,
        expand: Float? = null,
        undoContrast: Float = 1.25f,
    )

    fun setSource(source: Source) =
        setSource(source.base, source.emissive, source.emissiveGain, source.expand, source.undoContrast)

    fun hasSource(): Boolean

    /**
     * The look. A null [filmId] keeps the current film. [paperId] is ignored for slide film; null,
     * or a medium the film is not printed on, gives the current medium when the film is printed on
     * it and the film's usual one otherwise (Catalogue.paperFor). An unknown film id is ignored.
     * Parameters are not touched: use defaultsFor to get the film's own values.
     */
    fun setLook(filmId: String?, paperId: String? = null)

    fun getLook(): Look

    /** Replaces the parameters (the web engine merges a partial set: here use getParams().copy(...)). */
    fun setParams(params: Params)

    fun getParams(): Params

    /**
     * The parameters a film starts with: the engine's defaults with the film's own grain, grain
     * size, halation, halation radius and bloom («как у плёнки»).
     */
    fun defaultsFor(filmId: String, paperId: String? = null): Params

    /**
     * «Сила»: how much of the look the picture carries, 0..1 (1 at the start; what is not a number
     * is ignored): a cross-fade of display values between the untouched original and the developed
     * picture. Stays until set again; applies to the screen, to export() and to the histogram, not
     * to thumbnails.
     */
    fun setStrength(s: Float)

    /**
     * How much of the brightness layer of the source's base picture (its gain map) the screen shows, 0 to 1. 0, the start:
     * none, the screen is drawn as ever. It shows where the screen has headroom above its white and gives it; an export
     * is never touched by it.
     */
    fun setBright(share: Float) {}

    fun getStrength(): Float

    /**
     * A look at the original, on the screen only: 0 the result, 1 the untouched original.
     * Shown = mix(mix(original, developed, strength), original, compare).
     */
    fun setCompare(t: Float)

    /**
     * Changes the space kept free around the image at zoom 1. The view is clamped again: while
     * zoomed, set the view again after it (as the mockup's stage does). An export knows no padding.
     */
    fun setPadding(padding: Padding)

    fun getPadding(): Padding

    /**
     * zoom 1 fits the image into the surface minus the padding; cx, cy (0..1) is the image point in
     * the middle of that free area. A null member keeps its value. Clamped: an axis along which the
     * image fits is centred, along the other its edge stops at the padding line. Before the surface
     * has a size only the plain limits hold; the rest is applied when it has one.
     */
    fun setView(zoom: Float? = null, cx: Float? = null, cy: Float? = null)

    fun getView(): ViewState

    /** Where the image sits, in pixels of the SurfaceView; empty without a source or a surface. */
    fun imageRect(): RectF

    /** Where the image would sit with another padding and view; nothing is changed. The view is clamped as setView does. */
    fun imageRect(padding: Padding, zoom: Float = 1f, cx: Float = 0.5f, cy: Float = 0.5f): RectF

    /**
     * How finely the screen is drawn: 1 (at rest) every pixel, 0.25..1 fewer, stretched to the same
     * place. Stands in for the web engine's setPixelRatio: setPixelRatio(rho * tier / 2) there is
     * setRenderScale(tier / 2) here, setPixelRatio(2) is setRenderScale(1). View, padding and
     * imageRect() stay in pixels of the SurfaceView. Grain follows the drawn pixels, as on the web.
     */
    fun setRenderScale(scale: Float)

    fun getRenderScale(): Float

    /**
     * Milliseconds the latest frame held the render thread. A few while the GPU keeps up; when it
     * does not, the thread waits for a free buffer and this grows to what a frame really takes. It
     * is not the interval between frames the mockup's UI.perf samples. 0 before the first frame.
     */
    fun frameMs(): Float

    /** One frame soon, however often it is called, with all settings as they are now. */
    fun requestRender()

    /** One thumbnail of the centre crop, size x size. For several use renderThumbs. */
    suspend fun renderThumb(thumb: Thumb = Thumb(), size: Int = 96): Bitmap = renderThumbs(listOf(thumb), size).first()

    /**
     * A thumbnail for each entry, in the order of the list, each the same as alone; drawn on one
     * sheet and read back together. [size] at most 1024 px. The look and the source are those of the
     * call: start it undispatched from the main thread (the main thread's immediate dispatcher does)
     * when the source is about to be replaced. The bitmaps are the caller's.
     * Throws FilmEngineException without a source or a context.
     */
    suspend fun renderThumbs(list: List<Thumb>, size: Int = 96): List<Bitmap>

    /**
     * Other photos than the one on the screen, small and whole: each entry of the list through its own look, its long edge
     * at most [edge] px (never enlarged, at most 1024), in the order of the list; null where one could not be drawn. Glow is
     * as wide as in the photo itself, so the picture looks like the photo seen small. Neither the screen's picture nor any
     * setting is touched, and none is needed. The screen's frames take their turn between two pictures, and there a cancelled
     * call ends. The bitmaps are the caller's. Throws FilmEngineException without a context.
     */
    suspend fun renderSmall(list: List<Small>, edge: Int): List<Bitmap?>

    /**
     * Pieces of the screen's picture for other values, without touching the screen or the settings:
     * the five bands of «Проба». Pixel for pixel what the screen shows with those values at render
     * scale 1, but for the dither (1/255); compare is left out. A rect is cut to the view; one that
     * misses it throws IllegalArgumentException. The screen's frames take their turn between pieces.
     */
    suspend fun renderView(parts: List<ViewPart>): List<ViewPicture>

    /**
     * The histogram of the picture as exported (look, parameters, strength; no grain, no compare)
     * from a render of 256 px. Empty without a source or a context.
     */
    suspend fun readHistogram(): Histogram

    /**
     * The picture as a bitmap (ARGB_8888, sRGB), rendered in tiles by the same function that draws
     * the screen, with the look, the parameters and the strength current at the call; compare,
     * padding and view are left out.
     *
     * [source] null renders the engine's current source; a given one (the full-size photo) is
     * uploaded for this export only and freed afterwards, the bitmaps stay the caller's.
     * [maxEdge] 0 keeps the source's size; otherwise the long edge of the result is at most
     * [maxEdge] (never enlarged). A source larger than the GPU's texture limit is scaled to it.
     * [onProgress] gets 0..1 after every tile, on the main thread.
     *
     * Throws FilmEngineException without a source or when the context is lost on the way, and
     * CancellationException when the calling coroutine is cancelled (checked before every tile).
     */
    suspend fun export(
        maxEdge: Int = 0,
        source: Source? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): Bitmap

    /** Called on the main thread with EngineChange.LOST, then RESTORED or SOURCE_LOST; SOURCE_LOST also after a setSource that failed. */
    var onChange: ((kind: String) -> Unit)?

    /** True while there is no GL context to draw with. */
    fun isLost(): Boolean

    /** For logs and tests: renderer, glowTargets, maxTextureSize, surface and so on. */
    fun info(): Map<String, String>

    /** Frees everything and stops the render thread; the engine is unusable afterwards. */
    fun release()
}

object FilmEngines {
    /** The engine. Call once per activity, from the main thread; release() it in onDestroy. */
    fun create(context: Context): FilmEngine = EngineFactory.create(context)
}
