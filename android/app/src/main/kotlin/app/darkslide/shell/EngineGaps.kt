package app.darkslide.shell

import android.graphics.Bitmap
import app.darkslide.core.EngineLook
import app.darkslide.film.Demo
import app.darkslide.film.FilmEngine
import app.darkslide.film.FilmEngineException
import app.darkslide.film.Params
import app.darkslide.film.Small
import app.darkslide.film.Source
import app.darkslide.film.Thumb

/*
 * The mockup's calls on the engine, in the model's types. What :film has under the web name with its own types is called
 * directly: renderThumb(Thumb), renderThumbs(List<Thumb>), renderView, readHistogram() (all suspend).
 */

/** The look as the engine's order for a thumbnail: exactly these parameters. «Сила» and grain are not in thumbnails. */
fun EngineLook.toThumb() = Thumb(film?.id, paper?.id, toParams())

/** The order for a small picture of [b] through this look, its strength included; grain is never in it. */
fun EngineLook.small(b: Bitmap) = Small(b, film?.id.orEmpty(), paper?.id, toParams(), strength.toFloat())

/** A small picture of the current source through a look; null without a picture or a context. */
suspend fun FilmEngine.renderThumb(look: EngineLook, size: Int): Bitmap? = renderThumbs(listOf(look), size).first()

/** Many of them in one call, in the order of [looks]; nulls without a picture or a context. */
@JvmName("renderLooks")
suspend fun FilmEngine.renderThumbs(looks: List<EngineLook>, size: Int): List<Bitmap?> = try {
    renderThumbs(looks.map { it.toThumb() }, size)
} catch (e: FilmEngineException) {
    Shell.fail("no thumbnails", e)
    looks.map { null }
}

/** [ratio] is the mockup's: Perf.tier (2, 1.5, 1) during a drag, 2 at rest. The engine takes the share of full size. */
fun FilmEngine.setPixelRatio(ratio: Float) = setRenderScale((ratio / 2f).coerceIn(.25f, 1f))

/** The demo scenes: night, golden, target. Decodes: call off the main thread. */
fun sceneSource(id: String): Source = Demo.source(Shell.app, id)

// ---- From the model's units to the engine's types (not a gap)

fun EngineLook.toParams(): Params {
    fun p(name: String) = params.getValue(name).toFloat()
    return Params(
        exposure = p("exposure"), temp = p("temp"), tint = p("tint"), push = p("push"), print = p("print"), grade = p("grade"),
        chroma = p("chroma"), grain = p("grain"), grainSize = p("grainSize"), halation = p("halation"),
        halationRadius = p("halationRadius"), bloom = p("bloom"), vignette = p("vignette"),
    )
}

/** Film, paper, parameters and strength of a look into the engine; the caller asks for the frame. */
fun FilmEngine.setAll(look: EngineLook) {
    setLook(look.film?.id, look.paper?.id)
    setParams(look.toParams())
    setStrength(look.strength.toFloat())
}
