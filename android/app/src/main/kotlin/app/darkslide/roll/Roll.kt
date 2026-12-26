package app.darkslide.roll

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.darkslide.HandoverActivity
import app.darkslide.core.EngineLook
import app.darkslide.core.Frame
import app.darkslide.core.FrameEvent
import app.darkslide.core.HistoryEvent
import app.darkslide.core.Json
import app.darkslide.core.MAX_STEPS
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.frameNormal
import app.darkslide.core.t
import app.darkslide.core.toEngine
import app.darkslide.io.Io
import app.darkslide.io.MAX_BYTES
import app.darkslide.io.MAX_PIXELS
import app.darkslide.io.Refused
import app.darkslide.shell.Debug
import app.darkslide.shell.Shell
import app.darkslide.shell.main
import app.darkslide.stage.Stage
import app.darkslide.views.Kadry
import app.darkslide.views.TimeTape
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The roll: every photo of the owner's as a frame of its own. The model goes on holding one own photo; the roll knows
 * which one that is ([hand]), keeps the development of each frame that was touched, and gives it back when the frame is
 * opened again. An untouched frame leaves nothing behind. Main thread; the files and the gallery are read off it.
 *
 * The photo itself is opened by [Io]. The interface reads [access], [list], [marks] and [hand] (all Compose state).
 */
object Roll {
    var access by mutableStateOf(Access.NONE)
        private set
    /** The person was asked and gave nothing. Compose state. */
    var refused by mutableStateOf(false)
        private set
    /** All frames, newest first. */
    var list by mutableStateOf<List<Shot>>(emptyList())
        private set
    /** [list] was read with this access; null: not read yet. Compose state. */
    internal var read by mutableStateOf<Access?>(null)
        private set
    /** The touched frames by key. */
    val marks: Map<String, Mark> get() = touched
    private val touched = mutableStateMapOf<String, Mark>()
    /** The own photo the model holds; behind a demo frame it still does. */
    var hand by mutableStateOf<Shot?>(null)
        private set
    /** The frame on the stage; null while that is a demo frame. */
    val current: Shot? get() = hand.takeIf { State.frameId == "own" }

    private var order = Order()
    private var picked = emptyList<Shot>()
    private val bad = Misses()
    private var gone = false                         // the photo in hand was deleted: nothing of it is kept any more

    private lateinit var kept: Kept
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val prefs get() = Shell.app.getSharedPreferences("roll", Context.MODE_PRIVATE)
    private val resolver get() = Shell.app.contentResolver

    private var visible = true
    private var ready = false

    fun init() {
        Loaded.init()                                // hears of a step before noted() asks it
        // the states travel to another phone with a backup, the pictures can be made again
        kept = Kept(File(Shell.app.filesDir, "roll"), File(Shell.app.noBackupFilesDir, "roll"))
        picked = runCatching { (Json.parse(prefs.getString("picked", null) ?: "[]") as List<*>).mapNotNull(Shot::of) }.getOrDefault(emptyList())
        access = Gallery.access(Shell.app)
        refused = access == Access.NONE && prefs.getBoolean("refused", false)
        want = Slice.of(prefs.getString("view", null)) ?: Slice.CAMERA
        long.addAll(prefs.getStringSet("long", null) ?: emptySet())
        // the frame of the last run can stand on the stage, and take a step, before the others are read: its mark is read now
        val first = last()?.key?.takeIf { key ->
            val m = kept.one(key) ?: return@takeIf false             // not there, or not to be read now: it goes with the others
            // once, as for the others below: an older version kept it as developed after its last step was undone;
            // this one comes back to the stage, so its steps stay there to be redone
            val idle = if (!prefs.getBoolean("rested", false) && m.saved == 0) kept.read(key)?.takeIf { rests(it) } else null
            if (idle != null) { undone[key] = idle; kept.remove(key) } else touched[key] = m
            true
        }
        UI.on<HistoryEvent> { noted() }
        UI.on<FrameEvent> { if (it.prev == "own" && it.id != "own") left(); if (it.id == "own") came() }
        Shell.app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { visible = true; refresh() }
            override fun onActivityStopped(a: Activity) { visible = false; flush(); cache.trimToSize(REST) }
            override fun onActivityResumed(a: Activity) { if (Gallery.access(Shell.app) != access) refresh() }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
        Shell.scope.launch {
            val all = withContext(disk) {
                val read = kept.all()
                // once: an older version kept a frame as developed after its last step was undone
                val idle = if (prefs.getBoolean("rested", false)) emptySet() else read.filter { (key, m) -> key != first && m.saved == 0 && rests(kept.read(key)) }.keys.onEach(kept::remove)
                prefs.edit().putBoolean("rested", true).apply()
                // an older version did not write down the film
                (read - idle).mapValues { (key, m) -> if (m.film != null) m else m.copy(film = filmOf(kept.read(key))) }
            }
            // the first one is known already, and may have been changed or dropped since: only its film is filled in
            for ((key, mark) in all) if (key != first) touched.putIfAbsent(key, mark) else touched[key]?.let { if (it.film == null && mark.film != null) touched[key] = it.copy(film = mark.film) }
            ready = true
            refresh()
        }
        debug()
    }

