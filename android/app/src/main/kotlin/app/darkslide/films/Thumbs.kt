package app.darkslide.films

import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.darkslide.core.EngineLook
import app.darkslide.core.FrameEvent
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.toEngine
import app.darkslide.film.FilmEngine
import app.darkslide.film.Thumb
import app.darkslide.shell.BusyEvent
import app.darkslide.shell.DragEvent
import app.darkslide.shell.Shell
import app.darkslide.shell.main
import app.darkslide.shell.toParams
import app.darkslide.stage.Stage
import kotlinx.coroutines.launch

/**
 * The current photo through every film, as applying it would print it (js/thumbs.js). An entry (a film id, "none", "own:<n>", Lenta.LAST)
 * has one picture, which the strip and the sheet share.
 *
 * Queue: two pictures per call, one call at a time, never while a finger is down (and 120 ms after), a drag, a tween
 * or a frame change is on (a file is made between them, tile by tile). Frames on screen first (strip, then sheet), then the rest of the strip ahead of
 * time; within that by the radius of the halation, the photo's own first, so the glow is rebuilt once per radius.
 * An old picture stays until the new one is ready. The keys are signatures: only what changed is drawn.
 */
object Thumbs {
    /** Shown at 47 to 96 dp: near the pixels of a 66 dp frame at 4.5 px per dp and of a 96 dp one at 2.6. */
    private const val SIZE = 288
    private const val PER_CALL = 2
    private const val CACHE = 40

    internal class Pic(val key: String, val image: ImageBitmap)
    private class Job(val entry: String, val look: EngineLook, val key: String, val rank: Int) { val bare get() = entry == UI.NONE }

    /** Milliseconds per thumbnail of the last call, for «Скорость»; null until measured. */
    var lastMs: Int? = null
        private set
    /** How long the last emptying of the queue took, waiting between the calls included, and how many it drew. */
    internal var lastRun = 0 to 0L
        private set

    private val pics = HashMap<String, MutableState<Pic?>>()
    private val wants = HashMap<String, IntArray>()          // entry -> frames composed now, by rank: strip, sheet
    private val cache = LinkedHashMap<String, Pic>()
    private val holds = HashMap<String, Long>()              // why -> until when at most, uptime ms
    private var turn = 0                                     // counts the sources: a picture of the last one is not kept
    private var asked = false
    private var drawing = false
    private var runFrom = 0L
    private var runCount = 0
    private var source = "" to 0L

    internal fun picture(entry: String): MutableState<Pic?> = pics.getOrPut(entry) { mutableStateOf(null) }

    /** The frame that calls it is on screen and wants the picture of [entry]. [rank]: 0 the strip, 1 the sheet. */
    @Composable
    internal fun Want(entry: String, rank: Int) = DisposableEffect(entry, rank) {
        wants.getOrPut(entry) { IntArray(2) }[rank]++
        schedule()
        onDispose { wants[entry]?.let { it[rank]--; if (it.all { n -> n <= 0 }) wants.remove(entry) } }
    }

    fun init() {
        val lift = Runnable { resume("pointer") }
        UI.on("pointers") { n ->
            main.removeCallbacks(lift)
            if (n as Int > 0) pause("pointer") else main.postDelayed(lift, 120)
        }
        UI.on("drag") { d -> if ((d as DragEvent).on) pause("drag") else resume("drag") }
        // a tween that is cut short may never say that it ended
        UI.on("busy") { b -> b as BusyEvent; if (b.why == "export") return@on; if (b.on) pause("busy:" + b.why, if (b.why == "tween") 1000 else null) else resume("busy:" + b.why) }
        UI.on<FrameEvent> { f ->
            cache.clear()
            turn++
            // the stage changes the source later and says 'source'; an own photo it may have changed already
            if (source.first != f.id || SystemClock.uptimeMillis() - source.second > 50) pause("frame", 1500)
        }
        UI.on("source") { id ->
            source = id as String to SystemClock.uptimeMillis()
            cache.clear()
            turn++
            resume("frame")
        }
        for (type in listOf("look", "own", "strip", "commit", "history", "engine", "ready")) UI.on(type) { schedule() }
    }

