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
import androidx.compose.runtime.mutableIntStateOf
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
import app.darkslide.shell.Live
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
import app.darkslide.shell.sceneSource
import app.darkslide.shell.setAll
import app.darkslide.shell.settled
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

/** Opening and saving (js/io.js). */
object Io {
    /** Every word of the plate can be read: a state lasts at least this long. */
    private const val DWELL = 260L
    /** «Готово» stays for 1,2 s, less when the next file is waiting. */
    private const val DONE_MS = 1200L
    /** A note that stood for less than this, the way of the drawer included, was not read. */
    private const val UNREAD_MS = 1500L

    private enum class Plate(val word: String) { IDLE("top.save"), PRINT("plate.print"), PACK("plate.pack"), DONE("plate.done"), WAIT("plate.wait") }

    private var plate by mutableStateOf(Plate.IDLE)  // of the file being made, whichever frame it is of
    private var progress by mutableFloatStateOf(0f)
    /** The frame whose file has just come: its plate says so for [DONE_MS]. */
    private var lastMade by mutableStateOf<String?>(null)
    /** Raised when the saves change: they are no Compose state, the plate reads them again. */
    private var turn by mutableIntStateOf(0)

    /** The own photo: its frame, the engine's picture and whether that is smaller than the file, what the file says of itself. [thin]: so far only the thumbnail. */
    private class Own(val shot: Shot, val source: FrameSource, val reduced: Boolean, val facts: PhotoFacts?, val thin: Boolean = false) {
        val uri: Uri get() = Uri.parse(shot.uri)
    }
    private var own: Own? = null
    /** The own photo as the engine has it. */
    internal val source: FrameSource? get() = own?.source

    /** The file being made. [gate]: 0 it may be stopped, 1 the file is being made visible, 2 stopped. */
    private class Run(val slip: Slip) { val gate = AtomicInteger(0); var job: Job? = null; val off get() = gate.get() == 2 }
    private var run: Run? = null
    private val saves = Saves()
    private var worker: Job? = null
    /** What a process that died in the middle of a save left behind is gone. */
    private lateinit var tidied: Job
    /** A file that did not come: what was asked for, and whether room was what lacked. */
    private class Miss(val slip: Slip, val room: Boolean)
    private val missed = ArrayList<Miss>()           // did not become files: «Ещё раз» in the edge line takes them all

    private var seen = false                         // the activity is in front
    private val unsaid = ArrayDeque<String>()        // the notes of finished files that were not shown yet
    private var telling: Job? = null
    private var said: Pair<String, Long>? = null     // the last one that was shown, and when
    private var ours: Edge.Line? = null              // what the edge line said last of a save

    private var opening: Job? = null
    private var reviving = false
    private var late = false                         // the loaded recipe is to be taken over when the finger lifts
    private var badOpen = false                      // the failure in the edge line is a photo that did not open
    private var launch: (() -> Unit)? = null
    /** The frame that was asked for and does not stand on the stage yet. */
    internal var aim by mutableStateOf<Shot?>(null)
        private set
    private var loadedAt = -10_000L
    internal var timing = false                      // tests: the log says when pictures stood on the screen
    private var asked = -10_000L

    private val prefs get() = Shell.app.getSharedPreferences("io", Context.MODE_PRIVATE)
    private fun now() = SystemClock.uptimeMillis()

