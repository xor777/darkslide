package app.darkslide.io

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import app.darkslide.core.FrameEvent
import app.darkslide.core.FrameSource
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.has
import app.darkslide.core.t
import app.darkslide.core.toEngine
import app.darkslide.film.Source
import app.darkslide.roll.Gallery
import app.darkslide.roll.Loaded
import app.darkslide.roll.Looks
import app.darkslide.roll.Roll
import app.darkslide.roll.Shot
import app.darkslide.shell.BusyEvent
import app.darkslide.shell.Check
import app.darkslide.shell.Debug
import app.darkslide.shell.Drawer
import app.darkslide.shell.Edge
import app.darkslide.shell.Layout
import app.darkslide.shell.Pointers
import app.darkslide.shell.ReadyEvent
import app.darkslide.shell.Shell
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.ink
import app.darkslide.shell.main
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.setAll
import app.darkslide.stage.Proba
import app.darkslide.stage.Stage
import app.darkslide.views.Kadry
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

/** Opening and saving (js/io.js, spec 9). */
object Io {
    /** Every word of the plate can be read: a state lasts at least this long. */
    private const val DWELL = 260L
    /** «Готово» stays for 1,2 s; taps are ignored for 1,5 s. */
    private const val DONE_MS = 1200L
    private const val QUIET_MS = 1500L
    /** The second tap of a double tap neither stops what the first one began nor begins what it stopped. */
    private const val TWICE_MS = 500L
    /** A note that stood for less than this, the way of the drawer included, was not read. */
    private const val UNREAD_MS = 1500L

    private enum class Plate(val word: String) { IDLE("top.save"), PRINT("plate.print"), PACK("plate.pack"), DONE("plate.done") }

    private var plate by mutableStateOf(Plate.IDLE)
    private var progress by mutableFloatStateOf(0f)

    /** The own photo: its frame, the engine's picture and whether that is smaller than the file, what the file says of itself. [thin]: so far only the thumbnail. */
    private class Own(val shot: Shot, val source: FrameSource, val reduced: Boolean, val facts: PhotoFacts?, val thin: Boolean = false) {
        val uri: Uri get() = Uri.parse(shot.uri)
    }
    private var own: Own? = null
    /** The own photo as the engine has it. */
    internal val source: FrameSource? get() = own?.source

    /** One export. [gate]: 0 it may be stopped, 1 the file is being made visible, 2 stopped. */
    private class Run(val print: Roll.Print?) { val gate = AtomicInteger(0); var job: Job? = null; val off get() = gate.get() == 2 }
    private var run: Run? = null
    private var turned = -10_000L                    // when a tap last started or stopped a run
    private var doneAt = -10_000L

    private var seen = false                         // the activity is in front
    private var unsaid: String? = null               // the note of a save that ended out of sight
    private var said: Pair<String, Long>? = null     // the last one that was shown, and when

    private var opening: Job? = null
    private var reviving = false
    private var badOpen = false                      // the failure in the edge line is a photo that did not open
    private var launch: (() -> Unit)? = null
    /** The frame that was asked for and does not stand on the stage yet. */
    internal var aim: Shot? = null
        private set
    private var loadedAt = -10_000L
    internal var timing = false                      // tests: the log says when pictures stood on the screen
    private var asked = -10_000L

    private val prefs get() = Shell.app.getSharedPreferences("io", Context.MODE_PRIVATE)
    private val packed get() = File(Shell.app.cacheDir, "save.tmp")
    private fun now() = SystemClock.uptimeMillis()

    /** Says that the file is there; out of sight, of the app or of the interface alone, it waits for the return. */
    private fun saved(text: String) { unsaid = text; say() }
    private fun say() {
        val text = unsaid ?: return
        if (!seen || Drawer.away > 0f) return
        unsaid = null
        if (Edge.note(text)) said = text to now()
    }

