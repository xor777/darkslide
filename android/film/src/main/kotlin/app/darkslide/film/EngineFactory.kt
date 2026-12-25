package app.darkslide.film

import android.content.Context

/** What both engines offer to the module's own helpers (FilmDebug). */
internal interface EngineInternals {
    val appContext: Context
}

internal object EngineFactory {
    fun create(context: Context): FilmEngine {
        val app = context.applicationContext
        val catalogue = Catalogue.load(app)
        try {
            val shaders = ShaderSources.parse(app.assets.open(ShaderSources.ASSET).use { it.readBytes().toString(Charsets.UTF_8) })
            val engine = GlFilmEngine(app, catalogue, shaders)
            if (engine.start()) return engine
        } catch (e: Throwable) {
            android.util.Log.e("FilmEngine", "the renderer is not available: ${e.message}", e)
        }
        android.util.Log.w("FilmEngine", "no OpenGL ES 3.0 renderer: the picture is shown unprocessed")
        return FakeFilmEngine(app, catalogue)
    }
}

/** Look, parameters and view shared by the engines: plain state, no drawing. Written on the main thread. */
internal class EngineState(val catalogue: Catalogue) {
    @Volatile var film: Film = catalogue.filmById(Demo.FILM) ?: catalogue.films.first()
    @Volatile var paper: Paper? = catalogue.paperFor(film, null)
    @Volatile var params: Params = Params()
    @Volatile var compare: Float = 0f
    @Volatile var strength: Float = 1f
    @Volatile var padding: Padding = Padding.NONE
    @Volatile var renderScale: Float = 1f
    @Volatile var zoom = 1.0
    @Volatile var cx = 0.5
    @Volatile var cy = 0.5

    fun view(maxZoom: Double): ViewState = ViewState(zoom.toFloat(), cx.toFloat(), cy.toFloat(), 1f, maxZoom.toFloat())

    /** The film, medium and values of a thumbnail (thumbJob in engine.js). */
    fun thumbJob(t: Thumb): GlRenderer.ThumbJob {
        val f = catalogue.filmById(t.filmId) ?: film
        val p = t.params ?: ParamsCodec.defaultsFor(f).copy(exposure = params.exposure, temp = params.temp, tint = params.tint)
        return GlRenderer.ThumbJob(f, catalogue.paperFor(f, t.paperId ?: paper?.id), p.copy(grain = 0f))
    }

    fun look(): Look = Look(film.id, paper?.id)

    /** The rule of FilmEngine.setLook. Returns false when nothing changed. */
    fun setLook(filmId: String?, paperId: String?): Boolean {
        val f = if (filmId == null) film else catalogue.filmById(filmId) ?: return false
        val p = catalogue.paperFor(f, paperId ?: paper?.id)
        if (f === film && p === paper) return false
        film = f
        paper = p
        return true
    }
}
