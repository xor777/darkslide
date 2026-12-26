package app.darkslide.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.darkslide.core.FilmLab
import app.darkslide.core.HistoryEvent
import app.darkslide.core.Ids
import app.darkslide.core.Size
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.frameCopy
import app.darkslide.core.toEngine
import app.darkslide.roll.Gallery
import app.darkslide.roll.small
import app.darkslide.shell.ReadyEvent
import app.darkslide.shell.Shell
import app.darkslide.shell.sceneSource
import app.darkslide.stage.Stage
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The demo frames on the sheet: their sizes and small pictures. Like the photos: as it was shot until it was changed by hand, then as developed when the sheet last opened over it. */
internal object Demos {
    // js/scenes.js; SceneRecord has no size
    private val SIZES = mapOf("night" to Size(1200, 1600), "golden" to Size(1620, 1080), "target" to Size(1200, 1500))
    /** The leader of a film, for the ones nobody developed. */
    private val NUMBERS = listOf("00", "0", "0А")

    val ids: List<String> get() = FilmLab.scenes.orEmpty().map { it.id }

    /** The full size of a frame, px. */
    fun size(id: String): Size = (if (id == "own") State.ownPhoto() else SIZES[id]) ?: Size(1200, 1600)

    fun edge(id: String): String = State.frames[id]?.takeIf { _ -> id in developed }?.let { FilmLab.filmById(it.film)?.short?.uppercase() } ?: NUMBERS.getOrElse(ids.indexOf(id)) { "" }

    /** The ones that were changed by hand. Compose state. */
    var developed by mutableStateOf<Set<String>>(emptySet())
        private set

    fun init() {
        val prefs = Shell.app.getSharedPreferences("roll", Context.MODE_PRIVATE)
        var before = prefs.getStringSet("demos", null).orEmpty().toSet()
        developed = before
        // the system took the process and the histories came back with the model: they began with the ones of then
        UI.on("ready") {
            if ((it as ReadyEvent).info.from == "hot") before = prefs.getStringSet("demosBefore", null)?.toSet() ?: before
            else prefs.edit().putStringSet("demosBefore", before).apply()
        }
        UI.on<HistoryEvent> {
            val id = State.frameId
            if (id == "own") return@on
            // the history begins with the process: a way back to its beginning undoes only what was done since
            val now = if (it.i > 0) developed + id else if (id in before) developed else developed - id
            if (stale.add(id)) Shell.scope.launch(Dispatchers.IO) { file(id).delete() }
            if (now != developed) { developed = now; prefs.edit().putStringSet("demos", now).apply() }
        }
    }

    /** Changed since its picture was taken: if it is left by another way than the sheet, the picture is drawn when the sheet opens. */
    private val stale = HashSet<String>()

    /** As they were shot, and as developed. Compose state. */
    private val plain = mutableStateMapOf<String, Bitmap>()
    private val pictures = mutableStateMapOf<String, Bitmap>()
    fun picture(id: String): Bitmap? = pictures[id].takeIf { id in developed } ?: plain[id]

    /** The picture of one nobody developed as the editor will show it: a frame that was never opened begins with the recipe in hand and neutral light. */
    suspend fun look(id: String): Bitmap? {
        val b = plain[id] ?: return null
        val f = State.frames[id] ?: UI.frameCopy(State.frame).also { f -> Ids.light.forEach { f.light[it] = 0.0 } }
        return try { Stage.engine.renderSmall(listOf(UI.toEngine(f).small(b)), Gallery.SMALL).first() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Shell.fail("no picture of the demo frame", e); null }
    }

    private fun file(id: String) = File(Shell.app.noBackupFilesDir, "demo/$id.jpg")

    /** The frame as it is developed now; kept for the next start. */
    fun took(id: String, b: Bitmap) {
        if (id !in developed) return
        pictures[id] = b
        stale.remove(id)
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
                if (id in developed && id !in pictures) withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file(id).path) }?.let { if (id !in pictures) pictures[id] = it }
                if (id !in plain) withContext(Dispatchers.IO) { scene(id) }?.let { plain[id] = it }
                // the one in hand brings its own picture (Kadry.photograph)
                if (id in developed && id != State.frameId && (id in stale || id !in pictures)) look(id)?.let { took(id, it) }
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