    private val sight = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(a: Activity) = Unit
        override fun onActivityResumed(a: Activity) { seen = true; say() }
        override fun onActivityStopped(a: Activity) = Unit
        override fun onActivityCreated(a: Activity, saved: Bundle?) = Unit
        override fun onActivityPaused(a: Activity) { seen = false }        // not only when stopped: that comes up to a second after the person has left
        override fun onActivitySaveInstanceState(a: Activity, out: Bundle) = Unit
        override fun onActivityDestroyed(a: Activity) = Unit
    }

    fun init() {
        Shell.app.registerActivityLifecycleCallbacks(sight)
        Shell.scope.launch(Dispatchers.IO) { if (run == null) packed.delete() }      // left by a process that died
        Loaded.init()
        Looks.init()
        // an untouched frame in hand goes with the loaded recipe; under the sheet not before that is left, by a tap or without
        Shell.scope.launch { snapshotFlow { Loaded.stamp to Kadry.on }.collect { if (!it.second && Pointers.n == 0) follow() } }
        // tests: "io save", "io cancel", "io open <uri>", "io frame <id>"
        Debug.on("io") { a ->
            when (a.firstOrNull()) {
                "save" -> save()
                "cancel" -> cancel()
                "open" -> a.getOrNull(1)?.let { Roll.take(listOf(Uri.parse(it))) }
                "frame" -> a.getOrNull(1)?.let { State.openFrame(it) }
            }
        }
        // an own photo was open when the process died: its picture comes back by its address
        UI.on("ready") { e ->
            e as ReadyEvent
            if (!e.info.lostOwn) return@on
            val shot = Roll.last()
            val old = prefs.getString("own", null)               // from a version without the roll
            // what was written down may be the frame before: the one in hand is remembered at once, the model writes a little later
            if (shot != null) load(shot, Lost(e.own.takeIf { e.ownKey == shot.key }, State.storedOwn().takeIf { e.storedKey == shot.key }))
            else if (old == null) openFailed(UI.t("src.lost"))
            else Shell.scope.launch {
                val s = withContext(Dispatchers.IO) { runCatching { Gallery.shot(Shell.app.contentResolver, Uri.parse(old)) }.getOrNull() }
                if (s != null) load(s, Lost(e.own, State.storedOwn())) else openFailed(UI.t("src.lost"))
            }
        }
        UI.on("away") { if (it == 0f) say() }
        // the interface went away before the note could be read: once more on the return
        UI.on("hidden") { if (it == true) said?.let { (text, t) -> if (now() - t < UNREAD_MS) unsaid = text; said = null } }
        UI.on<FrameEvent> {
            // another frame stops a running print; a picture that is already being packed is whole
            if (plate == Plate.PRINT && stop()) Edge.note(UI.t("save.stopped"))
            if (it.id != "own" && (reviving || aim != null)) { reviving = false; aim = null; opening?.cancel(); quick() }      // the user has moved on
            if (it.id == "own" && it.source == null) { Roll.back(); follow() }
            if (it.id == "own" && own?.thin == true && opening?.isActive != true) sharpen()
            if (badOpen) { badOpen = false; Edge.clear(true) }
        }
    }

    // ---- Opening

    /** The system's photo picker. */
    fun pick() {
        if (now() - asked < 700) return
        asked = now()
        val go = launch
        if (go == null) { Shell.fail("the photo picker has no page to start from", null); return }
        try { go() } catch (e: RuntimeException) { Shell.fail("the photo picker did not start", e) }
    }

    /** Opens a frame of the roll. [chosen]: the person has just picked this one photo by hand. */
    internal fun open(shot: Shot, chosen: Boolean = false) {
        // It is in hand, on the stage or behind a demo frame, also while another one is on its way: the model has its newest
        // state, a file may not have it yet. So nothing is read; the other one stays away.
        if (own != null && shot.key == Roll.hand?.key && State.ownPhoto() != null) {
            if (aim != null) { aim = null; opening?.cancel(); quick() }
            if (State.frameId != "own") State.openFrame("own") else follow()
            if (own?.thin == true && opening?.isActive != true) sharpen()
            return
        }
        load(shot, null, chosen)
    }

    internal fun refused(e: Throwable) { Shell.fail("the photo could not be opened", e); openFailed(refusal(e)) }

    private fun openFailed(text: String) { Edge.fail(text); badOpen = true }

    /** The message for a refused file; the native wording where the deck has it. */
    private fun refusal(e: Throwable): String {
        val why = (e as? Refused)?.why ?: "broken"
        val name = (e as? Refused)?.name
        return when {
            e is FileNotFoundException -> UI.t("open.gone")
            e is SecurityException -> UI.t("src.lost")
            why == "heavy" || why == "big" -> UI.t("open.$why")
            name != null && UI.has("open.$why.named") -> UI.t("open.$why.named", "type" to name)
            else -> UI.t("open.type")
        }
    }

    /** What the process that died left of the photo in hand: all of it, or its frame alone. */
    private class Lost(val hot: Any?, val stored: Any?) {
        /** What was open and selected in it. */
        val sel: Any? get() = (((hot ?: stored) as? Map<*, *>)?.get("frame") as? Map<*, *>)?.get("sel")
    }

    /** Two at a time: one that is not wanted any more cannot be stopped inside, and must not hold up the next. */
    private val decoder = Dispatchers.IO.limitedParallelism(2)

    private suspend fun decoded(shot: Shot): Pair<Photo, PhotoFacts?> = withContext(decoder) {
        val resolver = Shell.app.contentResolver
        val uri = Uri.parse(shot.uri)
        val photo = openPhoto(resolver, uri)
        if (!isActive) { photo.bitmap.recycle(); ensureActive() }
        photo to readFacts(resolver, uri)
    }

    private var waiting = false
    private val slow = Runnable { waiting = true; UI.emit("busy", BusyEvent(true, "open")) }
    /** Something stands on the stage, or nothing will: the line «Открываю» goes, or never comes. */
    private fun quick() {
        main.removeCallbacks(slow)
        if (waiting) { waiting = false; UI.emit("busy", BusyEvent(false, "open")) }
    }

    /**
     * The frame opens with its thumbnail, developed by the engine like the photo itself, and the photo takes its place when
     * it has been decoded. [lost]: the photo in hand comes back after the end of the process.
     */
    private fun load(shot: Shot, lost: Lost?, chosen: Boolean = false) {
        val t0 = now()
        val hasty = t0 - loadedAt < 400              // leafing: most of these photos will not be looked at
        loadedAt = t0
        opening?.cancel()
        badOpen = false
        Edge.clear(true)                             // a new attempt: what the line said of the last one is over
        reviving = lost != null
        aim = shot
        main.removeCallbacks(slow)
        if (!waiting) main.postDelayed(slow, 150)
        lateinit var job: Job
        job = Shell.scope.launch(start = CoroutineStart.LAZY) {
            var before = own                         // to go back to, should the photo not come
            val demo = State.frameId != "own"
            var begun = false
            try {
                if (shot.bytes > MAX_BYTES) throw Refused("heavy", typeName(shot.mime, shot.name))
                if (shot.w.toLong() * shot.h > MAX_PIXELS) throw Refused("big", typeName(shot.mime, shot.name))
                val left = async { lost?.hot?.takeIf(::worked) ?: Roll.development(shot) ?: lost?.stored?.takeIf(::worked) }
                val photo = async {
                    if (hasty) delay(120)
                    try { Result.success(decoded(shot)) } catch (e: CancellationException) { throw e } catch (e: Throwable) { Result.failure(e) }       // OutOfMemoryError included
                }
                val small = async { Roll.thumbnail(shot, true) }
                val thumb = select<Bitmap?> { photo.onAwait { null }; small.onAwait { it } }?.takeIf { alike(it.width, it.height, shot.w, shot.h) }
                if (thumb != null) {
                    val state = left.await()
                    begun = true
                    begin(Own(shot, FrameSource(thumb, shot.w, shot.h), reduced = true, facts = null, thin = true), state, lost?.sel)
                    time("first picture of ${shot.name}", t0)
                    Roll.prefetch()
                }
                val (picture, facts) = photo.await().getOrThrow()
                small.cancel()
                val fine = Own(shot, FrameSource(picture.bitmap, picture.w, picture.h), picture.reduced, facts)
                if (!begun) {
                    val state = left.await()
                    begun = true
                    begin(fine, state, lost?.sel)
                    Roll.prefetch()
                } else refine(fine)
                Roll.opened(shot)
                before = null                        // a finished job is not collected with its bitmaps in it
                time("the photo ${shot.name} ${picture.w}x${picture.h}", t0)
                if (chosen && picture.reduced) Edge.note(UI.t("open.reduced", "w" to picture.bitmap.width, "h" to picture.bitmap.height))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Shell.fail("the photo could not be opened", e)
                Roll.failed(shot, e)
                aim = null
                reviving = false
                if (begun) back(before, demo)
                openFailed(if (lost == null) refusal(e) else UI.t("src.lost"))
            }
            quick()
            if (opening === job) opening = null
        }
        opening = job                                // before it runs: with everything at hand it goes far at once
        job.start()
    }

    private fun alike(w: Int, h: Int, ofW: Int, ofH: Int) = ofW > 0 && ofH > 0 && kotlin.math.abs(w.toFloat() * ofH / (h.toFloat() * ofW) - 1) < .02f

    /** [state] null: an untouched frame. [sel]: what is selected in it, else what is now. */
    private fun begin(next: Own, state: Any?, sel: Any? = null) {
        val lost = reviving
        reviving = false
        aim = null
        Roll.leave()
        own = next
        Roll.arrive(next.shot, lost)
        if (state == null || !State.reviveOwn(state, next.source)) fresh(next.source, sel)
        quick()
    }

    /** The own photo as an untouched frame: the loaded recipe, neutral light, a history that begins. */
    internal fun fresh(source: FrameSource, sel: Any? = null) {
        val f = Loaded.fresh()?.let { if (sel == null) it else it + ("sel" to sel) }
        if (f == null || !State.reviveOwn(mapOf("frame" to f), source)) State.openFrame("own", source)
    }

    /** What the last process left of a frame shows work: steps, or light (an untouched frame has none). */
    private fun worked(state: Any?): Boolean {
        val m = state as? Map<*, *> ?: return false
        return ((m["steps"] as? List<*>)?.size ?: 0) > 1 || ((m["frame"] as? Map<*, *>)?.get("light") as? Map<*, *>).orEmpty().values.any { (it as? Number)?.toDouble() != 0.0 }
    }

    /** The untouched frame in hand takes the loaded recipe over if that has changed while it was not looked at; no step of its history. */
    private fun follow() {
        val source = own?.source ?: return
        if (aim != null || State.frameId != "own" || Roll.hand?.key.let { it == null || it in Roll.marks }) return
        // light without a mark: work from a version without the roll
        if (State.history().steps.size > 1 || State.frame.light.toMap().values.any { it != 0.0 } || Loaded.fits(State.frame)) return
        fresh(source)
    }

    /** The photo itself has come for the frame that opened with its thumbnail. */
    private fun refine(fine: Own) {
        if (own?.shot?.key != fine.shot.key || State.ownPhoto() == null) return          // closed meanwhile
        own = fine
        val said = State.ownPhoto()!!
        // the gallery had other proportions than the file: the frame opens anew, as it stands
        if (State.frameId == "own" && !alike(fine.source.width, fine.source.height, said.width, said.height)) {
            State.commit()
            State.reviveOwn(State.dumpOwn(), fine.source)
        } else Stage.refine(Source(fine.source.base as Bitmap))
    }

    /** A frame that opened with its thumbnail and has no photo behind it: the one before stands there again. */
    private suspend fun back(before: Own?, demo: Boolean) {
        if (State.frameId != "own") return
        // over a demo frame that one comes back, and no own photo is left open behind it
        if (demo || before == null || before.shot.key == own?.shot?.key) { State.closeOwn(); return }
        begin(before, Roll.development(before.shot))
        if (before.thin) sharpen()
    }

    /** The photo for a frame that has only its thumbnail: its decoding was cancelled. */
    private fun sharpen() {
        val thin = own ?: return
        opening = Shell.scope.launch {
            try {
                val (picture, facts) = decoded(thin.shot)
                if (own === thin) refine(Own(thin.shot, FrameSource(picture.bitmap, picture.w, picture.h), picture.reduced, facts))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                refused(e)
                Roll.failed(thin.shot, e)
            }
        }
    }

    private fun time(what: String, t0: Long) {
        if (!timing) return
        val said = now() - t0
        Shell.scope.launch { Stage.drawn(); Log.i("darkslide", "roll: $what: given after $said ms, drawn after ${now() - t0} ms") }
    }

    // ---- Saving

    /** Ctrl+S: starts an export or stops the running one; ignored while a finger is down. */
    fun save() { if (Pointers.n == 0) tapped() }

    /** Stops a running export without a word. */
    fun cancel() { if (stop() && !Kadry.on) follow() }

    private fun tapped() {
        val t = now()
        if (t - turned < TWICE_MS) return
        when (plate) {
            Plate.PRINT, Plate.PACK -> if (stop()) { turned = t; Edge.note(UI.t("save.stopped")); follow() }
            Plate.DONE -> Unit
            Plate.IDLE -> if (t - doneAt >= QUIET_MS) { turned = t; start() }
        }
    }

    /** NativeDeck's save.nohost says that there is no room left. */
    private fun failed(e: Throwable? = null) = Edge.fail(UI.t(if (noRoom(e)) "save.nohost" else "save.fail"), UI.t("act.retry")) { turned = -10_000L; tapped() }

    private fun noRoom(e: Throwable?) = generateSequence(e) { it.cause }.take(8).any { it is ErrnoException && it.errno == OsConstants.ENOSPC }

    /** False when there is nothing to stop, or when the file is already there. */
    private fun stop(): Boolean {
        val r = run ?: return false
        if (!r.gate.compareAndSet(0, 2)) return false
        run = null
        plate = Plate.IDLE
        r.job?.cancel()
        r.print?.let(Roll::stopped)
        UI.emit("busy", BusyEvent(false, "export"))
        return true
    }

    private fun start() {
        val engine = Stage.engine
        if (engine.isLost() || !engine.hasSource()) return failed()
        if (now() - Shell.otherTouch < 1000) Check.count("savetouch")
        if (Proba.isOpen) Proba.close()
        Stage.release()
        main.removeCallbacks(toIdle)
        badOpen = false
        unsaid = null
        Edge.clear(true)

        // everything the file depends on, as it stands at the tap
        val look = UI.toEngine(State.frame)
        val film = State.film().id
        val paper = State.paper()?.id
        val edge = State.settings.exportEdge
        val png = State.settings.exportType == "png"
        val photo = own.takeIf { State.frameId == "own" }
        val resolver = Shell.app.contentResolver
        val r = Run(Roll.printing())
        run = r
        progress = 0f
        plate = Plate.PRINT
        UI.emit("busy", BusyEvent(true, "export"))
        r.job = Shell.scope.launch {
            val file = File(Shell.app.cacheDir, "save${r.hashCode()}.tmp")
            var full: Photo? = null
            var facts = photo?.facts
            try {
                val t0 = now()
                if (photo != null && (photo.thin || !previewIsEnough(photo.reduced, edge))) {
                    full = withContext(Dispatchers.IO) { whole(photo.uri) }
                    if (full == null && photo.thin) throw FileNotFoundException("only the thumbnail of ${photo.shot.name} is there")
                    if (photo.thin) facts = withContext(Dispatchers.IO) { readFacts(resolver, photo.uri) }
                }
                val picture = coroutineScope {
                    // the engine takes its values at the call: the tap's, then at once what the screen had
                    val was = engine.getLook()
                    val params = engine.getParams()
                    val strength = engine.getStrength()
                    engine.setAll(look)
                    val job = async(start = CoroutineStart.UNDISPATCHED) {
                        engine.export(edge, full?.let { Source(it.bitmap) }) { if (run === r) progress = it }
                    }
                    engine.setLook(was.filmId, was.paperId)
                    engine.setParams(params)
                    engine.setStrength(strength)
                    job.await()
                }
                full?.bitmap?.recycle()
                full = null
                val t1 = now()
                delay(t0 + DWELL - t1)
                plate = Plate.PACK
                val t2 = now()
                val w = picture.width
                val h = picture.height
                val number = withContext(Dispatchers.IO) {
                    pack(file, picture, png, facts) { r.off }
                    picture.recycle()
                    nextNumber(State.settings.exportSeq, savedNames(resolver))
                }
                val name = fileName(film, paper, number, png)
                delay(t2 + DWELL - now())
                val bytes = file.length()
                withContext(Dispatchers.IO) { publish(resolver, file, name, png, facts?.taken, facts?.zoned == true) { r.gate.compareAndSet(0, 1) } }
                Log.i("darkslide", "saved $name: $w x $h, $bytes bytes; print ${t1 - t0} ms, all ${now() - t0} ms")
                State.setting("exportSeq", number)
                r.print?.let(Roll::printed)
                run = null
                plate = Plate.DONE
                doneAt = now()
                main.postDelayed(toIdle, DONE_MS)
                UI.emit("busy", BusyEvent(false, "export"))
                saved(UI.t("save.ok", "w" to w, "h" to h, "type" to if (png) "PNG" else "JPEG"))
            } catch (e: Throwable) {                 // OutOfMemoryError included
                if (r.off) return@launch             // stopped: said and tidied there
                if (run === r) {
                    run = null
                    plate = Plate.IDLE
                    r.print?.let(Roll::stopped)
                    UI.emit("busy", BusyEvent(false, "export"))
                    if (!Kadry.on) follow()
                }
                Shell.fail("the picture was not saved", e)
                failed(e)
            } finally {
                full?.bitmap?.recycle()
                file.delete()
            }
        }
    }

    private val toIdle = Runnable { if (plate == Plate.DONE) plate = Plate.IDLE }

    /** The photo at its full size for the file; null when its address no longer answers: then the screen's copy is saved. */
    private fun whole(uri: Uri): Photo? {
        val free = ActivityManager.MemoryInfo().also { Shell.app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.availMem
        return try {
            // the photo, the file's picture and the GPU's copy take four bytes a pixel each
            decode(Shell.app.contentResolver, uri, maxPixels = maxOf(SAFE_PIXELS, free / 16))
        } catch (e: IOException) {
            Shell.fail("the photo is not there any more: the file is made from the screen's copy", e); null
        } catch (e: SecurityException) {
            Shell.fail("the photo may not be read any more: the file is made from the screen's copy", e); null
        }
    }

    // ---- On screen

    /** The plate in the top row: a slot of 116 × 48 (52) dp; [low] keeps the content in the row while the slot hangs over it. */
    @Composable
    fun SavePlate(L: Layout, low: Modifier) {
        val p = rememberPress()
        Box(Modifier.fillMaxSize().press(p) { tapped() }.then(low), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth().height(L.plate.dp).border(1.dp, T.ink3, RoundedCornerShape(2.dp)), contentAlignment = Alignment.Center) {
                Txt(UI.t(plate.word), Type.top.bound(), if (plate == Plate.IDLE) p.ink() else p.ink(T.ink))
                Bar()
            }
        }
    }

    /** 2 dp of safelight along the plate's lower edge, as long as the print has come. */
    @Composable
    private fun Bar() {
        val on = plate == Plate.PRINT
        val x by animateFloatAsState(if (on) progress else 0f, if (on) tween(90, easing = LinearEasing) else snap(), label = "print")
        Canvas(Modifier.fillMaxSize().padding(1.dp)) {
            if (x <= 0f) return@Canvas
            val h = 2.dp.toPx()
            drawRect(T.safe, Offset(0f, size.height - h), Size(size.width * x.coerceAtMost(1f), h))
        }
    }

    /** Always composed, draws nothing: the place for activity results. */
    @Composable
    fun Host() {
        // one contract for the life of the page: a new one at every recomposition would register anew and could lose an answer on its way
        val picker = rememberLauncherForActivityResult(remember { PickMultipleVisualMedia() }) { Roll.take(it) }
        val asker = rememberLauncherForActivityResult(remember { RequestMultiplePermissions() }) { Roll.answered() }
        DisposableEffect(asker) {
            val mine: () -> Unit = { asker.launch(Gallery.WANTED) }
            Roll.asker = mine
            onDispose { if (Roll.asker === mine) Roll.asker = null }
        }
        DisposableEffect(picker) {
            val mine: () -> Unit = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
            launch = mine
            // The page that is left by Back is taken apart after the next one is already up (Back, then straight back in):
            // it must not take the picker of its successor with it.
            onDispose { if (launch === mine) launch = null }
        }
    }
}
