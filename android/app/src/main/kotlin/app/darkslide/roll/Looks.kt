package app.darkslide.roll

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.snapshotFlow
import app.darkslide.core.EngineLook
import app.darkslide.core.FrameEvent
import app.darkslide.core.UI
import app.darkslide.film.FilmEngine
import app.darkslide.film.Small
import app.darkslide.io.Io
import app.darkslide.shell.BusyEvent
import app.darkslide.shell.Debug
import app.darkslide.shell.DragEvent
import app.darkslide.shell.Pointers
import app.darkslide.shell.Shell
import app.darkslide.shell.main
import app.darkslide.shell.toParams
import app.darkslide.stage.Stage
import app.darkslide.views.Kadry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The order for a small picture of [b] through this look; grain is never in it. */
internal fun EngineLook.small(b: Bitmap) = Small(b, film?.id.orEmpty(), paper?.id, toParams(), strength.toFloat())

/**
 * Untouched frames through the loaded recipe, small: the system's thumbnail, developed by the engine. Main thread.
 *
 * Queue: [PER_CALL] pictures a call, one call at a time, in the order asked; one whose askers have all gone is not drawn. It
 * waits, and a call under way ends after the picture it is at, while a value is turned, the test strip or a frame change is
 * on, not while a file is made: its tiles let the pictures through; beside the sheet also while one finger is down (two pull the film and want the neighbour) or the photo moves.
 * With nothing asked for, the two neighbours of the frame in hand are drawn ahead.
 */
object Looks {
    private const val FULL = Gallery.SMALL
    private const val HALF = FULL / 2
    private const val PER_CALL = 3
    /** About sixty pictures at full size, four times as many at half; a few while the app is out of sight. */
    private const val LIMIT = 48 shl 20
    private const val REST = 8 shl 20

    /** While a finger moves the film over the sheet: pictures may come at half size, the full ones follow at rest. */
    var moving = false
        set(on) {
            if (on == field) return
            field = on
            if (on) go() else if (halves) { halves = false; Loaded.again() }        // who shows them asks once more
        }
    private var halves = false

    private val cache = object : LruCache<String, Bitmap>(LIMIT) { override fun sizeOf(key: String, b: Bitmap) = b.allocationByteCount }

    /** The loaded recipe for the engine and its signature: grain is never drawn, so it is not part of it. */
    private class Recipe(val stamp: Int, val look: EngineLook) {
        val sign = "${look.film?.id}|${look.paper?.id}|${look.strength}|${look.params.filterKeys { it != "grain" && it != "grainSize" }.values}"
    }
    private var recipe: Recipe? = null
    private fun recipe(): Recipe = recipe?.takeIf { it.stamp == Loaded.stamp } ?: Recipe(Loaded.stamp, Loaded.look()).also { recipe = it }

    private fun key(shot: Shot, r: Recipe, edge: Int) = "${shot.key}|$edge|${r.sign}"
    private fun kept(shot: Shot, r: Recipe): Bitmap? = cache[key(shot, r, FULL)] ?: if (moving) cache[key(shot, r, HALF)] else null

    /** The picture of an untouched [shot] through the loaded recipe as it is now (Loaded.stamp), at most 512 px: at once, or null. */
    fun ready(shot: Shot): Bitmap? = recipe().let { kept(shot, it) ?: cache[key(shot, it, HALF)] }

    /** The same, drawn if it is not there; null when the photo gives no thumbnail. Cancel it with the cell; ask again when Loaded.stamp changes. */
    suspend fun of(shot: Shot): Bitmap? {
        kept(shot, recipe())?.let { return it }
        val small = Roll.thumbnail(shot, false) ?: return null
        val r = recipe()                                     // the thumbnail may have taken its time
        kept(shot, r)?.let { return it }
        val edge = if (moving) HALF else FULL
        if (moving) halves = true
        val key = key(shot, r, edge)
        val ask = asks.getOrPut(key) { Ask(key, small, r.look, edge) }
        ask.callers++
        go()
        try {
            return ask.done.await()
        } finally {
            if (--ask.callers == 0) {
                asks.remove(key, ask)
                if (drawing.isNotEmpty() && drawing.all { it.callers == 0 }) { halt(); go() }
            }
        }
    }

