package app.darkslide.film

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader

/**
 * The mockup's three painted scenes, and its opening look: the night scene through CineStill 800T printed on
 * Vision 2383, exposure +0,30, all else the film's own.
 */
object Demo {
    const val SCENE = "night"
    const val FILM = "cs800t"
    const val PAPER = "v2383"

    /** The mockup's opening values (state.js, openingFrame): exposure +0,30 is the only hand-set value. */
    fun params(catalogue: Catalogue): Params {
        val film = catalogue.filmById(FILM) ?: catalogue.films.first()
        return ParamsCodec.defaultsFor(film).copy(exposure = 0.3f)
    }

    /**
     * A scene ("night", "golden", "target") as the web engine's setSource takes it: base and emissive layers
     * with the scene's gain. Decodes two PNG assets: call off the main thread.
     */
    fun source(context: Context, scene: String = SCENE): Source {
        val assets = context.applicationContext.assets
        return try {
            val meta = Json.obj(Json.parse(assets.open("film/$scene.json").use { it.readBytes().toString(Charsets.UTF_8) }))
            val base = decode(context, "film/${scene}_base.png")
            val emissive = decode(context, "film/${scene}_emissive.png")
            Source(
                base = base,
                emissive = emissive,
                emissiveGain = (meta["emissiveGain"] as? Double ?: 24.0).toFloat(),
                expand = (meta["expand"] as? Double ?: 0.0).toFloat(),
                undoContrast = (meta["undoContrast"] as? Double ?: 1.25).toFloat(),
            )
        } catch (e: Exception) {
            android.util.Log.w("FilmDemo", "the scene's assets are missing, using a plain picture", e)
            Source(placeholder())
        }
    }

    internal fun decode(context: Context, asset: String): Bitmap {
        val o = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            inPremultiplied = true
        }
        return context.applicationContext.assets.open(asset).use { BitmapFactory.decodeStream(it, null, o) }
            ?: throw IllegalStateException("cannot decode $asset")
    }

    private fun placeholder(): Bitmap {
        val b = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
        val p = Paint()
        p.shader = LinearGradient(0f, 0f, 0f, 800f, Color.rgb(20, 26, 48), Color.rgb(120, 84, 60), Shader.TileMode.CLAMP)
        Canvas(b).drawRect(0f, 0f, 600f, 800f, p)
        return b
    }
}