    // ---- Access

    /** Set by the page: shows the system's dialog. */
    internal var asker: (() -> Unit)? = null
    private var askedAt = 0L
    private var then: (() -> Unit)? = null

    /**
     * Asks for the gallery, or, with chosen photos, lets the person choose others. Call it from a tap on the control that
     * says so. Where the system no longer shows its dialog (refused twice), its page about the app opens, unless there is
     * something to do [then], whatever the answer.
     */
    fun ask(then: (() -> Unit)? = null) {
        if (access == Access.ALL) return
        this.then = then
        askedAt = SystemClock.uptimeMillis()
        asker?.invoke()
    }

    internal fun answered() {
        refresh()
        if (access == Access.NONE) { refused = true; prefs.edit().putBoolean("refused", true).apply() }
        then?.let { then = null; it(); return }
        if (access == Access.NONE && SystemClock.uptimeMillis() - askedAt < 400) runCatching {
            Shell.app.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", Shell.app.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Shell.fail("the settings did not open", it) }
    }

    // ---- The list

    private var listing: Job? = null
    private var stale = false
    private val relist = Runnable { waiting = false; refresh() }
    private var waiting = false
    private var watching = false
    private val watch = object : ContentObserver(main) {
        override fun onChange(self: Boolean) {
            if (!visible || waiting) return               // a return to the app lists anew
            waiting = true
            main.postDelayed(relist, 300)                 // changes come in swarms
        }
    }

    /** Reads the gallery again; what changed shows in [list]. The roll does it by itself when a photo comes or goes. */
    fun refresh() {
        Kadry.day()
        access = Gallery.access(Shell.app)
        if (refused && access != Access.NONE) { refused = false; prefs.edit().remove("refused").apply() }
        if (!watching && access != Access.NONE) {
            watching = true
            resolver.registerContentObserver(Gallery.images, true, watch)
        }
        if (!ready) return
        stale = true
        if (listing?.isActive == true) return
        listing = Shell.scope.launch { while (stale) { stale = false; once() } }
    }

    /**
     * [order]: null when the gallery does not answer; [alive]: of the picked ones those that stay; [barred]: may not be read
     * any more; [dead]: deleted; [moved]: renamed, by the old key; [lost]: the photo in hand was deleted.
     */
    private class Found(val order: Order?, val same: Boolean, val index: String?, val alive: List<Shot>, val barred: Set<String>, val dead: Set<String>,
        val moved: Map<String, Shot>, val lost: Boolean)

    private suspend fun once() {
        val t0 = SystemClock.uptimeMillis()
        val may = access
        val mine = picked
        val shown = list
        val had = marks.toMap()
        val held = hand
        val found = withContext(Dispatchers.IO) {
            // the index with the volumes it speaks of: numbers and absences mean something only within one
            val index = runCatching { MediaStore.getVersion(Shell.app) + "|" + MediaStore.getExternalVolumeNames(Shell.app).sorted() }.getOrNull()
            val gallery = if (may == Access.NONE) emptyList() else runCatching { Gallery.photos(resolver) }.getOrNull()
            val alive = ArrayList<Shot>()
            val hidden = HashSet<String>()
            val barred = HashSet<String>()
            val dead = HashSet<String>()
            for (p in mine) {
                val t = twin(p, gallery.orEmpty())
                if (t != null) { alive.add(p.copy(key = t.key, name = t.name, at = t.at, w = t.w, h = t.h)); continue }
                try {
                    val uri = Uri.parse(p.uri)
                    if (Gallery.shot(resolver, uri) != null) alive.add(p)
                    else if (p.id != null && (may == Access.ALL || Gallery.isPicker(uri))) { if (Gallery.away(resolver, p.id)) { alive.add(p); hidden.add(p.key) } else dead.add(p.key) }
                    else if (p.id != null) barred.add(p.key)              // the gallery says nothing of what the app may not see
                    else { alive.add(p); hidden.add(p.key) }
                } catch (e: SecurityException) { barred.add(p.key) }                  // shared by another app: its right ended with that process
                catch (e: Exception) { alive.add(p); hidden.add(p.key) }              // a cloud that is away
            }
            val order = gallery?.let { g -> Order(join(g, alive.filter { it.key !in hidden })) }
            val moved = HashMap<String, Shot>()
            var lost = false
            if (order != null) {
                fun gone(id: Long?) = id == null || !Gallery.away(resolver, id)
                for ((key, m) in had) if (order[key] == null && (m.seen == null || m.seen == index)) {
                    val now = order.again(key, m.id)
                    if (now != null) moved[key] = now else if (may == Access.ALL && m.seen != null && gone(m.id)) dead.add(key)
                }
                if (held != null && order[held.key] == null && held.key !in moved) {
                    val now = if (had[held.key] == null) order.again(held.key, held.id) else null
                    if (now != null) moved[held.key] = now else lost = held.key in dead || may == Access.ALL && held.listed && gone(held.id)
                }
            }
            Found(order, order?.list == shown, index, alive, barred, dead, moved, lost)
        }
        val next = found.order ?: return Shell.fail("the gallery does not answer", null)
        if (may != Gallery.access(Shell.app) || mine !== picked) { stale = true; return }

        // a photo was renamed, or a picked one has got its real name
        for ((was, now) in found.moved) renamed(was, now)
        for ((was, now) in mine.filter { it.key !in found.dead && it.key !in found.barred }.zip(found.alive)) if (was.key != now.key) renamed(was.key, now)
        for ((key, m) in marks.toMap()) {
            val s = next[key]
            if (s != null && s.listed && (m.seen != found.index || m.id != s.id)) head(key, m.copy(seen = found.index, id = s.id))
        }
        if (found.alive != mine) keepPicked(found.alive)
        index = found.index
        order = next
        if (!found.same) { list = next.list; sift() }
        read = may
        hand?.let { h ->
            val s = next[h.key]
            if (s != null) { if (s != h) hand = s.also(::remember); if (gone) { gone = false; noted() } }
            else if (found.lost && h.key == held?.key) { gone = true; state = null }
        }
        for (key in found.dead) if (next[key] == null) drop(key)
        Log.i("darkslide", "roll: $may, ${list.size} frames, ${marks.size} touched, ${found.moved.size} renamed, ${found.dead.size} gone, in ${SystemClock.uptimeMillis() - t0} ms")
    }

    private var index: String? = null

    private fun renamed(from: String, to: Shot) {
        hand?.let { if (it.key == from) hand = it.copy(key = to.key, name = to.name).also(::remember) }
        undone.remove(from)?.let { undone[to.key] = it }
        if (from in long) { long(from, false); long(to.key, true) }
        val m = touched.remove(from) ?: return
        if (touched.putIfAbsent(to.key, m) != null) return files { kept.remove(from) }
        cache.remove("$from|${m.stamp}")?.let { cache.put("${to.key}|${m.stamp}", it) }
        files { kept.rename(from, to.key, m) }
    }
    /** The key [s] has by now: it may have been renamed since it was read. */
    private fun now(s: Shot): String = if (s.key in touched) s.key else order.again(s.key, s.id)?.key ?: s.key

    private fun keepPicked(next: List<Shot>) {
        picked = next
        prefs.edit().putString("picked", Json.stringify(next.map { it.toJson() })).apply()
    }

    /** [shot]'s place in [list], or -1. */
    fun place(shot: Shot): Int = order.at(shot.key)

    // ---- The view in sight

    private var want = Slice.CAMERA                  // the word that was chosen
    /** What the sheet shows, and what the neighbours in the editor follow. Compose state. */
    var sight by mutableStateOf(Sight(Slice.CAMERA, emptyList()))
        private set

    /** Another word under the sheet. [keep]: it was chosen by hand and stands at the next start too. */
    fun look(at: Slice, keep: Boolean = true) {
        want = at
        if (keep) prefs.edit().putString("view", at.word).apply()
        sift()
    }

    /**
     * Reads the view anew. In «Проявленные» a frame moves when its film changes: the sheet calls this while it is open, and
     * in the editor the neighbours stay as they stood there.
     */
    internal fun sift() { sight = sight(want, list, if (want == Slice.DONE) marks.mapValues { it.value.film } else emptyMap()) }

    /** The frames of the view in sight on the sheet, in the sheet's order, oldest first. */
    val shown: List<Shot> get() = sight.list

    /** The place of [shot] in its shoot, from 1, and the size of that shoot; null when the view does not have it. */
    fun where(shot: Shot): IntArray? = sight.where(shot.key)

    /**
     * The frame after (1, older) or before (-1) the one in hand in the view in sight, or null at the end. While one is being
     * opened it counts as in hand. The demo frames lie beyond the oldest one.
     */
    fun beside(dir: Int): Shot? = (Io.aim ?: current).let { if (it != null) sight.beside(it, dir, ::opens) else if (dir < 0) shown.firstOrNull(::opens) else null }
    /** False for a photo the app is known not to open: too large, or damaged. It is in the list; [beside] passes it over. */
    fun opens(shot: Shot) = shot.bytes <= MAX_BYTES && shot.w.toLong() * shot.h <= MAX_PIXELS && shot.key !in bad

    // ---- Opening

    fun open(shot: Shot) = Io.open(shot)
    /** Opens the next (1) or previous (-1) frame; false at the end. */
    fun step(dir: Int): Boolean { open(beside(dir) ?: return false); return true }

    /** Photos from elsewhere (the system's picker, another app) become frames of the roll; the first one opens. */
    fun take(uris: List<Uri>) {
        if (uris.isEmpty()) return
        Shell.scope.launch {
            val got = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    // the right to read outlives the process
                    runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    runCatching { Gallery.shot(resolver, uri) ?: throw FileNotFoundException("nothing behind $uri") }
                }
            }
            val shots = got.mapNotNull { it.getOrNull() }.map(::known)
            val new = shots.filter { s -> !s.listed && picked.none { it.key == s.key } }.distinctBy { it.key }
            if (new.isNotEmpty()) { keepPicked(picked + new); refresh() }
            val first = shots.firstOrNull()
            Kadry.close()                            // it opens in the editor, or the editor says why not
            // the way back leads to a sheet that has it
            if (first != null && first.listed && !first.camera && want == Slice.CAMERA) look(Slice.ALL, keep = false)
            if (first != null) Io.open(first, chosen = true) else Io.refused(got.first().exceptionOrNull()!!)
        }
    }

    /** What HandoverActivity brings from another app. */
    internal fun receive(intent: Intent) = take(intent.getParcelableArrayListExtra(HandoverActivity.URIS, Uri::class.java).orEmpty().filter { it.scheme == "content" })

    /** The picker does not always say the name of a file: a photo the roll has met is known by its number and size. */
    private fun known(s: Shot): Shot {
        order[s.key]?.let { return it }
        if (s.id == null) return s
        fun same(id: Long?, key: String) = id == s.id && key.endsWith("|${s.bytes}")
        (list.firstOrNull { same(it.id, it.key) } ?: picked.firstOrNull { same(it.id, it.key) })?.let { return it }
        val key = marks.entries.firstOrNull { same(it.value.id, it.key) }?.key ?: s.key
        // an address of the gallery that another app lent: the list will not hold it
        return s.copy(key = key, name = key.substringBeforeLast('|'), listed = s.listed && access == Access.ALL)
    }

    /** A photo that was picked leaves the roll with its development and the right to read it; the one in hand is closed. Not one of the gallery. */
    fun remove(shot: Shot) {
        if (shot.key == hand?.key) {
            gone = true                              // nothing of it is written any more
            main.removeCallbacks(write)
            state = null
            State.closeOwn()
            gone = false
            hand = null
            prefs.edit().remove("hand").apply()
        }
        undone.remove(shot.key)
        drop(shot.key)
        val p = picked.filter { it.key == shot.key }
        if (p.isEmpty()) return
        keepPicked(picked - p.toSet())
        for (s in p) runCatching { resolver.releasePersistableUriPermission(Uri.parse(s.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        refresh()
    }

    // ---- What Io tells

    /** The photo in hand gives way to another own one: called while it is still there. */
    internal fun leave() {
        if (State.frameId != "own") return                // it was left when the demo frame came
        State.commit()
        val s = hand ?: return
        val m = marks[s.key]
        if (m == null && !gone && State.history().steps.size > 1) undone[s.key] = State.dumpOwn()
        if (m == null || gone) return
        if (lent(s.key) == null) { state = State.dumpOwn(); flush() }
        if (!m.copy) copy(s, UI.toEngine(State.frame))
    }

    /** Frames with every step undone, by key, in hand or left by whatever way: they are untouched, but their steps can be redone while the app runs and the loaded recipe is the same. */
    private val undone = object : LinkedHashMap<String, Any?>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any?>?) = size > 8
    }

    /** Frames whose history has been full at some time, by key: a step may have melted into its beginning, so undoing everything does not make them untouched again. */
    private val long = HashSet<String>()
    private fun long(key: String, on: Boolean) {
        if (if (on) long.add(key) else long.remove(key)) prefs.edit().putStringSet("long", HashSet(long)).apply()
    }

    /** The own frame stands on the stage. */
    private fun came() {
        val key = hand?.key ?: return
        val h = State.history()
        val m = marks[key]
        if (m != null) {
            // an older version did not write down that a history was full, and the next step may cut it; and a history
            // that did not let itself be read comes back as one entry, which is the development itself
            val unread = h.steps.size < 2 && m.saved == 0 && lent(key) == null && !Loaded.fits(State.frame)
            if (h.steps.size >= MAX_STEPS || unread) long(key, true)
        }
        // it came back at rest with the process that was taken away, or by «Вернуть»: its steps are remembered as in [noted]
        else if (!gone && !owed && h.steps.size > 1 && rests(h.i, h.steps.size, State.frame)) undone[key] = State.dumpOwn()
    }

    /** A demo frame has come: the model speaks of that one already. */
    private fun left() {
        flush()
        val s = hand ?: return
        if (!gone && marks[s.key]?.copy == false) copy(s, State.frames["own"]?.let(UI::toEngine))
    }

    /** [came] is the own photo from now on. */
    internal fun arrive(came: Shot) {
        val shot = order[now(came)] ?: came
        state = null
        gone = false
        owed = false
        hand = shot
        remember(shot)
    }
    private fun remember(shot: Shot) = prefs.edit().putString("hand", Json.stringify(shot.toJson())).apply()
    /** The frame that was in hand when the last process ended. */
    internal fun last(): Shot? {
        val s = runCatching { Shot.of(Json.parse(prefs.getString("hand", null)!!)) }.getOrNull() ?: return null
        // the gallery may be closed to the app since: a photo that was picked as well still has its own right
        return if (access == Access.ALL) s else picked.firstOrNull { it.key == s.key } ?: s
    }

    internal suspend fun development(shot: Shot): Any? = now(shot).let { key -> lent(key)?.state ?: undone[key]?.takeIf { key !in marks && frameOf(it)?.let(Loaded::fits) == true } ?: withContext(disk) { kept.read(key) } }
    /** The frame has a development: its own, or one lent for a file that is waited for. */
    internal fun developed(shot: Shot) = now(shot) in touched
    /** Its development is a lent one: it goes if that file does not come. */
    internal fun borrowed(shot: Shot) = lent(now(shot)) != null

    internal fun failed(shot: Shot, e: Throwable) {
        // a decoder that could not read says nothing of the file
        if (e !is SecurityException) bad.failed(shot.key, e is Refused && (e.cause as? ImageDecoder.DecodeException)?.error != ImageDecoder.DecodeException.SOURCE_EXCEPTION)
        refresh()
    }
    internal fun opened(shot: Shot) = bad.opened(shot.key)

    /**
     * A frame a file is asked of, as it stands at the tap; [film] and [look]: how it was developed then. [lent]: nothing was
     * changed in it by hand; it counts as developed from the tap on, so the loaded recipe passes it by, but nothing is written,
     * and the mark goes if no file comes. [state]: what it is to keep then. [made]: whether the file came; null: not known yet.
     */
    internal class Print(val shot: Shot, val film: String, val look: String) { var state: Any? = null; var lent = false; var made: Boolean? = null }
    private val prints = ArrayList<Print>()          // whose files are being made or waited for; a frame may have several
    private fun printsOf(key: String) = prints.filter { now(it.shot) == key }
    private fun lent(key: String) = printsOf(key).firstOrNull { it.lent }
    private fun lend(p: Print, key: String, film: String, look: String, state: Any?) {
        p.lent = true
        p.state = state
        touched[key] = born(p.shot).copy(film = film, look = look)
    }

    internal fun printing(): Print? = current?.let { s ->
        State.commit()
        Print(s, State.frame.film, sign()).also { prints.add(it); if (s.key !in marks && !gone) lend(it, s.key, it.film, it.look, State.dumpOwn()) }
    }

    /** The same for a frame that is asked for and not in hand yet, and how it is developed: as it was left, or as [fresh]. */
    internal suspend fun printing(s: Shot, fresh: Any?): Pair<Print, EngineLook>? {
        val state = development(s) ?: mapOf("frame" to fresh)
        val f = frameOf(state) ?: return null
        val look = UI.toEngine(f)
        val key = now(s)
        return Print(s, f.film, sign(look)).also { prints.add(it); if (key !in marks) lend(it, key, it.film, it.look, state) } to look
    }

    /** The number of the frame a file was asked of, as the edge line counts in the view in sight; null: it is not there. */
    internal fun number(p: Print): Int? = sight.where(now(p.shot))?.get(0)

    /** The file is there. The frame may have been left meanwhile. */
    internal fun printed(p: Print) {
        p.made = true
        val key = now(p.shot)
        prints.remove(p)
        val here = current?.key == key
        if (here && gone) return
        val m = marks[key] ?: return                 // its development was thrown away meanwhile
        val next = m.made(p.look)
        touched[key] = next
        if (p.lent) { p.lent = false; files { kept.write(key, next, p.state) } } else files { kept.mark(key, next) }
        if (!m.copy) copy(p.shot, if (here) UI.toEngine(State.frame) else null)
    }

    /** No file will come. */
    internal fun stopped(p: Print) {
        p.made = false
        if (!prints.remove(p) || !p.lent) return
        p.lent = false
        val key = now(p.shot)
        // another file of the same frame is waited for still
        val other = printsOf(key).firstOrNull()
        if (other != null) { other.lent = true; other.state = p.state } else drop(key)
    }

    /**
     * The file that did not come is asked for once more. A frame that is untouched (again) keeps what the first tap saw, as it
     * would have if the file had come then; if it is in hand and follows another loaded recipe by now, the stage goes back to that.
     */
    internal fun again(p: Print) {
        val key = now(p.shot)
        val here = hand?.key == key
        if (here) State.commit()                     // a step on its way is a change by hand
        p.made = null
        prints.add(p)
        val f = frameOf(p.state)
        if (key in marks || f == null || here && gone) return
        lend(p, key, f.film, sign(UI.toEngine(f)), p.state)
        if (!here) return
        if (State.frameId != "own") { owed = true; due = p.state } else if (sign() != marks[key]?.look) stand(p.state, State.frame)
    }

    /** The own photo on the stage is developed as [state] says; no step of its history. [open]: whose place and control stay open, else its own. */
    private fun stand(state: Any?, open: Frame? = null) {
        val source = Io.source ?: return
        val m = state as? Map<*, *> ?: return
        quiet = true
        State.reviveOwn(if (open == null) m else m + ("frame" to (m["frame"] as Map<*, *>) + ("sel" to open.sel.toJson())), source)
        quiet = false
    }

    // ---- Keeping

    private var state: Any? = null                   // of the frame in hand, not yet written
    private var owed = false                         // forgotten behind a demo frame: begins anew when it comes back,
    private var due: Any? = null                     // or as this says, if it is developed again by then
    private var quiet = false
    private val write = Runnable { flush() }

    private fun born(s: Shot) = Mark(id = s.id, seen = index.takeIf { s.listed })
    /** How the frame on the stage is developed: the same sign, the same picture. */
    private fun sign(l: EngineLook = UI.toEngine(State.frame)): String = l.run { "${film?.id} ${paper?.id} $strength $params" }.let { Integer.toHexString(it.hashCode()) }
    private fun filmOf(state: Any?): String? = ((state as? Map<*, *>)?.get("frame") as? Map<*, *>)?.get("film") as? String
    private fun frameOf(state: Any?): Frame? = UI.frameNormal((state as? Map<*, *>)?.get("frame"))
    /** At the beginning of its history with neutral light. A full history is not trusted: its beginning may be a step that melted into it. */
    private fun rests(i: Int, n: Int, f: Frame) = i == 0 && n < MAX_STEPS && f.light.toMap().values.all { it == 0.0 }
    /** The same of a kept state. */
    private fun rests(state: Any?): Boolean {
        val m = state as? Map<*, *> ?: return false
        val i = (m["i"] as? Number)?.toInt() ?: return false
        return rests(i, (m["steps"] as? List<*>)?.size ?: return false, frameOf(state) ?: return false)
    }

    /** A step was written, undone, redone or jumped to: the frame is touched. Written soon, before the model writes itself. */
    private fun noted() {
        if (quiet || gone) return
        val s = current ?: return
        val m = marks[s.key]
        val h = State.history()
        if (h.steps.size >= MAX_STEPS) long(s.key, true)
        // a run came back to where it began, or every step was undone: an untouched frame again, whatever is loaded by now
        if (s.key !in long && (h.steps.size < 2 || rests(h.i, h.steps.size, State.frame)) && (m == null || m.saved == 0)) {
            state = null
            if (h.steps.size > 1) undone[s.key] = State.dumpOwn() else undone.remove(s.key)
            val still = printsOf(s.key)
            if (m != null) drop(s.key)
            if (still.isNotEmpty()) { prints.addAll(still); lend(still[0], s.key, State.frame.film, sign(), State.dumpOwn()) }     // its file is still coming
            return
        }
        undone.remove(s.key)
        printsOf(s.key).forEach { it.lent = false }
        touched[s.key] = (m ?: born(s)).copy(film = State.frame.film, look = sign(), copy = false)
        if (making.remove(s.key) != null || m?.copy == true) files { kept.noCopy(s.key) }
        state = State.dumpOwn()
        main.removeCallbacks(write)
        main.postDelayed(write, 250)
    }

    private fun flush() {
        main.removeCallbacks(write)
        val key = hand?.key ?: return
        val s = state ?: return
        state = null
        val m = marks[key] ?: return
        files { kept.write(key, m, s) }
    }

    private fun head(key: String, m: Mark) { touched[key] = m; files { kept.mark(key, m) } }

    private fun files(run: () -> Unit) {
        Shell.scope.launch(disk) { runCatching(run).onFailure { Shell.fail("the roll was not written", it) } }
    }

    /** The small developed picture of the frame on the stage is made if it is not there. */
    internal fun freshen() {
        State.commit()
        val s = current ?: return
        if (!gone && marks[s.key]?.copy == false) copy(s, UI.toEngine(State.frame))
    }

    /** The small developed pictures under way, the newest of each frame. */
    private val making = HashMap<String, Deferred<Bitmap?>>()

    /**
     * Makes the kept small picture of a developed frame as [Looks] draws the untouched ones: the photo's thumbnail through the
     * frame's own look, without grain, so the whole roll has one texture. [look]: how it is developed now; null: as it is kept.
     */
    private fun copy(s: Shot, look: EngineLook?): Deferred<Bitmap?> {
        val t0 = SystemClock.elapsedRealtimeNanos()
        lateinit var job: Deferred<Bitmap?>
        fun newest(key: String) = making[key] === job && key in marks
        job = Shell.scope.async(start = CoroutineStart.LAZY) {
            var picture: Bitmap? = null
            try {
                val l = look ?: frameOf(development(s))?.let(UI::toEngine) ?: return@async null
                picture = Stage.engine.renderSmall(listOf(l.small(thumbnail(s, false) ?: return@async null)), Gallery.SMALL).first() ?: return@async null
                val drawn = SystemClock.elapsedRealtimeNanos()
                var key = now(s)
                if (!newest(key)) return@async picture
                val stamp = withContext(disk) { kept.writeCopy(key) { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
                key = now(s)
                if (!newest(key)) return@async picture
                cache.put("$key|$stamp", picture)
                touched[key] = marks.getValue(key).copy(copy = true, stamp = stamp)
                if (Io.timing) Log.i("darkslide", "roll: the small picture of ${s.name}: drawn after %.1f ms, kept after %.1f ms".format((drawn - t0) / 1e6, (SystemClock.elapsedRealtimeNanos() - t0) / 1e6))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Shell.fail("no small picture of the frame", e)        // the context was lost, or no room: made when it is next asked for
            } finally {
                making.values.remove(job)
            }
            picture
        }
        making[now(s)] = job
        job.start()
        return job
    }

    // ---- Forgetting

    private fun drop(key: String) {
        long(key, false)
        printsOf(key).forEach { it.lent = false; prints.remove(it) }
        making.remove(key)
        val m = touched.remove(key)
        if (m != null) cache.remove("$key|${m.stamp}")
        files { kept.remove(key) }
    }

    /** Throws the development of a frame away: state, history and picture. The one in hand begins anew with the loaded recipe. */
    fun forget(shot: Shot) {
        undone.remove(shot.key)
        if (shot.key == hand?.key) {
            if (State.frameId == "own") anew() else { owed = true; due = null }
            main.removeCallbacks(write)
            state = null
        }
        drop(shot.key)
    }

    /** What [forget] threw away, to be put back by [restore]. [prints]: the files asked of it that were still to come; [lent]: nothing but these had developed it. */
    internal class Thrown(val shot: Shot, val mark: Mark, val state: Any, val prints: List<Print>, val lent: Boolean, val long: Boolean)

    /** Like [forget], but it can be taken back. Null: there was nothing to throw away. */
    internal suspend fun throwAway(shot: Shot): Thrown? {
        val here = current?.key == shot.key
        if (here) State.commit()
        if (hand?.key == shot.key) flush()
        if (shot.key !in marks) return null
        val live = if (here) State.dumpOwn() else null
        val was = lent(shot.key)?.state
        val kept = live ?: was ?: withContext(disk) { kept.read(shot.key) }
        val m = marks[shot.key] ?: return null       // as it is now: a file may have come meanwhile
        val asked = printsOf(shot.key)
        val lent = asked.any { it.lent }
        val full = shot.key in long
        forget(shot)
        return Thrown(shot, m, kept ?: return null, asked, lent, full)
    }

    internal fun restore(t: Thrown) {
        val key = t.shot.key
        if (key in marks) return                     // developed anew meanwhile
        val coming = t.prints.filter { it.made == null }
        val made = t.prints.filter { it.made == true }
        if (t.lent && coming.isEmpty() && made.isEmpty()) return        // its file did not come: it is untouched
        if (t.long) long(key, true)
        prints.addAll(coming)
        if (t.lent && made.isEmpty()) lend(coming[0], key, t.mark.film ?: coming[0].film, t.mark.look ?: coming[0].look, t.state)
        else {
            val m = made.fold(t.mark.copy(copy = false)) { m, p -> m.made(p.look) }
            touched[key] = m
            files { kept.write(key, m, t.state) }
        }
        if (hand?.key != key) return
        if (State.frameId != "own") { owed = true; due = t.state; return }
        owed = false
        stand(t.state)
    }

    fun forgetAll() {
        undone.clear()
        hand?.let(::forget)
        for (key in marks.keys.toList()) drop(key)
    }

    private fun anew() {
        val source = Io.source ?: return
        quiet = true
        State.commit()
        quiet = false
        Io.fresh(source)
    }

    /** Io heard that the own photo came back from behind a demo frame. */
    internal fun back() {
        if (!owed) return
        owed = false
        if (due != null && hand?.key in marks) stand(due, State.frame) else anew()
        due = null
    }

    // ---- Pictures of the list

    // about sixty pictures; a few while the app is out of sight
    private const val REST = 8 shl 20
    private val cache = object : LruCache<String, Bitmap>(48 shl 20) { override fun sizeOf(key: String, b: Bitmap) = b.allocationByteCount }

    /** What [picture] would give if it is at hand already. */
    fun ready(shot: Shot): Bitmap? = marks[shot.key].let { m -> if (m == null) cache[shot.key] else if (m.copy) cache["${shot.key}|${m.stamp}"] else null }

    /** The small picture of a frame, at most 512 px: as developed when it was touched, made if it is not there; else the system's. Cancel it when it is out of sight. */
    suspend fun picture(shot: Shot): Bitmap? {
        val m = marks[shot.key] ?: return thumbnail(shot, false)
        if (m.copy) {
            val name = "${shot.key}|${m.stamp}"
            cache[name]?.let { return it }
            fun read() = BitmapFactory.decodeFile(kept.copy(shot.key).path)
            // not there: perhaps it is just being renamed, and that is over when the disk's turn comes
            (withContext(Dispatchers.IO) { read() } ?: withContext(disk) { read() })?.let { cache.put(name, it); return it }
        }
        return (making[shot.key] ?: copy(shot, null)).await() ?: thumbnail(shot, false)
    }

    /** The undeveloped small picture. [now]: the frame is being opened. */
    internal suspend fun thumbnail(shot: Shot, now: Boolean): Bitmap? =
        cache[shot.key] ?: run {
            if (!now) TimeTape.linger()
            cache[shot.key] ?: Gallery.thumbnail(resolver, Uri.parse(shot.uri), now)?.also { cache.put(shot.key, it) }
        }

    /** The neighbours' small pictures, so that a step shows something at once. */
    internal fun prefetch() {
        for (dir in intArrayOf(1, -1)) beside(dir)?.let { s -> if (cache[s.key] == null) Shell.scope.launch { thumbnail(s, false) } }
    }

    // ---- Tests

    private fun debug() = Debug.on("roll") { a ->
        fun nth(i: Int = 1) = a.getOrNull(i)?.toIntOrNull()?.let(list::getOrNull)
        fun line(s: Shot) = "${place(s)} ${s.key} ${s.w}x${s.h} ${s.mime} at ${s.at} id ${s.id} ${if (s.listed) "listed" else "picked"} ${marks[s.key] ?: "-"}"
        when (a.firstOrNull()) {
            null -> Log.i("darkslide", "roll $access, ${list.size} frames (${picked.size} picked), touched ${marks.size}, hand ${hand?.let(::line)}${if (gone) " GONE" else ""}" +
                " on stage ${current != null}, next ${beside(1)?.name}, prev ${beside(-1)?.name}, cache ${cache.size() shr 10} KB")
            "ask" -> ask()
            "sight" -> sight.blocks.forEach { b -> Log.i("darkslide", "roll sight ${sight.slice} ${b.film ?: heading(b, java.time.LocalDate.now(), java.time.ZoneId.systemDefault(), UI::t)}: ${b.shots.size}, ${b.shots.first().name} to ${b.shots.last().name}") }
            "where" -> current?.let { Log.i("darkslide", "roll where ${it.name}: ${where(it)?.joinToString("/")} in ${sight.slice}") }
            "open" -> nth()?.let(::open)
            "next" -> if (!step(1)) Log.i("darkslide", "roll: the end")
            "prev" -> if (!step(-1)) Log.i("darkslide", "roll: the beginning")
            "forget" -> if (a.getOrNull(1) == "all") forgetAll() else nth()?.let(::forget)
            "remove" -> nth()?.let(::remove)
            "take" -> take(a.drop(1).map(Uri::parse))
            "time" -> Io.timing = a.getOrNull(1) != "off"
            "list" -> for (s in list.take(a.getOrNull(1)?.toIntOrNull() ?: 10)) Log.i("darkslide", "roll ${line(s)}")
            "run" -> run(a.getOrNull(1)?.toIntOrNull() ?: 10, a.getOrNull(2)?.toLongOrNull() ?: 1000)
        }
    }

    /** [n] steps on, one every [ms]. */
    private fun run(n: Int, ms: Long) { if (n > 0 && step(1)) main.postDelayed({ run(n - 1, ms) }, ms) else Log.i("darkslide", "roll: run over") }
}