    // ---- The queue

    private class Ask(val key: String, val small: Bitmap, val look: EngineLook, val edge: Int) {
        val done = CompletableDeferred<Bitmap?>()
        var callers = 0
    }
    private val asks = LinkedHashMap<String, Ask>()
    private var run: Job? = null
    private var drawing = emptyList<Ask>()

    /** Pictures are waited for and may be drawn now. */
    internal val busy: Boolean get() = asks.isNotEmpty() && !held()

    private fun halt() { run?.cancel(); run = null; drawing = emptyList() }

    private fun go() {
        if (run?.isActive == true || held()) return
        if (asks.isEmpty()) return ahead()
        if (Stage.engine.isLost()) return                    // 'engine' says when it is back
        var job: Job? = null
        job = Shell.scope.launch {
            try {
                while (asks.isNotEmpty() && !held()) {
                    val list = asks.values.toList().let { all -> all.filter { it.edge == all[0].edge }.take(PER_CALL) }
                    drawing = list
                    val out = Stage.engine.renderSmall(list.map { it.look.small(it.small) }, list[0].edge)
                    drawing = emptyList()
                    if (Io.timing) time(list, asks.size == list.size)
                    for ((ask, b) in list.zip(out)) {
                        if (b != null) cache.put(ask.key, b)
                        asks.remove(ask.key, ask)
                        ask.done.complete(b)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Shell.fail("no small pictures", e)           // the context was lost
                return@launch
            } finally { if (run === job) { run = null; drawing = emptyList() } }
            ahead()
        }
        if (job?.isActive == true) run = job
    }

    // tests ("roll time"): from a step of the film to the last picture that waited for it, and until it stands on the screen
    private var timed = 0
    private var many = 0
    private fun time(list: List<Ask>, last: Boolean) {
        if (timed != Loaded.stamp) { timed = Loaded.stamp; many = 0 }
        many += list.size
        if (!last) return
        val t0 = Loaded.changedAt
        val said = "$many at ${list[0].edge} px for stamp $timed: ${SystemClock.uptimeMillis() - t0} ms after the step"
        Shell.scope.launch { Stage.drawn(); Log.i("darkslide", "looks: $said, seen after ${SystemClock.uptimeMillis() - t0} ms") }
    }

    // ---- The neighbours

    private var next: Job? = null
    private var nextOf = ""

    private fun ahead() {
        val here = Roll.current ?: return
        if (Kadry.on || held() || nextOf == here.key + recipe().sign) return
        nextOf = here.key + recipe().sign                    // once for a frame and a recipe
        next?.cancel()
        next = Shell.scope.launch { for (dir in intArrayOf(-1, 1)) Roll.beside(dir)?.let { if (it.key !in Roll.marks) of(it) } }
    }

    // ---- What goes first

    private val holds = HashMap<String, Long>()              // why -> until when at most, uptime ms
    private var turned = false                               // a value moves under a finger

    private fun held(): Boolean {
        val now = SystemClock.uptimeMillis()
        holds.values.removeAll { it <= now }
        if (turned || FIRST.any { it in holds }) return true
        return !moving && !Kadry.on && (Pointers.n == 1 || holds.isNotEmpty())
    }
    private val FIRST = listOf("frame", "proba", "open", "lost")

    private val again = Runnable { go() }
    private fun hold(why: String, ms: Long) {
        holds[why] = SystemClock.uptimeMillis() + ms
        main.postDelayed(again, ms + 1)
        if (held()) halt()
    }
    private fun free(why: String) { if (holds.remove(why) != null) go() }

    internal fun init() {
        UI.on("drag") { d -> turned = (d as DragEvent).on; if (turned) halt() else go() }
        UI.on("pointers") { if (held()) halt() else main.postDelayed(again, if (Pointers.n == 0) 120 else 0) }
        UI.on("busy") { b -> b as BusyEvent; if (b.why == "export") return@on; if (b.on) hold(b.why, if (b.why == "tween") 1000 else 10_000) else free(b.why) }
        // the stage may have said 'source' already: then there is nothing left to wait for
        UI.on<FrameEvent> { if (SystemClock.uptimeMillis() - sourceAt > 50) hold("frame", 1500) }
        UI.on("source") { sourceAt = SystemClock.uptimeMillis(); free("frame"); go() }
        UI.on("engine") { go() }
        Shell.app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) = go()
            override fun onActivityStopped(a: Activity) { cache.trimToSize(REST); nextOf = "" }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityResumed(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
        Debug.on("looks") { a ->
            fun n(i: Int, or: Int) = a.getOrNull(i)?.toIntOrNull() ?: or
            if (a.firstOrNull() == "next") Log.i("darkslide", "looks: at hand ${listOf(-1, 1).map { d -> Roll.beside(d)?.let { "${it.name} ${ready(it)?.run { "$width x $height" }}" } }}")
            else if (a.firstOrNull() == "film") film(n(1, 10), n(2, 100).toLong(), n(3, 15))
            else test(n(0, 15), "half" in a, "png" in a)
        }
    }
    private var sourceAt = 0L

    /** "looks n [half] [png]": the first n untouched frames drawn anew, their thumbnails at hand already; png: all on one picture, looks.png in the app's external folder. */
    private fun test(n: Int, half: Boolean, png: Boolean) {
        val shots = Roll.shown.asReversed().filter { it.key !in Roll.marks }.take(n)
        Shell.scope.launch {
            for (s in shots) Roll.thumbnail(s, false)
            cache.evictAll()
            moving = half
            val t0 = System.nanoTime()
            fun ms() = "%.0f".format((System.nanoTime() - t0) / 1e6)
            val at = ArrayList<String>()
            val got = shots.map { s -> async { of(s).also { at.add(if (it == null) "none" else ms()) } } }.awaitAll()
            Log.i("darkslide", "looks: ${shots.size} at ${if (half) HALF else FULL} px in ${ms()} ms, there after $at | ${cache.size() shr 10} KB")
            if (png) withContext(Dispatchers.IO) {
                val side = got.filterNotNull().maxOf { maxOf(it.width, it.height) } + 8
                val all = Bitmap.createBitmap(side * 5, side * ((n + 4) / 5), Bitmap.Config.ARGB_8888)
                got.forEachIndexed { i, b -> b?.let { Canvas(all).drawBitmap(it, i % 5 * side + (side - it.width) / 2f, i / 5 * side + (side - it.height) / 2f, null) } }
                File(Shell.app.getExternalFilesDir(null), "looks.png").outputStream().use { all.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            moving = false
        }
    }

    /** "looks film steps ms [n]": a finger moves the film over a sheet of n frames, a step every [ms], then lifts. Each step asks for all of them anew and gives up the last ones. */
    private fun film(steps: Int, ms: Long, n: Int) {
        val shots = Roll.shown.asReversed().filter { it.key !in Roll.marks }.take(n)
        Shell.scope.launch {
            for (s in shots) Roll.thumbnail(s, false)
            var t0 = 0L
            var there = 0
            var stamp = -1
            val cells = launch {
                snapshotFlow { Loaded.stamp }.collectLatest {
                    t0 = SystemClock.uptimeMillis()
                    there = 0
                    stamp = it
                    var small = 0
                    coroutineScope { for (s in shots) launch { of(s)?.let { b -> there++; if (maxOf(b.width, b.height) <= HALF) small++ } } }
                    Log.i("darkslide", "looks: stamp $it ${Loaded.name()}: $there of ${shots.size} ($small small) in ${SystemClock.uptimeMillis() - t0} ms")
                }
            }
            moving = true
            for (i in 1..steps) {
                delay(ms)
                if (there < shots.size) Log.i("darkslide", "looks: stamp $stamp given up with $there of ${shots.size}")
                if (!Loaded.step(1)) break
            }
            delay(ms)
            moving = false
            delay(3000)
            cells.cancel()
        }
    }
}