    /** Says that the file is there, once for each; out of sight, of the app or of the interface alone, it waits for the return, and under a message for its end. */
    private fun saved(text: String) { unsaid.add(text); say() }
    private fun say() {
        if (telling?.isActive == true) return
        telling = Shell.scope.launch {
            while (unsaid.isNotEmpty() && seen && Drawer.away == 0f) {
                if (!Edge.note(unsaid.first())) { snapshotFlow { Edge.line }.first { it == null || it.grade < Edge.Grade.MESSAGE }; continue }
                ours = Edge.line
                said = unsaid.removeFirst() to now()
                delay(UNREAD_MS)                     // the next one does not take its place unread
            }
        }
    }
    /** What the line says of a save outlives the frame; the rest is over with it. */
    private fun clear() { if (Edge.line.let { it == null || it !== ours }) Edge.clear(true) }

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
        tidied = Shell.scope.launch(Dispatchers.IO) { tidy(Shell.app) }
        Looks.init()
        // an untouched frame in hand goes with the loaded recipe; under the sheet not before that is left, by a tap or without
        Shell.scope.launch { snapshotFlow { Loaded.stamp to Kadry.on }.collect { if (!it.second && Pointers.n == 0) follow() } }
        // the failure line names a frame as it is seen from the one in hand, by its number in the view in sight
        Shell.scope.launch {
            snapshotFlow { Live.marks; inHand() to missed.lastOrNull()?.slip?.print?.let(Roll::number) }.collect { reword() }
        }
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
        // after the finger's own step has been written
        UI.on("pointers") { if (it == 0 && late) { late = false; main.post { if (!Kadry.on && Pointers.n == 0) follow() } } }
        UI.on("away") { if (it == 0f) say() }
        // the interface went away before the note could be read: once more on the return
        UI.on("hidden") { if (it == true) { said?.let { (text, t) -> if (now() - t < UNREAD_MS) unsaid.addFirst(text) }; said = null } }
        UI.on<FrameEvent> {
            if (it.id != "own" && (reviving || aim != null)) { reviving = false; aim = null; opening?.cancel(); quick() }      // the user has moved on
            if (it.id == "own" && it.source == null) { Roll.back(); follow() }
            if (it.id == "own" && own?.thin == true && opening?.isActive != true) sharpen()
            if (badOpen) { badOpen = false; clear() }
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
        clear()                                      // a new attempt: what the line said of the last one is over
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
                val borrowed = lost == null && Roll.borrowed(shot)
                val left = async { lost?.hot?.takeIf(::worked) ?: Roll.development(shot) ?: lost?.stored?.takeIf(::worked) }
                val photo = async {
                    if (hasty) delay(120)
                    try { Result.success(decoded(shot)) } catch (e: CancellationException) { throw e } catch (e: Throwable) { Result.failure(e) }       // OutOfMemoryError included
                }
                val small = async { Roll.thumbnail(shot, true) }
                val thumb = select<Bitmap?> { photo.onAwait { null }; small.onAwait { it } }?.takeIf { alike(it.width, it.height, shot.w, shot.h) }
                suspend fun state(): Any? {
                    val was = left.await()
                    if (lost != null) return was
                    // «Ещё раз» may have given it a development while the old one was read
                    if (was == null) return if (Roll.developed(shot)) Roll.development(shot) else null
                    // a lent one is gone with the file that was called back meanwhile: the frame is untouched again
                    return was.takeUnless { borrowed && !Roll.developed(shot) }
                }
                if (thumb != null) {
                    val state = state()
                    begun = true
                    begin(Own(shot, FrameSource(thumb, shot.w, shot.h), reduced = true, facts = null, thin = true), state, lost?.sel)
                    time("first picture of ${shot.name}", t0)
                    Roll.prefetch()
                }
                val (picture, facts) = photo.await().getOrThrow()
                small.cancel()
                val fine = Own(shot, FrameSource(picture.bitmap, picture.w, picture.h), picture.reduced, facts)
                if (!begun) {
                    val state = state()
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
        reviving = false
        aim = null
        Roll.leave()
        own = next
        Roll.arrive(next.shot)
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
        if (State.history().i > 0 || State.frame.light.toMap().values.any { it != 0.0 } || Loaded.fits(State.frame)) return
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

    /** Ctrl+S: the frame in hand is saved, or its running save is stopped; ignored while a finger is down. */
    fun save() { if (Pointers.n == 0) tapped() }

    /** Stops the file being made without a word; the ones that wait go on. */
    fun cancel() { if (stop() && !Kadry.on) follow() }

    private fun tapped() {
        val asked = aim                              // it is seen already, small, and will stand on the stage in a moment
        val key = inHand() ?: return
        when (saves.tap(key, now())) {
            Tap.NOTHING -> Unit
            Tap.STOP -> if (stop()) { Edge.note(UI.t("save.stopped")); follow() }
            Tap.DROP -> if (recall(key)) { Edge.note(UI.t("save.stopped")); follow() }
            Tap.TAKE -> if (asked != null) ahead(asked) else take()
        }
    }

    /** The frame the plate speaks of and a tap on it means: the one asked for, else the one on the stage. */
    private fun inHand(): String? = aim?.key ?: if (State.frameId == "own") own?.shot?.key else State.frameId

    /** The files of the frame [key] that wait are called back; the one being made goes on. False: none waited. */
    private fun recall(key: String): Boolean {
        val called = saves.drop(key)
        for (s in called) s.print?.let(Roll::stopped)
        turn++
        return called.isNotEmpty()
    }

    private fun take() {
        if (now() - Shell.otherTouch < 1000) Check.count("savetouch")
        if (Proba.isOpen) Proba.close()
        Stage.release()
        badOpen = false
        val photo = own.takeIf { State.frameId == "own" }
        val print = Roll.printing()
        val png = State.settings.exportType == "png"
        take(Slip(photo?.shot?.key ?: State.frameId, photo?.shot?.uri, UI.toEngine(State.frame), State.settings.exportEdge, png,
            photo?.facts, photo?.thin == false, print, if (png) 0 else Hdr.level), Stage.engine.run { !isLost() && hasSource() })
    }

    /** The frame that was asked for and does not stand on the stage yet. */
    private fun ahead(shot: Shot) {
        val edge = State.settings.exportEdge
        val png = State.settings.exportType == "png"
        val hdr = if (png) 0 else Hdr.level
        val fresh = Loaded.fresh()
        Shell.scope.launch {
            val (print, look) = Roll.printing(shot, fresh) ?: return@launch failed(null)
            take(Slip(shot.key, shot.uri, look, edge, png, print = print, hdr = hdr), !Stage.engine.isLost())
        }
    }

    private fun take(s: Slip, may: Boolean) {
        // this frame's earlier failure is over; another one's still offers its «Ещё раз»
        missed.removeAll { it.slip.key == s.key }
        if (missed.isEmpty() && Edge.line.let { it != null && it === ours && it.grade == Edge.Grade.FAIL }) ours = null
        clear()
        reword()
        if (!may) return failed(s)
        if (saves.take(s)) work() else s.print?.let(Roll::stopped)
        turn++
    }

    /** One file after another: the next photo is not decoded before the last one is gone. */
    private fun work() {
        if (worker?.isActive == true) return
        worker = Shell.scope.launch {
            tidied.join()
            while (true) {
                val r = Run(saves.next() ?: break)
                run = r
                turn++
                main.removeCallbacks(toIdle)
                progress = 0f
                plate = Plate.PRINT
                UI.emit("busy", BusyEvent(true, "export"))
                val job = launch(start = CoroutineStart.LAZY) { make(r) }
                r.job = job
                job.join()
                if (plate == Plate.DONE && saves.left > 0) delay(DWELL)
            }
        }
    }

    /** False when there is nothing to stop, or when the file is already there. */
    private fun stop(): Boolean {
        val r = run ?: return false
        if (!r.gate.compareAndSet(0, 2)) return false
        over(false)
        r.job?.cancel()
        r.slip.print?.let(Roll::stopped)
        return true
    }

    /** The running file is there, was stopped or will not come. */
    private fun over(made: Boolean) {
        saves.over(now(), made)
        if (made) { main.removeCallbacks(unmade); lastMade = run?.slip?.key; main.postDelayed(unmade, DONE_MS) }
        run = null
        turn++
        progress = 0f
        plate = if (made) Plate.DONE else if (saves.left > 0) Plate.PRINT else Plate.IDLE
        if (made) main.postDelayed(toIdle, DONE_MS)
        UI.emit("busy", BusyEvent(false, "export"))
    }

    /** NativeDeck's save.nohost says that there is no room left. «Ещё раз» makes the files the taps asked for, wherever the hand is by then. */
    private fun failed(s: Slip?, e: Throwable? = null) {
        s?.print?.let(Roll::stopped)
        if (Edge.line.let { it == null || it !== ours || it.grade != Edge.Grade.FAIL }) missed.clear()      // the failure was dismissed
        val room = noRoom(e)
        s?.let { missed.add(Miss(it, room)) }
        tell(why(s, room))
    }

    /** The failure line and its «Ещё раз». */
    private fun tell(words: String) {
        Edge.fail(words, UI.t("act.retry")) {
            val again = missed.map { it.slip }
            missed.clear()
            for (m in again) { m.print?.let(Roll::again); if (!saves.take(m)) m.print?.let(Roll::stopped) }
            turn++                                   // work() says nothing while another file is being made
            if (again.isEmpty()) tapped() else work()
        }
        ours = Edge.line
    }

    /** The line speaks of the last file that is still missing, as it is seen from the frame now in hand. */
    private fun reword() {
        val last = missed.lastOrNull() ?: return
        val line = Edge.line?.takeIf { it === ours && it.grade == Edge.Grade.FAIL } ?: return
        // a frame that is neither in hand nor in the view in sight has no number to be called by
        if (!last.room && last.slip.key != inHand() && last.slip.print?.let(Roll::number) == null) return
        val words = why(last.slip, last.room)
        if (line.parts.singleOrNull()?.text == words) return
        tell(words)
        Kadry.reworded(line, Edge.line)
    }

    /** What the line says of a file that did not come; of a frame that is not in hand, also which one it was. */
    private fun why(s: Slip?, room: Boolean): String {
        if (room) return UI.t("save.nohost")
        val n = s?.print?.takeIf { s.key != inHand() }?.let(Roll::number)
        return if (n == null) UI.t("save.fail") else UI.t("save.fail.of", "n" to n)
    }

    /** The gallery answers from another process: of its refusal only the words arrive. */
    private fun noRoom(e: Throwable?) = generateSequence(e) { it.cause }.take(8).any {
        it is ErrnoException && it.errno == OsConstants.ENOSPC || it.message.orEmpty().let { m -> "ENOSPC" in m || "No space left" in m }
    }

    private suspend fun make(r: Run) {
        val s = r.slip
        val resolver = Shell.app.contentResolver
        val file = File(Shell.app.cacheDir, "save${r.hashCode()}.tmp")
        try {
            val t0 = now()
            val (picture, facts) = print(r)
            val t1 = now()
            delay(t0 + DWELL - t1)
            plate = Plate.PACK
            val t2 = now()
            val w = picture.width
            val h = picture.height
            var bright = false
            val number = withContext(Dispatchers.IO) {
                try { bright = pack(file, picture, s.png, facts) { r.off } } finally { picture.recycle() }
                nextNumber(State.settings.exportSeq, savedNames(resolver))
            }
            val name = fileName(s.look.film?.id.orEmpty(), s.look.paper?.id, number, s.png)
            delay(t2 + DWELL - now())
            val bytes = file.length()
            withContext(Dispatchers.IO) { publish(resolver, file, name, s.png, facts?.taken, facts?.zoned == true) { r.gate.compareAndSet(0, 1) } }
            Log.i("darkslide", "saved $name: $w x $h, $bytes bytes, hdr ${if (bright) s.hdr else 0}; print ${t1 - t0} ms, all ${now() - t0} ms; of ${s.key}, ${saves.left} waiting")
            State.setting("exportSeq", number)
            s.print?.let(Roll::printed)
            over(true)
            saved(UI.t("save.ok", "w" to w, "h" to h, "type" to if (s.png) "PNG" else if (bright) "HDR" else "JPEG"))
        } catch (e: Throwable) {                     // OutOfMemoryError included
            if (r.off) return                        // stopped: said and tidied there
            if (run === r) over(false)
            Shell.fail("the picture of ${s.key} was not saved", e)
            failed(s, e)
            if (Pointers.n > 0) late = true                  // not under a finger that turns a value: when it has lifted
            else if (!Kadry.on) follow()
        } finally {
            file.delete()
        }
    }

    /**
     * The picture for the file, from a source of its own: the engine's current one goes with the frame in hand. The screen's
     * copy of the photo serves where it holds every pixel that is needed; else the photo is decoded, and is gone when this returns.
     */
    private suspend fun print(r: Run): Pair<Bitmap, PhotoFacts?> {
        val s = r.slip
        val engine = Stage.engine
        val screen = own?.takeIf { it.shot.key == s.key && !it.thin }
        var mine: Source? = null                     // decoded for this file alone
        try {
            if (s.uri == null) withContext(Dispatchers.IO) { mine = sceneSource(s.key) }
            else if (screen == null || !previewIsEnough(screen.reduced, s.edge)) withContext(Dispatchers.IO) {
                mine = whole(Uri.parse(s.uri), if (s.edge in 1..PREVIEW_EDGE) PREVIEW_EDGE else Int.MAX_VALUE)?.let { Source(it.bitmap) }
            }
            val source = mine ?: screen?.let { Source(it.source.base as Bitmap) } ?: throw FileNotFoundException("nothing is there of ${s.key}")
            val facts = if (s.told || s.uri == null) s.facts else withContext(Dispatchers.IO) { readFacts(Shell.app.contentResolver, Uri.parse(s.uri)) }
            // the engine takes its values at the call: the tap's, then at once what the screen had
            val picture = coroutineScope {
                val was = engine.getLook()
                val params = engine.getParams()
                val strength = engine.getStrength()
                engine.setAll(s.look)
                val job = async(start = CoroutineStart.UNDISPATCHED) { engine.export(s.edge, source) { if (run === r) progress = it } }
                engine.setLook(was.filmId, was.paperId)
                engine.setParams(params)
                engine.setStrength(strength)
                job.await()
            }
            // the photo's brightness layer goes into the file as it is: the photo must still be there for that
            if (s.hdr > 0) try {
                withContext(Dispatchers.Default) { Hdr.carry(source.base, picture, s.hdr, s.look.film?.type == "bw") }
            } catch (e: CancellationException) { picture.recycle(); throw e }
            return picture to facts
        } finally {
            mine?.run { base.recycle(); emissive?.recycle() }
        }
    }

    private val toIdle = Runnable { if (plate == Plate.DONE) plate = Plate.IDLE }
    private val unmade = Runnable { lastMade = null }

    /** The photo for the file, its long side at most [edge]; null when its address no longer answers: then the screen's copy is saved, if there is one. */
    private fun whole(uri: Uri, edge: Int): Photo? {
        val free = ActivityManager.MemoryInfo().also { Shell.app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.availMem
        return try {
            // the photo, the file's picture and the GPU's copy take four bytes a pixel each
            decode(Shell.app.contentResolver, uri, edge, maxPixels = maxOf(SAFE_PIXELS, free / 16))
        } catch (e: IOException) {
            Shell.fail("the photo is not there any more", e); null
        } catch (e: SecurityException) {
            Shell.fail("the photo may not be read any more", e); null
        }
    }

    // ---- On screen

    /**
     * The plate in the top row: a slot of 116 × 48 (52) dp; [low] keeps the content in the row while the slot hangs over it.
     * It speaks of the frame in hand, and a tap flips what it says: «Сохранить» asks for the file, the other words take it back.
     */
    @Composable
    fun SavePlate(L: Layout, low: Modifier) {
        val p = rememberPress()
        val says = settled { says() }
        Box(Modifier.fillMaxSize().press(p) { tapped() }.then(low), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth().height(L.plate.dp).border(1.dp, T.ink3, RoundedCornerShape(2.dp)), contentAlignment = Alignment.Center) {
                Txt(UI.t(says.word), Type.top.bound(), if (says == Plate.IDLE) p.ink() else p.ink(T.ink))
                Bar(says == Plate.PRINT)
            }
        }
    }

    /** What the plate says of the frame in hand: its file is being made, has just come or waits for another frame's, which is made without a word here. */
    private fun says(): Plate {
        turn
        val key = inHand() ?: return Plate.IDLE
        return when {
            run?.slip?.key == key -> if (plate == Plate.PACK) Plate.PACK else Plate.PRINT
            key == lastMade -> Plate.DONE
            saves.waits(key) -> Plate.WAIT
            else -> Plate.IDLE
        }
    }

    /** 2 dp of safelight along the plate's lower edge, as long as the print has come. */
    @Composable
    private fun Bar(on: Boolean) {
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
