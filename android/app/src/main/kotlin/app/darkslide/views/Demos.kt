package app.darkslide.views

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.mutableStateMapOf
import app.darkslide.core.FilmLab
import app.darkslide.core.Size
import app.darkslide.core.State
import app.darkslide.roll.Gallery
import app.darkslide.shell.Shell
import app.darkslide.shell.sceneSource
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The demo frames on the sheet: their sizes and small pictures, as they looked when the sheet last opened over them. */
internal object Demos {
    // js/scenes.js; SceneRecord has no size
    private val SIZES = mapOf("night" to Size(1200, 1600), "golden" to Size(1620, 1080), "target" to Size(1200, 1500))
    /** The leader of a film, for the ones that were not opened yet. */
    private val NUMBERS = listOf("00", "0", "0А")

    val ids: List<String> get() = FilmLab.scenes.orEmpty().map { it.id }

    /** The full size of a frame, px. */
    fun size(id: String): Size = (if (id == "own") State.ownPhoto() else SIZES[id]) ?: Size(1200, 1600)

    /** A demo frame that was opened wears its film's name, like any developed frame. */
    fun edge(id: String): String = State.frames[id]?.let { FilmLab.filmById(it.film)?.short?.uppercase() } ?: NUMBERS.getOrElse(ids.indexOf(id)) { "" }

    /** Compose state. */
    private val pictures = mutableStateMapOf<String, Bitmap>()
    fun picture(id: String): Bitmap? = pictures[id]

    private fun file(id: String) = File(Shell.app.noBackupFilesDir, "demo/$id.jpg")

    /** The frame as it is developed now; kept for the next start. */
    fun took(id: String, b: Bitmap) {
        pictures[id] = b
        Shell.scope.launch(Dispatchers.IO) {
            runCatching {
                val f = file(id)
                f.parentFile?.mkdirs()
                f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            }.onFailure { Shell.fail("no picture of the demo frame", it) }
        }
    }

    private var painting: Job? = null

    /** The ones without a picture, one after another, away from the main thread. */
    fun paint() {
        if (painting?.isActive == true) return
        painting = Shell.scope.launch {
            for (id in ids) {
                if (id in pictures) continue
                val opened = State.frames[id] != null
                val b = withContext(Dispatchers.IO) { if (opened) BitmapFactory.decodeFile(file(id).path) ?: scene(id) else scene(id) }
                if (b != null && id !in pictures) pictures[id] = b
            }
        }
    }

    /** Straight from its source; null for one that :film does not have: it comes as another picture, and the empty box is the truth. */
    private fun scene(id: String): Bitmap? = runCatching {
        val src = sceneSource(id)
        val b = src.base
        src.emissive?.recycle()
        val same = SIZES[id].let { it == null || abs(b.width.toFloat() / b.height - it.width.toFloat() / it.height) < .01f }
        val out = if (same) small(b) else null
        if (out !== b) b.recycle()
        out
    }.getOrNull()

    private fun small(b: Bitmap): Bitmap {
        val k = Gallery.SMALL.toFloat() / max(b.width, b.height)
        return if (k >= 1f) b else Bitmap.createScaledBitmap(b, Math.round(b.width * k), Math.round(b.height * k), true)
    }
}