    private fun pause(why: String, ms: Long? = null) {
        holds[why] = if (ms == null) Long.MAX_VALUE else SystemClock.uptimeMillis() + ms
    }
    private fun resume(why: String) { holds.remove(why); schedule() }

    private fun engine(): FilmEngine? = Stage.engine.takeIf { it.hasSource() && !it.isLost() }

    private fun schedule() {
        if (asked || drawing) return
        asked = true
        Choreographer.getInstance().postFrameCallback { asked = false; next() }
    }
    private val again = Runnable { schedule() }
    private fun later(ms: Long) { main.removeCallbacks(again); main.postDelayed(again, ms) }

    /** Ends a hold that has run out; true while one is in force. */
    private fun held(): Boolean {
        val now = SystemClock.uptimeMillis()
        holds.values.removeAll { it <= now }
        holds.values.minOrNull()?.let { if (it != Long.MAX_VALUE) later(it - now + 1) }
        return holds.isNotEmpty()
    }

    private fun jobOf(entry: String, rank: Int): Job? {
        val look = Lenta.look(entry) ?: return null
        if (entry == UI.NONE) return Job(entry, look, "$turn|none", rank)
        val p = look.params.filterKeys { it != "grain" && it != "grainSize" }
        return Job(entry, look, "$turn|${look.film?.id}|${look.paper?.id}|$p", rank)
    }

    /** What still needs drawing, the most urgent first; what is in the cache is shown on the way. */
    private fun pending(): List<Job> {
        val entries = LinkedHashMap<String, Int>()
        for ((entry, n) in wants) entries[entry] = if (n[0] > 0) 0 else 1
        for (entry in Lenta.list + Lenta.LAST) if (entry !in entries) entries[entry] = 2
        val out = ArrayList<Job>()
        for ((entry, rank) in entries) {
            val job = jobOf(entry, rank) ?: continue
            val pic = picture(entry)
            if (pic.value?.key == job.key) continue
            val hit = cache[job.key]
            if (hit != null) pic.value = hit else out.add(job)
        }
        val own = UI.toEngine(State.frame).params["halationRadius"]
        fun radius(j: Job) = j.look.params["halationRadius"]!!
        return out.sortedWith(compareBy({ it.rank }, { if (radius(it) == own) 0 else 1 }, { radius(it) }))
    }

    private fun next() {
        if (drawing || held()) return
        val engine = engine() ?: return later(150)          // at boot the photo is not there yet
        val list = pending()
        if (list.isEmpty()) return
        if (runCount == 0) runFrom = SystemClock.uptimeMillis()
        drawing = true
        val now = turn
        val jobs = list.take(PER_CALL)
        Shell.scope.launch {
            var ok = false
            try {
                val t0 = System.nanoTime()
                // a thumbnail knows no strength: the photo as shot is a piece of the view
                val films = jobs.filter { !it.bare }
                val drawn = if (films.isEmpty()) emptyList() else engine.renderThumbs(films.map { Thumb(it.look.film?.id, it.look.paper?.id, it.look.toParams()) }, SIZE)
                val out = jobs.map { if (it.bare) Stage.original(SIZE) else drawn[films.indexOf(it)] }
                lastMs = Math.round((System.nanoTime() - t0) / 1e6f / jobs.size)
                ok = true
                if (now == turn) for ((job, bitmap) in jobs.zip(out)) {
                    val pic = Pic(job.key, bitmap.asImageBitmap().also { it.prepareToDraw() })
                    cache[job.key] = pic
                    while (cache.size > CACHE) cache.remove(cache.keys.first())
                    picture(job.entry).value = pic
                }
            } catch (e: Exception) {
                Shell.fail("thumbnails failed", e)           // the context was lost: 'engine' asks again
            } finally { drawing = false }
            runCount += jobs.size
            if (ok && list.size > jobs.size) return@launch schedule()
            lastRun = runCount to SystemClock.uptimeMillis() - runFrom
            runCount = 0
            Log.i("darkslide", "thumbs: ${lastRun.first} in ${lastRun.second} ms, the last at $lastMs ms each")
            if (ok) schedule()                               // something may have changed meanwhile
        }
    }
}
